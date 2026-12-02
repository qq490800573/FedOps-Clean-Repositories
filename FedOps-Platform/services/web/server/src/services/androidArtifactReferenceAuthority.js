import { constants } from 'node:fs';
import { open } from 'node:fs/promises';
import { isAbsolute } from 'node:path';

const fields = ['taskId', 'releaseId', 'revision', 'modelVersionId', 'artifactSetId', 'manifestSha256'];
const scopeKey = row => JSON.stringify(fields.slice(0, 4).map(key => row[key]));
const deny = () => Object.assign(new Error('DOWNLOAD_ARTIFACT_REFERENCE_UNAVAILABLE'), { status: 503 });

export function artifactReferenceAuthority(path) {
  if (!path) return async () => null;
  return async scope => {
    try {
      if (!isAbsolute(path)) throw deny();
      const fd = await open(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
      let record;
      try {
        const stat = await fd.stat();
        if (!stat.isFile() || stat.uid !== process.getuid() || (stat.mode & 0o077) || stat.size > 262144) throw deny();
        const buffer = Buffer.alloc(262145);
        const {bytesRead} = await fd.read(buffer, 0, buffer.length, 0);
        if (bytesRead !== stat.size) throw deny();
        record = JSON.parse(buffer.subarray(0, bytesRead).toString('utf8'));
      } finally {
        await fd.close();
      }
      if (record.schemaVersion !== '1.0.0' || !Array.isArray(record.references)) throw deny();
      const index = new Map();
      for (const row of record.references) {
        if (!row || Object.keys(row).length !== fields.length || !fields.every(k => Object.hasOwn(row, k)) ||
            !/^[a-f0-9]{24}$/.test(row.taskId) || !/^[a-f0-9]{24}$/.test(row.modelVersionId) ||
            !/^[A-Za-z0-9_-]{1,128}$/.test(row.releaseId) || !Number.isSafeInteger(row.revision) || row.revision < 1 ||
            !/^source-[a-f0-9]{64}$/.test(row.artifactSetId) || !/^[a-f0-9]{64}$/.test(row.manifestSha256)) throw deny();
        const key = scopeKey(row);
        if (index.has(key)) throw deny();
        index.set(key, row);
      }
      return index.get(scopeKey(scope)) ?? null;
    } catch {
      throw deny();
    }
  };
}
