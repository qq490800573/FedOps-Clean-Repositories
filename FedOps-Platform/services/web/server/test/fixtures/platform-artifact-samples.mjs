const hash = 'a'.repeat(64);
export const bundle = {
  schemaVersion: '1.0.0', taskId: 'task-id', modelVersionId: 'model-id', artifactSetId: 'artifact-id', targetPlatform: 'android',
  runtime: { id: 'fedops.android.example', versionRange: '>=1.0.0 <2.0.0', requiredCapabilities: ['full-model-training', 'parameter-roundtrip'] },
  modelContract: { parameterSignatureFingerprint: hash, architectureId: 'example-architecture-v1', parameters: [{ name: 'layer.weight', shape: [2,2], dtype: 'float32' }] },
  dataContract: { contractId: 'example-data', fingerprint: hash, preprocessingFingerprint: hash },
  trainingContract: { contractId: 'example-train', fingerprint: hash, optimizer: 'SGD', loss: 'cross-entropy', configSource: 'campaign-fit-ins' },
  files: [{ path: 'models/inference.onnx', role: 'inference', size: 10, sha256: hash }], sourceFingerprint: hash, modelSha256: hash,
};
export const device = { schemaVersion: '1.0.0', platform: 'android', supportedContracts: [{ name: 'fedops.device-bundle', major: 1, minMinor: 0, maxMinor: 0 }],
  runtimeProviders: [{ id: 'fedops.android.example', version: '1.1.0', capabilities: ['full-model-training', 'parameter-roundtrip'],
    modelArchitectureIds: ['example-architecture-v1'], parameterSignatureFingerprints: [hash], dataContractFingerprints: [hash], trainingContractFingerprints: [hash] }] };
export const binding = { schemaVersion: '1.0.0', taskId: 'task-id', releaseId: 'release-id', modelVersionId: 'model-id', artifactSets: [{ artifactSetId: 'artifact-id', targetPlatform: 'android', runtimeProviderId: 'fedops.android.example', manifestSha256: hash }] };
export const artifactSet = { ...structuredClone(bundle), status: 'ready', converter: { id: 'example-converter', version: '1.0.0', configurationSha256: hash }, fileStorage: [{ path: 'models/inference.onnx', storageKind: 'registry-blob', storageReference: 'opaque-internal-key' }] };
