"""Self-contained synthetic Source/review fixtures; no deployment exports or secrets."""
from studio_runtime.device_contract_snapshot import build_snapshot, digest
from studio_runtime.android_source import CONFIGURATION

USER_ID = 'c' * 24
RUN_ID = '11111111-1111-4111-8111-111111111111'

def authority_binding():
    return {'schemaVersion': '1.0.0', 'authorityId': 'synthetic-authority',
            'canonicalServerId': 'canonical-fixture', 'historicalServerIds': ['main'],
            'backendBaseUrl': 'http://backend.invalid/fedops',
            'sessionBaseUrls': ['http://backend.invalid/fedops', 'https://backend.invalid/fedops']}

def owner_review_row():
    tensors = [{'name': 'weight', 'shape': [1], 'dtype': 'float32', 'elements': 1}]
    fingerprint = digest(tensors)
    source = {'schemaVersion': '1.0.0', 'serverId': 'main', 'accountKey': 'synthetic-source-account',
              'localProjectId': 'local:synthetic', 'taskId': 'a' * 24,
              'releaseId': 'release-11111111-1111-4111-8111-111111111111', 'revision': 1,
              'modelVersionId': 'b' * 24, 'checkpointSha256': '1' * 64,
              'parameterSignatureFingerprint': fingerprint, 'sourceInventoryDigest': digest([]),
              'configurationDigest': digest(CONFIGURATION), 'sourceReleaseBundleSha256': '2' * 64,
              'sourceReleaseManifestSha256': '3' * 64, 'runtimeProtocolDigest': digest([]),
              'sourceCatalogDigest': digest({})}
    source['sourceIdentityDigest'] = digest(source)
    source.update(verifiedAt='2026-01-01T00:00:00Z', releaseStatusAtVerification='published')
    evidence = {'schemaVersion': '1.0.0', 'provider': {'id': 'synthetic', 'version': '1'},
                'files': [{'path': 'model/model.onnx', 'size': 1, 'sha256': '4' * 64}]}
    evidence['deviceEvidenceDigest'] = digest(evidence)
    identity = {k: source[k] for k in ('taskId', 'modelVersionId', 'checkpointSha256', 'parameterSignatureFingerprint')}
    contracts = {
        'parameter': {'contractId': 'synthetic-parameter', 'signatureFingerprint': fingerprint,
                      'tensors': tensors, 'transport': 'numpy.ndarray.v1', 'framework': 'torch',
                      'architectureId': 'synthetic-linear'},
        'data': {'contractId': 'synthetic-data', 'catalog': {'fixture': 'generated'}},
        'preprocessing': {'protocolId': 'identity', 'version': '1', 'steps': [{'operation': 'identity'}]},
        'training': {'contractId': 'synthetic-training', 'optimizer': 'SGD', 'loss': 'MSELoss',
                     'fitInsProtocol': {'origin': 'server-campaign-fit-ins', 'fields': {'batch_size': 'int'}}},
        'runtimeRequirements': {'requiredCapabilities': ['local-inference'], 'deviceVerification': 'unverified'}}
    binding = {'schemaVersion': '1.0.0', 'sourceProvenance': source,
               'sourceIdentityDigest': source['sourceIdentityDigest'], 'conversionRunId': RUN_ID,
               'bundleSha256': '5' * 64, 'executionEvidenceDigest': evidence['deviceEvidenceDigest']}
    snapshot = build_snapshot(model_identity=identity, execution_evidence=evidence,
                              contracts=contracts, source_binding=binding)
    run = {'runId': RUN_ID, 'kind': 'generic-device-artifact-verify', 'status': 'succeeded',
           'result': {'runId': RUN_ID, 'sourceProvenance': source}}
    artifact = {'conversionRunId': RUN_ID, 'sourceIdentityDigest': source['sourceIdentityDigest'],
                'archiveSha256': binding['bundleSha256'], 'verificationBundleId': '6' * 64,
                'files': [{'path': 'model/model.onnx', 'size': 1, 'sha256': '4' * 64, 'status': 'verified'}]}
    return {'snapshot': snapshot, 'run': run, 'artifact': artifact}

def callback_row():
    row = owner_review_row(); snapshot = row['snapshot']; source = snapshot['sourceBinding']['sourceProvenance']
    manifest = {'schemaVersion': '1.2.0', 'taskId': source['taskId'], 'modelVersionId': source['modelVersionId'],
                'artifactSetId': 'synthetic-set', 'provenance': {'source': source, 'conversionRunId': RUN_ID,
                    'snapshotDigest': snapshot['snapshotDigest'], 'approvalRecordDigest': '7' * 64,
                    'runtimeEvidenceDigest': '8' * 64}}
    return {'manifest': manifest, 'reviewerIdentity': USER_ID, 'artifactSetManifestSha256': digest(manifest)}
