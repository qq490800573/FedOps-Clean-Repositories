"""Actual ORT/PyTorch numeric reference; deterministic unit inputs, never FL evidence."""
import hashlib
import json
import sys
from pathlib import Path
import numpy as np
import onnxruntime as ort
import torch
from onnxruntime.training.api import CheckpointState, Module, Optimizer

root = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else Path('/tmp/fedops-r6-reference-20261025')
manifest = json.loads((root / 'installed-manifest.json').read_text())
for file in manifest['downloads']:
    path = root / file['path']
    if path.is_file():
        assert path.stat().st_size == file['size']
        assert hashlib.sha256(path.read_bytes()).hexdigest() == file['sha256']
assert ort.__version__ == '1.19.2'
torch.set_num_threads(1)
specs = manifest['deviceBundle']['modelContract']['parameters']
state = CheckpointState.load_checkpoint(root / 'model/checkpoint')
options = ort.SessionOptions()
options.intra_op_num_threads = options.inter_op_num_threads = 1
ort.set_seed(1701)
module = Module(root / 'model/training_model.onnx', state, root / 'model/eval_model.onnx', session_options=options)
optimizer = Optimizer(root / 'model/optimizer_model.onnx', module)
optimizer.set_learning_rate(0.001)
inputs = np.stack([np.sin(np.arange(256, dtype=np.float32) * np.float32(0.07 + i * 0.03)) for i in range(2)])[:, None, :]
inputs = ((inputs - inputs.mean(axis=-1, keepdims=True)) / (inputs.std(axis=-1, keepdims=True) + np.float32(1e-6))).astype(np.float32)
labels = np.array([0, 2], dtype=np.int64)
initial = [state.parameters[s['name']].data.copy() for s in specs]
module.eval()
eval_loss, eval_logits = module(inputs, labels)
module.train(); module.lazy_reset_grad()
loss, logits = module(inputs, labels)
assert np.isfinite(loss)
gradients = [state.parameters[s['name']].grad.copy() for s in specs]
parameters = [torch.nn.Parameter(torch.from_numpy(a.copy())) for a in initial]
reference = torch.optim.AdamW(parameters, lr=0.001, betas=(0.9, 0.999), eps=1e-8, weight_decay=1e-4)
for parameter, gradient in zip(parameters, gradients):
    parameter.grad = torch.from_numpy(gradient)
torch.nn.utils.clip_grad_norm_(parameters, 5.0)
reference.step(); optimizer.step()
updated = [state.parameters[s['name']].data.copy() for s in specs]
max_error = max(float(np.max(np.abs(a - p.detach().numpy()))) for a, p in zip(updated, parameters))
for actual, parameter in zip(updated, parameters):
    np.testing.assert_allclose(actual, parameter.detach().numpy(), rtol=1e-4, atol=2e-6)
CheckpointState.save_checkpoint(state, root / 'parity-optimizer-checkpoint', include_optimizer_state=True)
print(json.dumps({'scope': 'deterministic-unit-probe-not-ecg-training-data', 'seed': 1701,
    'artifactSetManifestSha256': manifest['artifactSetManifestSha256'],
    'ortVersion': ort.__version__, 'optimizerReference': 'torch.optim.AdamW with measured ORT gradients, clip_grad_norm=5',
    'optimizerReferenceMaxAbsError': max_error, 'inputs': inputs.tolist(), 'labels': labels.tolist(),
    'expectedEvalLoss': float(eval_loss), 'expectedLoss': float(loss),
    'parameters': [dict(spec, values=a.reshape(-1).tolist()) for spec, a in zip(specs, updated)]}, separators=(',', ':')))
