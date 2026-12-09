// Independent data evidence. No native execution or training authority.
import { constants } from 'node:fs';
import { open, readdir } from 'node:fs/promises';
import { isAbsolute, join } from 'node:path';
import { createHash, verify } from 'node:crypto';
import { canonicalJson } from './platformArtifactSets.js';

const hex = value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value);
const digest = value => createHash('sha256').update(canonicalJson(value)).digest('hex');
const scope = 'device-snapshot-numerical-parity';
const code = status => ({status});

async function read(path) {
  const fd = await open(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const meta = await fd.stat();
    if (!meta.isFile() || (meta.mode & 0o022) || meta.uid !== process.getuid() || meta.size > 262144)
      throw Error('UNTRUSTED_EVIDENCE_FILE');
    const bytes = Buffer.alloc(262145);
    const {bytesRead} = await fd.read(bytes,0,bytes.length,0);
    if (bytesRead !== meta.size) throw Error('EVIDENCE_FILE_CHANGED');
    return bytes.subarray(0,bytesRead).toString('utf8');
  } finally { await fd.close(); }
}

export async function readDeviceSnapshotEvidence({store, expected, datasetId, now = Date.now()}) {
  if (!hex(expected.snapshotSha256) || !hex(expected.installationManifestSha256) ||
      typeof datasetId !== 'string' || !datasetId || datasetId.length > 160) return code('INVALID_SCOPE');
  if (!store || !isAbsolute(store)) return code('UNAVAILABLE');
  try {
    const [policy, revocations, publicKey] = await Promise.all(['policy.json','revocations.json','authority.pub']
      .map(async name => name.endsWith('.pub') ? await read(join(store,name)) : JSON.parse(await read(join(store,name)))));
    if (policy.schemaVersion !== '1.0.0' || policy.keyDigest !== digest(publicKey) ||
        revocations.schemaVersion !== '1.0.0' || !Array.isArray(revocations.revoked) ||
        !revocations.revoked.every(hex) || !(Date.parse(revocations.validUntil) > now)) return code('UNAVAILABLE');
    const directory = join(store,'certificates');
    const names = (await readdir(directory)).filter(name => /^[a-f0-9]{64}\.json$/.test(name));
    if (names.length > 256) return code('UNAVAILABLE');
    for (const name of names) {
      const {certificate,signature} = JSON.parse(await read(join(directory,name)));
      if (certificate?.scope !== scope || certificate?.dataset?.id !== datasetId ||
          canonicalJson(certificate.scopeBinding) !== canonicalJson(expected)) continue;
      const {evidenceId,...statement} = certificate;
      const verifier = policy.verifiers?.[certificate.verifier?.id];
      const issued = Date.parse(certificate.issuedAt), expires = Date.parse(certificate.expiresAt);
      if (certificate.schemaVersion !== '1.0.0' || certificate.purpose !== 'fedops.data-evidence.v1' ||
          certificate.result !== 'PASS' || !hex(certificate.dataset.sha256) || !hex(certificate.evidenceDigest) ||
          !hex(certificate.semanticDataContractDigest) || !hex(certificate.verifier?.codeDigest) ||
          !Number.isSafeInteger(verifier?.maxAgeSeconds) || verifier.maxAgeSeconds <= 0 ||
          certificate.verifier?.version !== verifier?.version || certificate.verifier?.codeDigest !== verifier?.codeDigest ||
          !verifier?.scopes?.includes(scope) || evidenceId !== name.slice(0,-5) || evidenceId !== digest(statement) ||
          typeof signature !== 'string' || !/^[a-f0-9]{128}$/.test(signature) ||
          !verify(null,Buffer.from(canonicalJson(certificate)),publicKey,Buffer.from(signature,'hex'))) continue;
      if (revocations.revoked.includes(evidenceId)) return code('REVOKED');
      if (!(issued <= now && now < expires && expires-issued <= verifier.maxAgeSeconds*1000)) return code('EXPIRED');
      return {status:'VERIFIED',evidenceId,expiresAt:certificate.expiresAt,scope};
    }
    return code('NOT_CERTIFIED');
  } catch {
    return code('UNAVAILABLE');
  }
}
