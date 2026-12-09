"""Resolve prepared data mappings from validated Source declarations."""

from copy import deepcopy

from .android_source import digest
from .main_python_device_provider import validate_raw_mapping


def _validated_source(data_contract, dataset_id):
    if not isinstance(dataset_id, str) or not dataset_id.strip():
        raise ValueError('PREPARED_DATASET_ID_REQUIRED')
    data = data_contract['data']
    evidence = data['rawSourceDeclaration']
    source = deepcopy(evidence['declaration'])
    descriptor = {
        'input': {k: data['input'][k] for k in ('shape', 'dtype')},
        'target': {k: data['target'][k] for k in ('shape', 'dtype', 'semantic')},
    }
    if evidence['sourceDataContractSha256'] != data['sourceDataContractSha256']:
        raise ValueError('PREPARED_SOURCE_IDENTITY_MISMATCH')
    validate_raw_mapping(source, descriptor)
    if digest(source) != evidence['declarationDigest']:
        raise ValueError('PREPARED_SOURCE_DECLARATION_CHANGED')
    return data, evidence, source


def prepared_csv_mapping(data_contract, *, dataset_id):
    data, evidence, source = _validated_source(data_contract, dataset_id)
    mapping = source['mapping']
    if source['decoder'] != 'csv' or mapping['split'].get('epochOrder') != 'torch-dataloader-shared-generator-v1':
        raise ValueError('PREPARED_SOURCE_RECIPE_UNSUPPORTED')

    def column_rule(column):
        return {
            'aliases': column.get('aliases', [column['column']]),
            'trim': column['trim'],
            'lowercase': column['lowercase'],
            'categories': column['categories'],
            'operators': column['operators'],
            'strictMinimum': column.get('strictMinimum'),
        }

    features = mapping['features']
    target = mapping['targetColumn']
    split = mapping['split']
    return {
        'sourceDataContractSha256': data['sourceDataContractSha256'],
        'sourceDeclarationDigest': evidence['declarationDigest'],
        'sourceMapping': {
            'datasetId': dataset_id,
            'featureColumns': [column['column'] for column in features],
            'targetColumn': target['column'],
            'minimumRows': mapping.get('minimumRows', 3),
            'columnRules': {column['column']: column_rule(column) for column in [*features, target]},
        },
        'split': {k: split[k] for k in ('policy', 'seed', 'validationFraction', 'testFraction')}
            | {'generatorSharing': 'split-and-training', 'evalPartition': 'validation', 'minimumPartitionSize': 1},
        'batching': {'order': 'torch-dataloader-v1', 'dropLast': False, 'seed': split['seed']},
        'status': 'REQUIRES_FORMAL_DATA_VERIFICATION',
    }


def image_partition_projection(contract):
    """Expose only bounded partition sizes and evaluation policy from the protected Job."""
    partition = contract.get('partition') if isinstance(contract, dict) else None
    if not isinstance(partition, dict):
        raise ValueError('PREPARED_IMAGE_PARTITION_REQUIRED')
    counts = partition.get('counts')
    evaluation = partition.get('evaluationPartition')
    if (not isinstance(counts, list) or len(counts) != 3
            or any(type(n) is not int or n <= 0 for n in counts)
            or sum(counts) > 262144 or evaluation not in ('test', 'independent-dataset')):
        raise ValueError('PREPARED_IMAGE_PARTITION_INVALID')
    return {'counts': list(counts), 'evaluationPartition': evaluation}


def prepared_mapping_and_digest(declaration, statement, binding):
    """Recompute the verifier input contract from source and protected dataset metadata."""
    from .trusted_data_evidence import semantic_data_digest

    data, training = declaration['data'], declaration['training']
    dataset_id = binding['dataset']['id']
    decoder = statement['declaration'].get('decoder')
    if digest(statement['declaration']) != data['rawSourceDeclaration']['declarationDigest']:
        raise ValueError('PREPARED_SOURCE_DECLARATION_CHANGED')
    if decoder == 'csv':
        if 'imagePartition' in binding:
            raise ValueError('PREPARED_SOURCE_RECIPE_UNSUPPORTED')
        mapping = prepared_csv_mapping(declaration, dataset_id=dataset_id)
        return mapping, semantic_data_digest(
            declaration=statement['declaration'],
            descriptor={k: data[k] for k in ('input', 'target')},
            preprocessing={'preparedMapping': mapping['sourceMapping'], 'runtime': data['preprocessing']},
            partition={'split': mapping['split'], 'batching': mapping['batching']},
            training={k: v for k, v in training.items() if k != 'sourceEvaluation'},
            evaluation=training['sourceEvaluation'])
    if decoder != 'idx-pair':
        raise ValueError('PREPARED_SOURCE_RECIPE_UNSUPPORTED')

    data, evidence, source = _validated_source(declaration, dataset_id)
    recipe = source['mapping']
    split = recipe['split']
    partition = image_partition_projection({'partition': binding.get('imagePartition')})
    counts = partition['counts']
    size = sum(counts)
    classes = data['target'].get('classes')
    shape = source['modelInput']['shape']
    if (source['decoder'] != decoder or recipe['layout'] != 'prepend-single-channel'
            or len(shape) != 3 or shape[0] != 1 or data['preprocessing'] != [{'op': 'identity'}]
            or source['target']['semantic'] != 'class-index'
            or not isinstance(classes, list) or len(classes) < 2
            or any(type(i) is not int or i != n for n, i in enumerate(classes))
            or declaration['model']['output']['shape'] != [len(classes)]
            or training['loss'] != 'CrossEntropyLoss' or type(training.get('batchSize')) is not int
            or not 1 <= training['batchSize'] <= 1024
            or training.get('federatedEvaluationPartition') not in ('test', 'validation')
            or split.get('epochOrder') != 'torch-dataloader-shared-generator-v1'
            or counts[1:] != [int(size * split[k]) for k in ('validationFraction', 'testFraction')]):
        raise ValueError('PREPARED_IMAGE_SOURCE_CONTRACT_MISMATCH')
    ops = recipe['pixelOperators']
    if ([step['operation'] for step in ops] != ['divide', 'float32', 'subtract', 'float32', 'divide', 'float32']
            or ops[0]['argument'] != 255 or ops[4]['argument'] <= 0):
        raise ValueError('PREPARED_IMAGE_NORMALIZATION_UNSUPPORTED')
    batching = {'batchSize': training['batchSize'], 'dropLast': False, 'shuffle': 'train-only'}
    partition = {**partition, 'algorithm': split['policy'], 'seed': split['seed'], 'batching': batching}
    contract = {
        'descriptor': {'input': {**source['modelInput'], 'channelOrder': 'CHW'},
                       'target': {'dtype': 'int64', 'shape': [], 'classes': classes}},
        'outputLogits': len(classes), 'training': {'loss': training['loss']},
        'preprocessing': {'runtime': data['preprocessing'],
                          'source': {'op': 'unit-scale-channel-normalize',
                                     'mean': [float(ops[2]['argument'])], 'std': [float(ops[4]['argument'])]}},
        'partition': partition,
    }
    expected = digest(contract)
    if binding.get('authorization', {}).get('semanticDataContractDigest') != expected:
        raise ValueError('SOURCE_SEMANTIC_IMAGE_CONTRACT_MISMATCH')
    mapping = {
        'sourceDeclarationDigest': evidence['declarationDigest'],
        'sourceDataContractSha256': data['sourceDataContractSha256'],
        'sourceMapping': {'datasetId': dataset_id, **{k: recipe[k] for k in
                          ('idxInputEntry', 'idxTargetEntry', 'layout', 'pixelOperators')}},
        'split': {k: split[k] for k in ('policy', 'seed', 'validationFraction', 'testFraction')}
                 | {'generatorSharing': 'split-and-training', 'evalPartition': 'validation', 'minimumPartitionSize': 1},
        'batching': {'order': 'torch-dataloader-v1', 'dropLast': False, 'seed': split['seed']},
        'verificationEvaluationPartition': partition['evaluationPartition'],
    }
    return mapping, expected
