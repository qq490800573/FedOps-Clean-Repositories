import Task from '../models/task.js';
import CampaignRun from '../models/campaign_run.js';
import DeviceRegistration from '../models/device_registration.js';
import DeviceExecution from '../models/device_execution.js';
import {taskPermissions} from '../lib/taskAccess.js';
import {sourceDeviceDelivery} from './sourceDeviceDelivery.js';
import {makeDeviceExecution as core} from './deviceExecutionCore.js';
export const makeDeviceExecution = (dependencies = {}) => core({tasks: Task, campaigns: CampaignRun, devices: DeviceRegistration,
  executions: DeviceExecution, permissions: taskPermissions, delivery: sourceDeviceDelivery, ...dependencies});
export const deviceExecution = makeDeviceExecution();
