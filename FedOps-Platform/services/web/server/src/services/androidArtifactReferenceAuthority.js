import { constants } from 'node:fs';
import { open, mkdtemp, rename, rm } from 'node:fs/promises';
import { dirname, isAbsolute, join } from 'node:path';

const fields = ['taskId', 'releaseId', 'revision', 'modelVersionId', 'artifactSetId', 'manifestSha256'];
const scopeKey = row => JSON.stringify(fields.slice(0, 4).map(key => row[key]));
const deny = () => Object.assign(new Error('DOWNLOAD_ARTIFACT_REFERENCE_UNAVAILABLE'), { status: 503 });

async function readIndex(path) {
  if (!isAbsolute(path)) throw deny();
  const fd = await open(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  const record = await (async () => {
    try {
      const stat = await fd.stat();
      if (!stat.isFile() || stat.uid !== process.getuid() || (stat.mode & 0o077) || stat.size > 262144) throw deny();
      const buffer = Buffer.alloc(262145);
      const {bytesRead} = await fd.read(buffer, 0, buffer.length, 0);
      if (bytesRead !== stat.size) throw deny();
      return JSON.parse(buffer.subarray(0, bytesRead).toString('utf8'));
    } finally {
      await fd.close();
    }
  })();
  if (record.schemaVersion !== '1.0.0' || !Array.isArray(record.references)) throw deny();
  const index = new Map();
  for (const row of record.references) addReference(index, row);
  return index;
}

function addReference(index, row) {
  if (!row || Object.keys(row).length !== fields.length || !fields.every(key => Object.hasOwn(row, key)) ||
      !/^[a-f0-9]{24}$/.test(row.taskId) || !/^[a-f0-9]{24}$/.test(row.modelVersionId) ||
      !/^[A-Za-z0-9_-]{1,128}$/.test(row.releaseId) || !Number.isSafeInteger(row.revision) || row.revision < 1 ||
      !/^source-[a-f0-9]{64}$/.test(row.artifactSetId) || !/^[a-f0-9]{64}$/.test(row.manifestSha256)) throw deny();
  const key = scopeKey(row);
  if (index.has(key)) throw deny();
  index.set(key, row);
}

export function artifactReferenceAuthority(path) {
  return async scope => {
    if (!path) return null;
    try {
      return (await readIndex(path)).get(scopeKey(scope)) ?? null;
    } catch {
      throw deny();
    }
  };
}

// The deployed Platform has one publication writer. Serialize writes across
// all scopes because each update replaces the whole authority document.
let publicationQueue = Promise.resolve();
export function publishWithArtifactReference(path, publish, decide) {
  if (!path) return publish();
  const operation = publicationQueue.then(async () => {
    const index = await readIndex(path);
    const result = await publish();
    const row = await decide(result);
    if (!row) return result;
    const key = scopeKey(row);
    index.delete(key);
    addReference(index, row);
    const body = JSON.stringify({schemaVersion:'1.0.0', references:[...index.values()]}) + '\n';
    if (Buffer.byteLength(body) > 262144) throw deny();
    const parent = dirname(path);
    const work = await mkdtemp(join(parent, '.artifact-reference-'));
    try {
      const temporary = join(work, 'index.json');
      const fd = await open(temporary, 'wx', 0o600);
      try {
        await fd.writeFile(body);
        await fd.sync();
      } finally {
        await fd.close();
      }
      await rename(temporary, path);
      const directory = await open(parent, constants.O_RDONLY | constants.O_DIRECTORY);
      try { await directory.sync(); } finally { await directory.close(); }
    } finally {
      await rm(work, {recursive:true,force:true});
    }
    return result;
  });
  publicationQueue = operation.catch(() => {});
  return operation;
}
