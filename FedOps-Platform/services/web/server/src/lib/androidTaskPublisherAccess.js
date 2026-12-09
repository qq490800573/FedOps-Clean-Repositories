// P2-A9: Android-only Task publisher authorization.
// Reference policy preserved; Main taskAccess remains unchanged.
import { isTaskOwner } from './taskAccess.js';
import TaskParticipant from '../models/task_participant.js';

export const canDevelopTask = async (user, task) => Boolean(user?._id && task?._id) && (
  isTaskOwner(user, task) || Boolean(await TaskParticipant.exists({taskId: task._id,userId: user._id,status: 'approved',reviewedBy: {$type: 'objectId'},reviewedAt: {$type: 'date'},...(task.participationPolicy==='open'?{approvalOrigin:'owner-review-v1'}:{})}))
);
export const requireTaskPublisher = async (user, taskId) => {
  const {default: Task} = await import('../models/task.js');
  const task = await Task.findById(taskId);
  if (!task || !await canDevelopTask(user, task)) {
    throw Object.assign(new Error('TASK_DEVELOPER_REQUIRED'), {status: user?._id ? 403 : 401, statusCode: user?._id ? 403 : 401});
  }
  return task;
};
