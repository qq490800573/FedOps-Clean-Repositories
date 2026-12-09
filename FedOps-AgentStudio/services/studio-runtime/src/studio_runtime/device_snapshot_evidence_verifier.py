"""Pinned numerical verifier for actual installed-device tensor snapshots."""
import hashlib
import json
import math
import sys

import numpy as np
import torch
from torch.utils.data import DataLoader, TensorDataset, random_split


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=False).encode()


def sha(value):
    return hashlib.sha256(value).hexdigest()


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def verify(inputs):
    snapshot_text = inputs['snapshot'].encode()
    snapshot = json.loads(snapshot_text)
    reference_text = inputs['oracle'].encode()
    reference = json.loads(reference_text)
    scope = inputs['scopeBinding']
    require(sha(snapshot_text) == scope['snapshotSha256'], 'SNAPSHOT_HASH_MISMATCH')
    evidence = inputs['sourceAuthorization']
    require(evidence['identity']['taskId'] == scope['taskId']
            and evidence['identity']['releaseId'] == scope['releaseId']
            and evidence['evidenceDigest'] == sha(reference_text), 'FROZEN_ORACLE_HASH_MISMATCH')
    contract = inputs['contract']
    data, training = contract['data'], contract['training']
    raw = data['rawSourceDeclaration']
    declaration = raw['declaration']
    require(declaration == evidence['declaration'] and sha(canonical(declaration)) == evidence['declarationDigest']
            and sha(canonical(training['sourceEvaluation'])) == evidence['evaluationDigest'],
            'SNAPSHOT_CONTRACT_MISMATCH')
    split = declaration['mapping']['split']
    require(split['policy'] == 'torch-random-split-v1'
            and split['epochOrder'] == 'torch-dataloader-shared-generator-v1', 'UNSUPPORTED_SNAPSHOT_PARTITION')
    dataset_hash = reference.get({'csv':'csvSha256','idx-zip':'zipSha256'}.get(declaration['decoder'], ''))
    require(isinstance(dataset_hash, str) and inputs['dataset']['sha256'] == dataset_hash,
            'SNAPSHOT_DATASET_MISMATCH')
    require(snapshot['shape'] == data['input']['shape'] and snapshot['dtype'] == data['input']['dtype'] == 'float32',
            'SNAPSHOT_INPUT_CONTRACT_MISMATCH')
    rows = snapshot['samples']
    width = math.prod(snapshot['shape'])
    require(0 < width <= 65536 and 1 < len(rows) <= 100000 and len(rows) * width <= 16000000,
            'SNAPSHOT_SIZE_INVALID')
    x = np.asarray([r['values'] for r in rows],dtype='<f4')
    continuous = data['target']['semantic'] == 'continuous'
    require(data['target']['dtype'] == ('float32' if continuous else 'int64'), 'SNAPSHOT_TARGET_CONTRACT_MISMATCH')
    if not continuous:
        require(all(type(r['target']) is int and 0 <= r['target'] < len(data['target']['classes']) for r in rows),
                'SNAPSHOT_CLASS_INDEX_INVALID')
    y = np.asarray([r['target'] for r in rows],dtype='<f4' if continuous else '<i8')
    require(x.shape == (len(rows),width) and y.shape == (len(rows),*data['target']['shape'])
            and np.isfinite(x).all() and np.isfinite(y).all(), 'SNAPSHOT_TENSOR_INVALID')
    partitions = [snapshot[k] for k in ('trainIndices','evalIndices','testIndices')]
    require(all(type(i) is int for part in partitions for i in part), 'SNAPSHOT_INDEX_INVALID')
    require(sorted(i for indices in partitions for i in indices)==list(range(len(rows))), 'SNAPSHOT_PARTITION_INVALID')
    generator = torch.Generator().manual_seed(split['seed'])
    splits = random_split(TensorDataset(torch.from_numpy(x),torch.from_numpy(y)),
                          [len(p) for p in partitions],generator=generator)
    def compare_batches(loader,wanted):
        hx,hy=hashlib.sha256(),hashlib.sha256()
        count=0
        for features,labels in loader:
            count+=len(features)
            hx.update(features.numpy().astype('<f4',copy=False).tobytes())
            hy.update(labels.numpy().astype('<f4' if continuous else '<i8',copy=False).tobytes())
        require((count,hx.hexdigest(),hy.hexdigest())==(wanted['count'],wanted['inputSha256'],wanted['targetSha256']),
                'SNAPSHOT_NUMERICAL_PARITY_MISMATCH')
    for group,indices,name in zip(splits,partitions,('train','validation','test'),strict=True):
        record=reference['orderedPartitions'][name]
        require(group.indices==indices and len(indices)==record['count']
                and sha(canonical(indices))==record['indexSha256'], 'SNAPSHOT_PARTITION_PARITY_MISMATCH')
        if name!='train':
            compare_batches(DataLoader(group,batch_size=training['batchSize']),reference[name])
    loader=DataLoader(splits[0],batch_size=training['batchSize'],shuffle=True,generator=generator)
    require(bool(reference['trainEpochs']), 'SNAPSHOT_ORACLE_MISSING_EPOCHS')
    for epoch in reference['trainEpochs']:
        compare_batches(loader,epoch)
    semantic=dict(declaration=declaration,descriptor={'input':data['input'],'target':data['target']},
                  preprocessing=data['preprocessing'],partition=split,training=training,evaluation=training['sourceEvaluation'])
    return dict(semanticDataContractDigest=sha(canonical(semantic)),frozenDependencies=evidence['sourceFiles'],
                dataset=inputs['dataset'],scope='device-snapshot-numerical-parity',scopeBinding=scope,
                evidenceDigest=sha(canonical(dict(snapshotSha256=sha(snapshot_text),oracleSha256=sha(reference_text),
                                                 torchVersion=torch.__version__))),result='PASS')


if __name__ == '__main__':
    try:
        result = verify(json.load(sys.stdin))
    except (ValueError, KeyError, TypeError, RuntimeError, OverflowError) as error:
        reason = str(error)
        print(reason if reason.startswith(('SNAPSHOT_', 'FROZEN_', 'UNSUPPORTED_')) and reason.isupper()
              else 'SNAPSHOT_VERIFICATION_FAILED', file=sys.stderr)
        raise SystemExit(1) from None
    print(json.dumps(result))
