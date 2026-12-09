import {lstatSync, readFileSync, writeFileSync, renameSync, rmSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import {fixedGatewayPolicy} from './standardRouteVerification.mjs';

const lifetimeMs = 5 * 60_000;
const refreshWindowMs = 2 * 60_000;
const pollMs = 30_000;

function readPin(path) {
  const stat = lstatSync(path);
  if (!stat.isFile() || stat.uid !== process.getuid() || (stat.mode & 0o077) || stat.size > 8192)
    throw Error('FIXED_PIN_FILE_UNSAFE');
  return readFileSync(path, 'utf8');
}

/** The existing operator pin is the trust anchor. A different route needs a new one. */
export async function refreshFixedFlowerPin(path, {observeCurrentRoute, readProof, clock = Date.now}) {
  const old = readPin(path);
  const pin = JSON.parse(old);
  if (!Number.isSafeInteger(pin.expiresAt)) throw Error('FIXED_PIN_EXPIRY_INVALID');
  const initial = clock();
  if (pin.expiresAt > initial + 10 * 60_000) throw Error('FIXED_PIN_EXPIRY_INVALID');
  if (pin.expiresAt > initial + refreshWindowMs) return false;

  const observation = await observeCurrentRoute(pin);
  const verificationTime = clock();
  if (observation.observedAtMs > verificationTime + 2000 ||
      observation.observedAtMs < verificationTime - 15000 ||
      !Number.isSafeInteger(observation.observedAtMs)) throw Error('FIXED_PIN_AUTHORITY_STALE');
  const candidate = {...pin, expiresAt: verificationTime + lifetimeMs};
  const policy = fixedGatewayPolicy(candidate, {readProof, clock});
  await policy.verifyGateway({host: pin.host, runtime: observation.runtime});
  if (clock() - observation.observedAtMs > 15000) throw Error('FIXED_PIN_AUTHORITY_STALE');

  const temporary = path + '.' + randomUUID();
  try {
    writeFileSync(temporary, JSON.stringify(candidate) + '\n', {flag:'wx', mode:0o600});
    if (readPin(path) !== old) return false;
    renameSync(temporary, path);
    return true;
  } finally {
    rmSync(temporary, {force:true});
  }
}

export function startFixedFlowerPinLifecycle(path, observeCurrentRoute) {
  let refreshing = false;
  async function refresh() {
    if (refreshing) return;
    refreshing = true;
    try {
      if (await refreshFixedFlowerPin(path, {observeCurrentRoute}))
        console.info('FIXED_FLOWER_PIN_REFRESHED');
    } catch {
      // Keep the original expiry, including when the backend cold-starts
      // before the database or Manager is ready.
      console.warn('FIXED_FLOWER_PIN_REFRESH_REJECTED');
    } finally {
      refreshing = false;
    }
  }

  void refresh();
  setInterval(refresh, pollMs).unref();
}
