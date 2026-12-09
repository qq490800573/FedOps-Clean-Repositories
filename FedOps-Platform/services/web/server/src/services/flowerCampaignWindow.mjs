import {closeSync, constants, fstatSync, openSync, readFileSync} from 'node:fs';
import {isAbsolute} from 'node:path';

function disabled() {
  return Object.assign(new Error('FLOWER_JOIN_DISABLED'), {status:503});
}

// The operator publishes a bounded window atomically after verifying the live route.
// Reading it on each decision lets closing a Campaign take effect without a restart.
export function inspectFlowerCampaignWindow(path, scope, now = Date.now()) {
  if (!isAbsolute(path)) throw disabled();
  let fd;
  try {
    fd = openSync(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
    const stat = fstatSync(fd);
    if (!stat.isFile() || stat.uid !== process.getuid() || (stat.mode & 0o077) || stat.size > 4096)
      throw disabled();
    const window = JSON.parse(readFileSync(fd, 'utf8'));
    const lifecycle = window.schemaVersion === 2 && typeof window.taskId === 'string' &&
        /^[a-f0-9]{24}$/i.test(window.taskId) && !Object.hasOwn(window,'expiresAt') &&
        (!scope || scope.taskId === window.taskId);
    if (!lifecycle && (window.schemaVersion !== 1 || !Number.isSafeInteger(window.openedAt) ||
        !Number.isSafeInteger(window.expiresAt) || now < window.openedAt || now >= window.expiresAt ||
        window.expiresAt - window.openedAt > 12 * 60_000)) throw disabled();
    for (const key of ['runtimeKey','releaseId','campaignRunId','routeRevision']) {
      if (typeof window[key] !== 'string' || !window[key] || (scope && scope[key] !== window[key]))
        throw disabled();
    }
    return window;
  } catch {
    throw disabled();
  } finally {
    if (fd !== undefined) closeSync(fd);
  }
}

export function readFlowerCampaignWindow(path, scope, now) {
  return inspectFlowerCampaignWindow(path,scope,now).expiresAt;
}

// Observation only. A missing route still fails the independent endpoint check.
export function campaignPublicationLimit(path, {taskId, runtimeKey, releaseId, campaignRunId}, now = Date.now()) {
  if (!path || !isAbsolute(path)) return undefined;
  let fd;
  try {
    fd = openSync(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
    const stat = fstatSync(fd);
    if (!stat.isFile() || stat.uid !== process.getuid() || (stat.mode & 0o077) || stat.size > 65536) return undefined;
    const p = JSON.parse(readFileSync(fd, 'utf8'));
    if (p.mode === 'campaign-lifecycle') return undefined;
    if (p.taskId !== taskId || p.runtimeKey !== runtimeKey || p.releaseId !== releaseId ||
        !Array.isArray(p.issuedRuns) || !Number.isSafeInteger(p.maxRuns) || !Number.isSafeInteger(p.expiresAt)) return undefined;
    if (p.expiresAt <= now) return 'FLOWER_ROUTE_ENROLLMENT_EXPIRED';
    if (!p.issuedRuns.includes(campaignRunId) && p.issuedRuns.length >= p.maxRuns) return 'FLOWER_ROUTE_BUDGET_EXHAUSTED';
  } catch {
    return undefined;
  } finally {
    if (fd !== undefined) closeSync(fd);
  }
}
