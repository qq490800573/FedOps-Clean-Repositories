"""Task-independent ONNX export stabilization."""

from pathlib import Path


def stabilize_onnx_export(graph_path: Path) -> None:
    """Package ONNX external data into a self-contained model."""

    import os
    import tempfile
    import onnx

    graph_path = Path(graph_path).resolve(strict=True)
    original = onnx.load(str(graph_path), load_external_data=True)

    input_names = [value.name for value in original.graph.input]
    output_names = [value.name for value in original.graph.output]

    fd, temporary_name = tempfile.mkstemp(
        prefix=".onnx-stable-",
        suffix=".onnx",
        dir=str(graph_path.parent),
    )
    os.close(fd)
    temporary = Path(temporary_name)

    try:
        onnx.save_model(
            original,
            str(temporary),
            save_as_external_data=False,
        )

        onnx.checker.check_model(str(temporary))

        verified = onnx.load(
            str(temporary),
            load_external_data=False,
        )

        if [value.name for value in verified.graph.input] != input_names:
            raise ValueError("ONNX_INPUTS_CHANGED")

        if [value.name for value in verified.graph.output] != output_names:
            raise ValueError("ONNX_OUTPUTS_CHANGED")

        if any(
            tensor.data_location == onnx.TensorProto.EXTERNAL
            for tensor in verified.graph.initializer
        ):
            raise ValueError("ONNX_EXTERNAL_DATA_REMAINING")

        os.replace(temporary, graph_path)

    finally:
        temporary.unlink(missing_ok=True)
