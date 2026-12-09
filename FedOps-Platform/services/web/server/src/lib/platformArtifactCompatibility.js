import semver from 'semver';
import { validatePlatformArtifactContract } from './platformArtifactContracts.js';

const result = (code, detail = null) => ({ compatible: code === 'COMPATIBLE', reasonCode: code, detail });

// Pure declared-capability matching. Authorization, Release selection and byte validation are upstream responsibilities.
export const resolvePlatformArtifactCompatibility = (bundle, device) => {
  const artifactValidation = validatePlatformArtifactContract('device-bundle', bundle);
  const deviceValidation = validatePlatformArtifactContract('device-capabilities', device);
  if (!artifactValidation.valid || !deviceValidation.valid) {
    return result('INVALID_CONTRACT', { artifact: artifactValidation, device: deviceValidation });
  }
  const minor = Number(bundle.schemaVersion.split('.')[1]);
  if (!device.supportedContracts.some(c => c.name === 'fedops.device-bundle' && c.major === 1 && c.minMinor <= minor && minor <= c.maxMinor)) {
    return result('CONTRACT_UNSUPPORTED');
  }
  if (bundle.targetPlatform !== device.platform) return result('PLATFORM_MISMATCH');
  const providers = device.runtimeProviders.filter(p => p.id === bundle.runtime.id);
  const provider = providers.find(p => semver.valid(p.version) && semver.validRange(bundle.runtime.versionRange)
    && semver.satisfies(p.version, bundle.runtime.versionRange));
  if (!provider) return result('RUNTIME_UNSUPPORTED');
  const missing = bundle.runtime.requiredCapabilities.filter(c => !provider.capabilities.includes(c));
  if (missing.length) return result('CAPABILITY_MISSING', { missing });
  if (!provider.modelArchitectureIds.includes(bundle.modelContract.architectureId)
    || !provider.parameterSignatureFingerprints.includes(bundle.modelContract.parameterSignatureFingerprint)) return result('MODEL_CONTRACT_MISMATCH');
  if (!provider.dataContractFingerprints.includes(bundle.dataContract.fingerprint)
    || !provider.dataContractFingerprints.includes(bundle.dataContract.preprocessingFingerprint)) return result('DATA_CONTRACT_MISMATCH');
  if (!provider.trainingContractFingerprints.includes(bundle.trainingContract.fingerprint)) return result('TRAINING_CONTRACT_MISMATCH');
  return result('COMPATIBLE');
};
