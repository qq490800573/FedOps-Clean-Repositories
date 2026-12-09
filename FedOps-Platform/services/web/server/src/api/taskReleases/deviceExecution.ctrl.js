import {deviceExecution} from '../../services/deviceExecution.js';
export function makeDeviceExecutionController(service = deviceExecution) {
  const wrap = action => async ctx => {
    ctx.set('Cache-Control', 'private, no-store');
    try {ctx.body = await action(ctx);}
    catch (error) {ctx.status = error.status || 409; ctx.body = {code: /^EXECUTION_[A-Z_]+$/.test(error.message)
      ? error.message : /^(DELIVERY|DOWNLOAD)_[A-Z_]+$/.test(error.message) ? 'EXECUTION_'+error.message : 'EXECUTION_REQUEST_REJECTED'};}
  };
  const args = c => [c.params.taskId, c.state.user, c.params.executionId, c.request.body];
  return {list: wrap(c => service.list(c.params.taskId, c.state.user)),
    report: wrap(c => service.report(c.params.taskId, c.state.user, c.request.body)),
    certify: wrap(c => service.certify(...args(c))), authorize: wrap(c => service.authorize(...args(c))),
    revoke: wrap(c => service.revoke(...args(c))), check: wrap(c => service.check(...args(c)))};
}
export const deviceExecutionController = makeDeviceExecutionController();
