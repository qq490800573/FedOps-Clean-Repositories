import {createHash, createPrivateKey, randomUUID, sign} from 'node:crypto';
import {open, constants} from 'node:fs/promises';
import {isAbsolute} from 'node:path';
import {digestDeviceArtifactJson as digest} from './deviceArtifactDelivery.js';

const SHA = /^[a-f0-9]{64}$/;
const allowed = (condition) => {
  if (!condition) throw Object.assign(new Error('SOURCE_ASSERTION_SCOPE_MISMATCH'), {status: 409});
};

export function assertionClaims({owner, currentReleaseId, release, files, model, request, now}) {
  const {candidate, source, converterDigest, confirmation} = request;
  allowed(typeof candidate === 'string' && Buffer.byteLength(candidate) <= 65536);
  const statement = JSON.parse(candidate);
  const {verifiedAt, releaseStatusAtVerification, sourceIdentityDigest, ...identity} = source;
  const checksum = digest(identity);
  allowed(owner && statement.reviewer === owner && confirmation === true);
  allowed(currentReleaseId === source.releaseId && release.status === 'published'
    && source.revision === release.revision && source.releaseId === release.releaseId
    && source.taskId === String(release.taskId) && source.modelVersionId === String(release.modelVersionId)
    && source.sourceReleaseBundleSha256 === release.bundleSha256
    && source.sourceReleaseManifestSha256 === release.manifestSha256 && sourceIdentityDigest === checksum
    && model && source.checkpointSha256 === model.checksum
    && source.parameterSignatureFingerprint === model.parameterSignatureFingerprint);
  allowed(Object.keys(statement.identity).length === 4
    && ['taskId','releaseId','modelVersionId','sourceIdentityDigest'].every(k => statement.identity[k] === source[k]));
  const inventory = new Map(files.map(file => [file.path, file.sha256]));
  const frozen = files.filter(({path}) => path.startsWith('federated_task/')
    || ['model_release/manifest.json','pyproject.toml','requirements.txt','uv.lock'].includes(path))
    .map(({path,size,sha256}) => ({path,size,sha256})).sort((a,b) => a.path < b.path ? -1 : a.path > b.path ? 1 : 0);
  allowed(source.sourceInventoryDigest === digest(frozen));
  allowed(Object.keys(statement.sourceFiles).length > 0
    && Object.entries(statement.sourceFiles).every(([path, sha]) => SHA.test(sha) && inventory.get(path) === sha));
  allowed(SHA.test(converterDigest) && converterDigest === source.configurationDigest
    && SHA.test(statement.evidenceDigest) && SHA.test(statement.declarationDigest));
  return {issuer:'fedops-platform', audience:'fedops-isolated-source-signer',
    purpose:'register-source-declaration-v1', owner, accountKey:source.accountKey,
    taskId:source.taskId, releaseId:source.releaseId, modelVersionId:source.modelVersionId,
    sourceIdentityDigest, candidateDigest:createHash('sha256').update(candidate).digest('hex'), evidenceDigest:statement.evidenceDigest,
    converterDigest, ownerConfirmation:true, issuedAt:now, expiresAt:now+45, assertionId:randomUUID()};
}

export async function issueSourceAssertion(input, keyPath) {
  if (!keyPath || !isAbsolute(keyPath)) {
    throw Object.assign(new Error('SOURCE_ASSERTION_UNAVAILABLE'), {status:503});
  }
  const claims = assertionClaims({...input, now:Math.floor(Date.now()/1000)});
  const fd = await open(keyPath, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    const stat = await fd.stat();
    if (!stat.isFile() || stat.uid !== process.getuid() || (stat.mode & 0o077) || stat.size > 4096) {
      throw Object.assign(new Error('SOURCE_ASSERTION_UNAVAILABLE'), {status:503});
    }
    const key = createPrivateKey(await fd.readFile());
    if (key.asymmetricKeyType !== 'ed25519') throw new Error('SOURCE_ASSERTION_UNAVAILABLE');
    const body = Buffer.from(JSON.stringify(claims));
    return {body:body.toString('base64'), signature:sign(null, body, key).toString('hex')};
  } finally {
    await fd.close();
  }
}
