import crypto from 'node:crypto';
import { validatePlatformArtifactContract } from './platformArtifactContracts.js';
import { resolvePlatformArtifactCompatibility } from './platformArtifactCompatibility.js';

const error = (code) => { throw new Error(code); };
const eq = (a, b) => a != null && b != null && String(a) === String(b);
const SHA256 = /^[0-9a-f]{64}$/;
const PLATFORMS = new Set(['android', 'ios', 'linux', 'edge']);
const payloadKeys = ['schemaVersion', 'taskId', 'modelVersionId', 'artifactSetId',
  'targetPlatform', 'runtime', 'modelContract', 'dataContract', 'trainingContract',
  'files', 'sourceFingerprint', 'modelSha256'];

const canonicalJson = value => JSON.stringify(value, (_key, val) => (
  val && !Array.isArray(val) && typeof val === 'object'
    ? Object.fromEntries(Object.keys(val).sort().map(k => [k, val[k]])) : val
));
export const digestDeviceArtifactJson = value => crypto.createHash('sha256')
  .update(canonicalJson(value)).digest('hex');

export function deviceArtifactAuthorized(permissions) {
  // A site administrator without Task ownership or approved participation is NOT
  // automatically a participant authorized to download executable device artifacts.
  return Boolean(permissions?.isOwner || permissions?.isParticipant);
}

export function assertDevicePlatform(platform) {
  if (!PLATFORMS.has(platform)) error('DEVICE_PLATFORM_UNSUPPORTED');
  return platform;
}

export function resolvePublishedDeviceRef(task, release, platform, artifactSetId = null) {
  if (task?.registryStatus !== 'published' || !task.currentPublishedReleaseId ||
    release?.status !== 'published' || !eq(task._id, release.taskId) ||
    !eq(task.currentPublishedReleaseId, release.releaseId)) error('DEVICE_RELEASE_NOT_PUBLISHED');
  const binding = release.platformArtifactBinding;
  if (!binding || !Array.isArray(binding.artifactSets)) return null;
  if (!eq(binding.taskId, task._id) || !eq(binding.releaseId, release.releaseId) ||
    !eq(binding.modelVersionId, release.modelVersionId)) error('DEVICE_BINDING_IDENTITY_MISMATCH');
  const matches = binding.artifactSets.filter(ref =>
    (platform == null || ref.targetPlatform === platform) &&
    (artifactSetId == null || ref.artifactSetId === artifactSetId));
  if (matches.length > 1) error('DEVICE_BINDING_AMBIGUOUS');
  return matches[0] || null;
}

export function validatedDeviceArtifact(task, release, ref, set) {
  if (!ref || !set || set.status !== 'ready') error('DEVICE_ARTIFACT_NOT_READY');
  if (!eq(set.taskId, task._id) || !eq(set.modelVersionId, release.modelVersionId) ||
    set.artifactSetId !== ref.artifactSetId || set.targetPlatform !== ref.targetPlatform ||
    set.manifestSha256 !== ref.manifestSha256 ||
    set.manifest?.runtime?.id !== ref.runtimeProviderId) error('DEVICE_ARTIFACT_IDENTITY_MISMATCH');
  if (!SHA256.test(String(set.manifestSha256 || '')) ||
    digestDeviceArtifactJson(set.manifest) !== set.manifestSha256) error('DEVICE_MANIFEST_CHECKSUM_MISMATCH');
  if (set.manifest?.status !== 'ready' ||
    !eq(set.manifest.taskId, task._id) || !eq(set.manifest.modelVersionId, release.modelVersionId) ||
    set.manifest.artifactSetId !== ref.artifactSetId ||
    set.manifest.targetPlatform !== ref.targetPlatform) error('DEVICE_MANIFEST_IDENTITY_MISMATCH');
  if (!validatePlatformArtifactContract('artifact-set', set.manifest).valid) error('DEVICE_MANIFEST_INVALID');
  const deviceBundle = Object.fromEntries(payloadKeys.map(key => [key, structuredClone(set.manifest[key])]));
  if (!validatePlatformArtifactContract('device-bundle', deviceBundle).valid) error('DEVICE_BUNDLE_INVALID');
  if (!Array.isArray(set.files) || set.files.length !== deviceBundle.files.length) error('DEVICE_FILES_MISMATCH');
  const declared = new Map(deviceBundle.files.map(file => [file.path, file]));
  if (declared.size !== deviceBundle.files.length) error('DEVICE_FILES_MISMATCH');
  for (const file of set.files) {
    const mf = declared.get(file.path);
    const pHash = crypto.createHash('sha256').update(Buffer.from(file.path)).digest('hex');
    const expectedName = `${ref.artifactSetId}-${pHash}-${file.sha256}`;
    if (!mf || file.sha256 !== mf.sha256 || file.size !== mf.size ||
      (file.contentType || 'application/octet-stream') !== (mf.contentType || 'application/octet-stream') ||
      file.registryFileName !== expectedName) error('DEVICE_FILES_MISMATCH');
  }
  return deviceBundle;
}

export function makeDeviceArtifactResponse({ task, release, ref, set, bundle, capability = null }) {
  const taskId = String(task._id);
  const prefix = `/fedops/api/task-releases/tasks/${encodeURIComponent(taskId)}`;
  const downloads = bundle.files.map(file => ({
    fileId: Buffer.from(file.path).toString('base64url'),
    path: file.path, role: file.role, size: file.size, sha256: file.sha256,
    contentType: file.contentType || 'application/octet-stream',
    url: `${prefix}/device-artifacts/${encodeURIComponent(ref.artifactSetId)}/files/${Buffer.from(file.path).toString('base64url')}`,
  }));
  const compatibility = capability == null
    ? { compatible: null, reasonCode: 'NOT_EVALUATED' }
    : resolvePlatformArtifactCompatibility(bundle, capability);
  return {
    available: true, releaseId: release.releaseId, revision: release.revision,
    artifactSetId: ref.artifactSetId, modelVersionId: String(release.modelVersionId),
    targetPlatform: ref.targetPlatform, runtimeProviderId: ref.runtimeProviderId,
    artifactSetManifestSha256: ref.manifestSha256,
    deviceBundleSha256: digestDeviceArtifactJson(bundle),
    deviceBundle: bundle, downloads, compatibility,
  };
}

export function declaredDeviceFile(set, fileId) {
  // Compare *canonical* opaque IDs generated from verified file paths, not a
  // decoded request path or user-supplied registry object name.
  if (typeof fileId !== 'string' || fileId.length > 1500 || !/^[A-Za-z0-9_-]+$/.test(fileId)) return null;
  return set.files.find(file => Buffer.from(file.path).toString('base64url') === fileId) || null;
}

export function makeDeviceDeliveryManifest(chosen) {
  const { set, task, release, bundle } = chosen;
  const provenance = set.manifest.provenance;
  if (set.manifest.schemaVersion !== '1.1.0' || provenance?.identityKind !== 'snapshot-v2')
    error('DEVICE_SNAPSHOT_V2_REQUIRED');
  const runtimeVersion = bundle.runtime.versionRange;
  if (!/^=(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(-[0-9A-Za-z.-]+)?(\+[0-9A-Za-z.-]+)?$/.test(runtimeVersion))
    error('DEVICE_EXACT_RUNTIME_REQUIRED');
  const response = makeDeviceArtifactResponse(chosen);
  return {
    schemaVersion: '1.0.0', taskId: String(task._id), releaseId: release.releaseId,
    revision: release.revision, modelVersionId: String(release.modelVersionId),
    artifactSetId: response.artifactSetId, artifactKind: provenance.artifactKind,
    targetPlatform: response.targetPlatform,
    runtimeTarget: { id: bundle.runtime.id, exactVersion: runtimeVersion.slice(1) },
    requiredCapabilities: structuredClone(bundle.runtime.requiredCapabilities),
    parameterContract: structuredClone(bundle.modelContract),
    dataContract: structuredClone(bundle.dataContract), files: response.downloads,
    artifactSetManifestSha256: response.artifactSetManifestSha256,
    provenance: structuredClone(provenance),
    androidDeviceVerification: {
      inferenceVerified: provenance.deviceInferenceVerified === true,
      trainingVerified: provenance.deviceTrainingVerified === true,
    },
  };
}
