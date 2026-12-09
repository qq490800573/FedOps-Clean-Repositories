"""Standalone verifier for approved CSV Sources implementing the three-loader contract."""
import base64
import csv
import hashlib
import io
import json
import math
import struct
import sys
import tempfile
from pathlib import Path


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':'),
                                     ensure_ascii=False, allow_nan=False).encode()).hexdigest()


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def numeric(row, rule):
    values = [row[key] for key in rule['aliases'] if key in row and row[key] not in (None, '')]
    require(len(values) == 1, 'CSV_COLUMN_MISSING_OR_AMBIGUOUS')
    text = values[0]
    if rule['trim']:
        text = text.strip()
    if rule['lowercase']:
        text = text.lower()
    categories = rule['categories']
    value = float(text if categories is None else categories[text])
    minimum = rule['strictMinimum']
    require(math.isfinite(value) and (minimum is None or value > minimum), 'CSV_NUMBER_INVALID')
    for step in rule['operators']:
        op = step['operation']
        if op == 'float32':
            value = struct.unpack('f', struct.pack('f', value))[0]
        elif op == 'add':
            value += step['argument']
        elif op == 'subtract':
            value -= step['argument']
        elif op == 'multiply':
            value *= step['argument']
        elif op == 'divide':
            value /= step['argument']
        elif op == 'require-min':
            require(value >= step['argument'], 'CSV_NUMBER_INVALID')
        elif op == 'require-max':
            require(value <= step['argument'], 'CSV_NUMBER_INVALID')
        else:
            require(op == 'identity', 'CSV_OPERATOR_UNSUPPORTED')
    require(math.isfinite(value), 'CSV_NUMBER_INVALID')
    return value


def verify(value):
    import torch
    from torch.utils.data import DataLoader, TensorDataset, random_split

    contract = value['semanticContract']
    source = contract['declaration']
    dataset = value['dataset']
    raw = base64.b64decode(value['datasetBytes'], validate=True)
    require(hashlib.sha256(raw).hexdigest() == dataset['sha256'], 'DATASET_DIGEST_MISMATCH')
    dependencies = {name: base64.b64decode(payload, validate=True)
                    for name, payload in value['dependencyBytes'].items()}
    frozen = {name: hashlib.sha256(payload).hexdigest() for name, payload in dependencies.items()}
    require(frozen == value['frozenDependencies'], 'DEPENDENCY_DIGEST_MISMATCH')
    loader_path = 'federated_task/local_training/data_preparation.py'
    evaluation = contract['evaluation']
    require(evaluation['sourcePath'] == 'federated_task/local_training/training.py'
            and frozen[evaluation['sourcePath']] == evaluation['sourceSha256'], 'EVALUATION_SOURCE_MISMATCH')
    require(source['decoder'] == 'csv' and value['scope'] == 'semantic-data-contract', 'SCOPE_UNSUPPORTED')
    prepared = contract['preprocessing']['preparedMapping']
    require(prepared['datasetId'] == dataset['id'] and contract['preprocessing']['runtime'] == [{'op': 'identity'}],
            'PREPROCESSING_MISMATCH')
    descriptor = contract['descriptor']
    input_tensor, target = descriptor['input'], descriptor['target']
    require(input_tensor['dtype'] == 'float32', 'INPUT_DTYPE_UNSUPPORTED')
    split = contract['partition']['split']
    batch = contract['partition']['batching']
    require(split['policy'] == 'torch-random-split-v1' and split['generatorSharing'] == 'split-and-training'
            and split['evalPartition'] == 'validation' and split['minimumPartitionSize'] == 1
            and batch == {'order': 'torch-dataloader-v1', 'dropLast': False, 'seed': split['seed']},
            'PARTITION_CONTRACT_UNSUPPORTED')
    reader = csv.DictReader(io.StringIO(raw.decode('utf-8-sig'), newline=''))
    require(reader.fieldnames and len(set(reader.fieldnames)) == len(reader.fieldnames), 'CSV_HEADER_INVALID')
    rows = list(reader)
    require(prepared['minimumRows'] <= len(rows) <= 100_000 and None not in reader.fieldnames,
            'CSV_SIZE_UNSUPPORTED')
    require(all(None not in row for row in rows), 'CSV_ROW_WIDTH_INVALID')
    rules = prepared['columnRules']
    features = prepared['featureColumns']
    x = torch.tensor([[numeric(row, rules[field]) for field in features] for row in rows], dtype=torch.float32)
    x = x.reshape(len(rows), *input_tensor['shape'])
    labels = [numeric(row, rules[prepared['targetColumn']]) for row in rows]
    if target['dtype'] == 'int64':
        require(all(item.is_integer() and 0 <= item < len(target['classes']) for item in labels),
                'TARGET_CLASS_INVALID')
    else:
        require(target['dtype'] == 'float32', 'TARGET_DTYPE_UNSUPPORTED')
    y = torch.tensor(labels, dtype=getattr(torch, target['dtype'])).reshape(len(rows), *target['shape'])

    # The issuer independently pins the exact executable dependency set in operator policy.
    namespace = {'__name__': 'verified_model_data_loader'}
    exec(compile(dependencies[loader_path], loader_path, 'exec'), namespace)
    size = contract['training']['batchSize']
    counts = [max(1, int(len(rows) * split[key])) for key in ('validationFraction', 'testFraction')]
    generator = torch.Generator().manual_seed(split['seed'])
    reference = random_split(TensorDataset(x, y), [len(rows) - sum(counts), *counts], generator=generator)
    expected_loaders = [DataLoader(part, batch_size=size, shuffle=i == 0,
                                   generator=generator if i == 0 else None)
                        for i, part in enumerate(reference)]

    def check_partition(actual, expected):
        require(actual.dataset.indices == expected.dataset.indices and not actual.drop_last
                and actual.batch_size == size, 'PARTITION_MISMATCH')
        x_actual, y_actual = actual.dataset.dataset.tensors
        require(x_actual.dtype == x.dtype and x_actual.shape == x.shape and torch.equal(x_actual, x)
                and y_actual.dtype == y.dtype and torch.equal(y_actual.reshape(y.shape), y),
                'TENSOR_MISMATCH')
        for (a, b), (c, d) in zip(actual, expected, strict=True):
            require(torch.equal(a, c) and torch.equal(b.reshape(d.shape), d), 'BATCH_MISMATCH')

    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / 'fixture.csv'
        path.write_bytes(raw)
        actual_loaders = namespace['load_partition'](
            dataset['id'], split['validationFraction'], size, data_root=str(path), seed=split['seed'])
        for actual, expected in zip(actual_loaders, expected_loaders, strict=True):
            check_partition(actual, expected)
        independently_evaluated = namespace['gl_model_torch_validation'](size, data_root=str(path))
        check_partition(independently_evaluated, expected_loaders[2])
    receipt = {
        'scope': 'semantic-data-contract', 'scopeBinding': value['scopeBinding'],
        'dataset': dataset, 'frozenDependencies': frozen,
        'semanticDataContractDigest': digest(contract),
    }
    return {**receipt, 'evidenceDigest': digest(receipt), 'result': 'PASS'}


if __name__ == '__main__':
    try:
        print(json.dumps(verify(json.load(sys.stdin))))
    except Exception:
        # Input errors and Source exceptions may contain data values.
        sys.exit('SEMANTIC_CSV_VERIFICATION_FAILED')
