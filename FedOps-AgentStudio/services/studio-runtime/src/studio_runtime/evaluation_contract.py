"""Source-bound evaluation evidence for Android conversion (v1).

Static-only: never import or execute untrusted federated_task code.
Does not certify cross-runtime metric equivalence. Verification of metrics,
sampling, and numerical parity remains a separate E2E gate.
"""
from __future__ import annotations

import ast
import hashlib
from pathlib import Path

from .android_conversion_contract import blocked

VERSION = 'source-evaluation-ast-v1'
TRAINING = 'federated_task/local_training/training.py'
_ALLOWED_LOSS = {'CrossEntropyLoss': 'classification', 'MSELoss': 'regression'}


def _reject(reason):
    blocked('MISSING_DATA_CONTRACT', reason)


def _name(node):
    if isinstance(node, ast.Name):
        return node.id
    if isinstance(node, ast.Attribute):
        return _name(node.value) + '.' + node.attr
    return ''


def _loss_from(fn):
    matches = []
    for node in ast.walk(fn):
        if not isinstance(node, ast.Call):
            continue
        callee = _name(node.func)
        if callee not in ('nn.CrossEntropyLoss', 'torch.nn.CrossEntropyLoss',
                          'nn.MSELoss', 'torch.nn.MSELoss'):
            continue
        if node.args or len(node.keywords) > 1:
            _reject('Evaluation loss constructor is not statically supported')
        if node.keywords:
            kw = node.keywords[0]
            if kw.arg != 'reduction' or not isinstance(kw.value, ast.Constant) or kw.value.value != 'mean':
                _reject('Only explicit/default mean loss reduction is supported')
        matches.append(callee.rsplit('.', 1)[-1])
    if len(matches) != 1:
        _reject('Exactly one explicit loss constructor is required per function')
    return matches[0]


def _function(tree, name):
    hits = [node for node in tree.body
            if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)) and node.name == name]
    if len(hits) != 1 or not isinstance(hits[0], ast.FunctionDef):
        _reject('A unique synchronous ' + name + ' function is required')
    return hits[0]


def _expr(expression):
    # An expression is evidence, not an interpreted Android metric recipe.
    encoded = ast.dump(expression, annotate_fields=True, include_attributes=False)
    return hashlib.sha256(encoded.encode('utf-8')).hexdigest()


def _evaluation_return(fn):
    # Do not mistake an inner/nested function's return for the evaluator return.
    nested = [n for n in ast.walk(fn) if n is not fn and
              isinstance(n, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda))]
    if nested:
        _reject('Nested evaluator logic needs an explicit source declaration')
    returns = [n.value for n in ast.walk(fn) if isinstance(n, ast.Return)]
    if len(returns) != 1 or not isinstance(returns[0], ast.Tuple) or len(returns[0].elts) != 3:
        _reject('evaluate_model must have one tuple return (loss, metric, details)')
    loss, primary, details = returns[0].elts
    if not isinstance(details, ast.Dict) or len(details.keys) > 32:
        _reject('Evaluation details must be a bounded literal-key dict')
    auxiliary = {}
    for key, value in zip(details.keys, details.values):
        if not isinstance(key, ast.Constant) or not isinstance(key.value, str) or not key.value or key.value in auxiliary:
            _reject('Evaluation metric keys must be unique string literals')
        auxiliary[key.value] = _expr(value)
    return {'lossExpressionAstSha256': _expr(loss),
            'primaryExpressionAstSha256': _expr(primary),
            'auxiliaryExpressionAstSha256': auxiliary}


def derive_evaluation_contract(root, output_shape):
    """Produce deterministic evidence bound to an immutable Source file.

    Loss identity and evaluator syntax are statically verified. Metric expressions
    are fingerprinted, NOT interpreted or claimed as equivalent to Android output.
    The consumer must not treat this result as runtime parity certification.
    """
    if (not isinstance(output_shape, (list, tuple)) or not 1 <= len(output_shape) <= 8
            or any(type(x) is not int or not 1 <= x <= 65536 for x in output_shape)):
        _reject('Model output shape must be bounded positive dimensions')
    supplied = Path(root)
    if supplied.is_symlink():
        blocked('SOURCE_IDENTITY_MISMATCH', 'Published Source root symlink rejected')
    try:
        base = supplied.resolve(strict=True)
    except (OSError, RuntimeError):
        _reject('Published Source root unavailable')
    if not base.is_dir():
        _reject('Published Source root is not a directory')
    path = base
    for part in Path(TRAINING).parts:
        path = path / part
        if path.is_symlink():
            blocked('SOURCE_IDENTITY_MISMATCH', 'Source evaluation evidence symlink rejected')
    if not path.is_file():
        _reject('Required Published evaluation source file is missing')
    try:
        if path.stat().st_size > 1024 * 1024:
            _reject('Evaluation Source file exceeds static analysis limit')
        raw = path.read_bytes()
        source = raw.decode('utf-8')
        tree = ast.parse(source, filename=TRAINING)
    except (OSError, UnicodeError, SyntaxError):
        _reject('Evaluation Source cannot be parsed safely')
    evaluator = _function(tree, 'evaluate_model')
    train = _function(tree, 'train_model')
    eval_loss, train_loss = _loss_from(evaluator), _loss_from(train)
    if eval_loss != train_loss:
        _reject('Train/evaluation loss differs; explicit compatible policy required')
    returns = _evaluation_return(evaluator)
    return {
        'schemaVersion': VERSION,
        'attestation': 'static-source-ast-only',
        'runtimeEvaluationParity': 'NOT_VERIFIED',
        'source': {'path': TRAINING, 'sha256': hashlib.sha256(raw).hexdigest()},
        'evaluation': {
            'entrypoint': 'evaluate_model',
            'functionAstSha256': _expr(evaluator),
            'loss': eval_loss,
            'lossReduction': 'mean',
            'expectedTaskKindFromLoss': _ALLOWED_LOSS[eval_loss],
            'outputShape': list(output_shape),
            **returns,
        },
    }
