"""Generic inference-only ONNX export with explicit parameter inputs.

No Task ID, architecture, or fixed tensor count is embedded here.
"""
from pathlib import Path

from .device_model_adapter import PreparedDeviceModel


def export_and_verify(
    prepared: PreparedDeviceModel,
    output_dir: Path,
    *,
    rtol: float = 1e-4,
    atol: float = 1e-5,
) -> dict:
    import numpy as np
    import torch
    import onnx
    import onnxruntime as ort

    from .device_onnx_utils import stabilize_onnx_export

    output_dir = Path(output_dir)
    if output_dir.exists() and any(output_dir.iterdir()):
        raise ValueError("OUTPUT_DIRECTORY_NOT_EMPTY")

    specs = prepared.parameter_specs
    if not specs:
        raise ValueError("PARAMETER_CONTRACT_EMPTY")

    names = [row["name"] for row in specs]
    if len(set(names)) != len(names):
        raise ValueError("DUPLICATE_PARAMETER_NAMES")

    model = prepared.model.cpu().eval()
    if list(model.state_dict()) != names:
        raise ValueError("PARAMETER_ORDER_MISMATCH")

    if set(prepared.weights) != set(names):
        raise ValueError("PARAMETER_IDENTITY_MISMATCH")

    weights = {}
    for row in specs:
        tensor = prepared.weights[row["name"]]
        if list(tensor.shape) != row["shape"]:
            raise ValueError("PARAMETER_SHAPE_MISMATCH")
        if str(tensor.dtype).replace("torch.", "") != str(
            row["dtype"]
        ).replace("torch.", ""):
            raise ValueError("PARAMETER_DTYPE_MISMATCH")
        if not bool(torch.isfinite(tensor).all()):
            raise ValueError("NONFINITE_PARAMETER")
        weights[row["name"]] = tensor.detach().cpu().clone()

    model.load_state_dict(weights, strict=True)

    probe = prepared.probe.detach().cpu()
    if not bool(torch.isfinite(probe).all()):
        raise ValueError("NONFINITE_PROBE")

    class ExplicitParameterModel(torch.nn.Module):
        def __init__(self, net, keys):
            super().__init__()
            self.net = net
            self.keys = keys

        def forward(self, model_input, *parameters):
            return torch.func.functional_call(
                self.net,
                dict(zip(self.keys, parameters)),
                (model_input,),
                strict=True,
            )

    parameter_inputs = [
        f"param_{i:02d}" for i in range(len(names))
    ]
    input_names = [
        prepared.model_input_name,
        *parameter_inputs,
    ]
    graph_path = output_dir / "inference_dynamic.onnx"

    output_dir.mkdir(parents=True, exist_ok=True)

    dynamic_batch = hasattr(prepared, 'conversion_contract')
    if dynamic_batch:
        # Export the actual allow-listed Torch graph, then expose every named
        # initializer as an input. No guessed architecture or fabricated weights.
        torch.onnx.export(model, probe, str(graph_path), dynamo=False, opset_version=17,
            input_names=[prepared.model_input_name], output_names=[prepared.model_output_name],
            dynamic_axes={prepared.model_input_name:{0:'batch'},prepared.model_output_name:{0:'batch'}},
            keep_initializers_as_inputs=True, do_constant_folding=False)
        exported=onnx.load(str(graph_path),load_external_data=False)
        initializers={value.name for value in exported.graph.initializer}
        if not set(names).issubset(initializers):
            raise ValueError('PARAMETER_CONTRACT_MISMATCH')
        renames=dict(zip(names,parameter_inputs))
        for node in exported.graph.node:
            for index,name in enumerate(node.input):
                if name in renames: node.input[index]=renames[name]
        inputs={value.name:value for value in exported.graph.input}
        if not set(names).issubset(inputs):raise ValueError('PARAMETER_CONTRACT_MISMATCH')
        ordered=[inputs[prepared.model_input_name]]
        for name in names:
            value=inputs[name];value.name=renames[name];ordered.append(value)
        del exported.graph.input[:];exported.graph.input.extend(ordered)
        constants=[value for value in exported.graph.initializer if value.name not in renames]
        del exported.graph.initializer[:];exported.graph.initializer.extend(constants)
        onnx.save(exported,str(graph_path))
    else:
        torch.onnx.export(
            ExplicitParameterModel(model, names).eval(),
            (probe, *(weights[n] for n in names)),
            str(graph_path),
            dynamo=True,
            opset_version=18,
            input_names=input_names,
            output_names=[prepared.model_output_name],
            dynamic_shapes=None,
            verify=True,
        )

    stabilize_onnx_export(graph_path)
    onnx.checker.check_model(str(graph_path))

    graph = onnx.load(
        str(graph_path),
        load_external_data=False,
    )

    if [x.name for x in graph.graph.input] != input_names:
        raise ValueError("ONNX_INPUT_CONTRACT_MISMATCH")

    if any(
        x.data_location == onnx.TensorProto.EXTERNAL
        for x in graph.graph.initializer
    ):
        raise ValueError("ONNX_EXTERNAL_DATA_NOT_PACKAGED")

    for index, row in enumerate(specs):
        onnx_type = graph.graph.input[index + 1].type.tensor_type
        expected_dtype = torch.from_numpy(
            np.empty((), dtype=np.dtype(
                str(row["dtype"]).replace("torch.", "")
            ))
        ).dtype
        if expected_dtype != weights[row["name"]].dtype:
            raise ValueError("PARAMETER_DTYPE_CONTRACT_MISMATCH")
        actual_shape = [
            d.dim_value if d.HasField("dim_value") else None
            for d in onnx_type.shape.dim
        ]
        if actual_shape != row["shape"]:
            raise ValueError("ONNX_PARAMETER_SHAPE_MISMATCH")

        expected_onnx_dtype = onnx.helper.np_dtype_to_tensor_dtype(
            np.dtype(str(row["dtype"]).replace("torch.", ""))
        )
        if onnx_type.elem_type != expected_onnx_dtype:
            raise ValueError("ONNX_PARAMETER_DTYPE_MISMATCH")

    session = ort.InferenceSession(
        str(graph_path),
        providers=["CPUExecutionProvider"],
    )
    if dynamic_batch:
        dimension = graph.graph.input[0].type.tensor_type.shape.dim[0]
        if not dimension.HasField('dim_param'):
            raise ValueError('RUNTIME_CAPABILITY_MISMATCH')
        for batch_size in (1, 4):
            dynamic_probe = probe[:1].repeat(batch_size, *([1] * (probe.ndim-1)))
            dynamic_feeds = {prepared.model_input_name:dynamic_probe.numpy()}
            dynamic_feeds.update({parameter_inputs[i]:weights[name].numpy() for i,name in enumerate(names)})
            dynamic_output = session.run([prepared.model_output_name],dynamic_feeds)[0]
            with torch.no_grad(): dynamic_expected = prepared.reference_forward(model,dynamic_probe).numpy()
            np.testing.assert_allclose(dynamic_output,dynamic_expected,rtol=rtol,atol=atol)
    feeds = {prepared.model_input_name: probe.numpy()}
    feeds.update({
        parameter_inputs[i]: weights[name].numpy()
        for i, name in enumerate(names)
    })

    actual = session.run(
        [prepared.model_output_name], feeds
    )[0]

    with torch.no_grad():
        expected = prepared.reference_forward(
            model, probe
        ).detach().cpu().numpy()

    np.testing.assert_allclose(
        actual, expected, rtol=rtol, atol=atol
    )

    return {
        "status": "verified-local",
        "onnxPath": str(graph_path),
        "modelInput": prepared.model_input_name,
        "modelOutput": prepared.model_output_name,
        "parameterCount": len(names),
        "parameterSignatureFingerprint": (
            prepared.parameter_fingerprint
        ),
        "maxAbsError": float(
            np.max(np.abs(actual - expected))
        ),
        "gates": {
            "parameterIdentity": "PASS",
            "onnxNumerics": "PASS",
            "androidDeviceLoad": "NOT_TESTED",
            "ortTraining": "NOT_GENERATED",
        },
        "artifactSetCreated": False,
        "androidDeviceLoadPassed": False,
    }
