import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { createReadStream } from 'node:fs';
import { putRegistryFile, downloadRegistryFile } from '../integrations/registryApi.js';

export const ARTIFACT_NAMESPACE = 'platform-artifacts';
export const artifactSha256 = (buffer) => crypto.createHash('sha256').update(buffer).digest('hex');

export function immutableArtifactFileName(artifactSetId, file) {
  if (!/^[A-Za-z0-9_-]{1,128}$/.test(artifactSetId)) throw new Error('INVALID_ARTIFACT_SET_ID');
  if (!/^[0-9a-f]{64}$/.test(file.sha256)) throw new Error('INVALID_ARTIFACT_SHA256');
  // Hashing the full relative path also preserves uniqueness for duplicate basenames.
  const pathHash = artifactSha256(Buffer.from(file.path));
  return `${artifactSetId}-${pathHash}-${file.sha256}`;
}

export async function sha256File(filePath, maxBytes) {
  const hash = crypto.createHash('sha256');
  let size = 0;
  for await (const chunk of createReadStream(filePath)) {
    size += chunk.length;
    if (size > maxBytes) throw new Error('ARTIFACT_TOO_LARGE');
    hash.update(chunk);
  }
  return { size, sha256: hash.digest('hex') };
}

/** Upload by the existing Registry API; verify the stored bytes via a separate GET. */
export async function uploadVerifiedArtifact({ taskId, artifactSetId, file, sourcePath,
  maxBytes = 2 * 1024 * 1024 * 1024, registry = { putRegistryFile, downloadRegistryFile } }) {
  if (!Number.isSafeInteger(file.size) || file.size < 0 || file.size > maxBytes) {
    throw new Error('ARTIFACT_SIZE_INVALID');
  }
  const before = await sha256File(sourcePath, maxBytes);
  if (before.size !== file.size || before.sha256 !== file.sha256) {
    throw new Error('ARTIFACT_SOURCE_CHECKSUM_MISMATCH');
  }
  const registryFileName = immutableArtifactFileName(artifactSetId, file);
  await registry.putRegistryFile({ namespace: ARTIFACT_NAMESPACE, taskId,
    fileName: registryFileName, filePath: sourcePath,
    contentType: 'application/octet-stream', artifactSha256: file.sha256 });
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'fedops-artifact-check-'));
  const destination = path.join(directory, 'readback');
  try {
    await registry.downloadRegistryFile({ namespace: ARTIFACT_NAMESPACE, taskId,
      fileName: registryFileName, destination });
    const actual = await sha256File(destination, maxBytes);
    if (actual.size !== file.size || actual.sha256 !== file.sha256) {
      throw new Error('ARTIFACT_REGISTRY_CHECKSUM_MISMATCH');
    }
  } finally {
    fs.rmSync(directory, { recursive: true, force: true });
  }
  return { path: file.path, sha256: file.sha256, size: file.size,
    contentType: file.contentType || 'application/octet-stream', registryFileName };
}

export function artifactStateTransition(current, next) {
  const transitions = { uploading: ['verifying', 'failed'], verifying: ['ready', 'failed'],
    ready: [], failed: [] };
  if (!transitions[current]?.includes(next)) throw new Error('ARTIFACT_STATE_CONFLICT');
  return next;
}
