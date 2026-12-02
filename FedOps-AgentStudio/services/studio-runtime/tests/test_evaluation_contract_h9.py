from pathlib import Path
import hashlib

import pytest

from studio_runtime.formal_training_profile import resolve_source_evaluation


SOURCE = (Path(__file__).parent / 'fixtures' / 'scalar_regression_evaluation.py.txt').read_bytes()


def resolve(source=SOURCE, shape=None):
    return resolve_source_evaluation(source, [1] if shape is None else shape, 'MSELoss')


def test_source_defined_tolerances_and_identity():
    result = resolve()
    assert result['absoluteTolerance'] == 1.25
    assert result['relativeTolerance'] == .07
    assert result['lossReduction'] == 'sum-squared-error-per-example'
    assert result['primaryMetric'] == 'accuracy'
    assert result['additionalMetrics'] == ['mae', 'rmse']
    assert result['sourceSha256'] == hashlib.sha256(SOURCE).hexdigest()
    assert resolve(SOURCE + b'# Revised source\n')['sourceSha256'] != result['sourceSha256']


@pytest.mark.parametrize(('before', 'after'), [
    (b'torch.square(errors)', b'torch.abs(errors)'),
    (b'math.sqrt(mse)', b'mse'),
    (b'within_tolerance / max(1, samples)', b'0.0'),
    (b'samples += int(labels.size(0))', b'samples += 1'),
    (b'return mse,', b'return mse * 2,'),
])
def test_unknown_evaluation_semantics_block(before, after):
    assert before in SOURCE
    with pytest.raises(ValueError, match='FORMAL_EVALUATION_RECIPE_UNSUPPORTED'):
        resolve(SOURCE.replace(before, after))


def test_unsupported_shape_negative_tolerance_and_runtime_rebinding():
    with pytest.raises(ValueError, match='FORMAL_EVALUATION_SHAPE_OR_LOSS_UNSUPPORTED'):
        resolve(shape=[2])
    with pytest.raises(ValueError, match='FORMAL_EVALUATION_TOLERANCE_UNSUPPORTED|FORMAL_EVALUATION_RECIPE_UNSUPPORTED'):
        resolve(SOURCE.replace(b'1.25)', b'-1.25)'))
    with pytest.raises(ValueError, match='FORMAL_EVALUATION_MODULE_BINDINGS_UNSUPPORTED'):
        resolve(SOURCE + b'\ntorch.square = altered\n')
