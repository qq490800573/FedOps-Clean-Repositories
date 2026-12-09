import Task from '../models/task.js';
import DeviceRegistration from '../models/device_registration.js';
import {taskPermissions} from '../lib/taskAccess.js';
import {makeDevicePresence} from './devicePresenceCore.js';
export {makeDevicePresence};
import {sourceDeviceDelivery} from './sourceDeviceDelivery.js';
export const devicePresence=makeDevicePresence({tasks:Task,devices:DeviceRegistration,permissions:taskPermissions,delivery:sourceDeviceDelivery});
