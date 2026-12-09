import { androidFlAdmission } from '../../services/androidFlAdmission.js';
const names = new Set(['deviceId','requestId','releaseId','artifactSetId','manifestSha256']);
export async function readAndroidFlAdmission(ctx) {
  ctx.set('Cache-Control','private, no-store');
  ctx.set('X-Content-Type-Options','nosniff');
  try {
    const q = ctx.query;
    if (Object.keys(q).length !== names.size || Object.keys(q).some(k => !names.has(k)) ||
        q.deviceId !== ctx.get('X-FedOps-Device-ID')) {
      ctx.status = 400; ctx.body = {code:'ANDROID_ADMISSION_INPUT_INVALID'}; return;
    }
    ctx.body = await androidFlAdmission({taskId:ctx.params.taskId,user:ctx.state.user,...q});
  } catch (e) {
    ctx.status = Number.isInteger(e.status) && e.status >= 400 && e.status < 500 ? e.status : 503;
    ctx.body = {code:/^(ANDROID_ADMISSION|DOWNLOAD_|DELIVERY_)/.test(e.message) &&
      /^[A-Z][A-Z0-9_]*$/.test(e.message) ? e.message : 'ANDROID_ADMISSION_UNAVAILABLE'};
  }
}
