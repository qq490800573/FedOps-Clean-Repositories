"""Versioned Python contract; all differences are declared by the Task."""
from __future__ import annotations
import hashlib,json,os

VERSION='maincompat-python/1'
def validate(config):
    model=config.get('model',{});size=model.get('output_size')
    if type(size) is not int or size<1:raise ValueError('CONTRACT_MODEL_OUTPUT_SIZE: model.output_size must be a positive integer')
    c=config.get('execution_contract',{})
    if c.get('version')!=VERSION:raise ValueError('CONTRACT_VERSION_REQUIRED: execution_contract.version')
    kind=c.get('training_type');loss=c.get('loss');output=c.get('output',{})
    if kind not in ['classification','regression','sequence-classification']:raise ValueError('CONTRACT_TRAINING_TYPE_INVALID')
    regression=kind=='regression'
    if loss!=('MSE' if regression else 'CrossEntropy'):raise ValueError('CONTRACT_LOSS_OUTPUT_MISMATCH')
    if output.get('semantic')!=('continuous' if regression else 'logits') or output.get('dtype')!='float32':raise ValueError('CONTRACT_OUTPUT_SCHEMA_INVALID')
    if output.get('width')!=size:raise ValueError('CONTRACT_OUTPUT_WIDTH_MISMATCH')
    return c

def client_identity():
    value=os.environ.get('FEDOPS_CLIENT_ID','')
    if not value.startswith('session:') or len(value)!=72:raise ValueError('AUTHORIZED_CLIENT_SESSION_REQUIRED')
    return value

def normalize_metrics(metrics,regression):
    result=dict(metrics or {})
    if regression:
        for key in list(result):
            if key=='accuracy' or key.endswith('_accuracy'):
                mae=key.replace('accuracy','mae');result.setdefault(mae,result[key]);del result[key]
    return result
