import axios from 'axios';
import { serverManagerUrl } from '../config/serverManager.js';

export const managerHttp = axios.create({ maxRedirects: 0 });
managerHttp.interceptors.request.use((config) => {
  const base = String(serverManagerUrl).replace(/\/$/, '');
  if (!String(config.url).startsWith(`${base}/`)) throw new Error('MANAGER_CONTROL_TARGET_REJECTED');
  config.headers['X-FedOps-Control'] = process.env.FEDOPS_CONTROL_SECRET || process.env.JWT_SECRET || '';
  return config;
});
