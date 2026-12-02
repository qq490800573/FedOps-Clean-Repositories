import pytest
from studio_runtime.server_training import training_semantics,runtime_requirements,capability_manifest,SERVER_CAPABILITIES

def training(**overrides):
 return {'training':{'conversionSchemaVersion':'1.2.0','loss':'MSELoss','lossReduction':'mean','optimizer':'Adam','learningRate':.001,'optimizerParameters':{'betas':[.9,.999],'weightDecay':0.,'epsilon':1e-8,'maxGradientNorm':None},**overrides}}

def test_mean_mse_is_explicit_and_server_capability_not_android_claim():
 assert training_semantics(training())['loss']=='MSELoss'
 assert 'tensor-regression-mse-v1' in SERVER_CAPABILITIES
 assert capability_manifest()['deviceTrainingVerified'] is False

@pytest.mark.parametrize('options',[{'lossReduction':'sum'},{'conversionSchemaVersion':'1.1.0'},{'optimizer':'SGD'}])
def test_unsupported_loss_schema_optimizer_are_rejected(options):
 with pytest.raises(ValueError):training_semantics(training(**options))

def test_required_capabilities_are_never_silently_discarded():
 value=runtime_requirements({'requiredCapabilities':['tensor-regression-mse-v1','future-unsupported']},{'runtimeTarget':{},'semantics':{}})
 assert {'tensor-regression-mse-v1','future-unsupported'}<=set(value['requiredCapabilities'])


def test_legacy_main_derived_mean_abi_is_preserved_without_weakening_graph_source():
 old=training();old['training'].pop('lossReduction')
 with pytest.raises(ValueError):training_semantics(old)
 old['training']['fitInsProtocol']={'origin':'server-campaign-fit-ins'}
 old['runtimeRequirements']={'pythonExecutionContract':{'loss':'MSE'}}
 assert training_semantics(old)['reduction']=='mean'
