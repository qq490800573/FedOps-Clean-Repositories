// src/config/links.ts
export const DOCS_BASE = 'https://gachon-cclab.github.io/fedops-docs-1.3/';
// 사이트 기준 경로. webpack.config.ts의 BASE_PATH와 같아야 한다
export const BASE_PATH = '/fedops';
// Keep branding on this installation, including its externally mapped port.
const siteOrigin = typeof window !== 'undefined' ? window.location.origin : '';
export const HOME = `${siteOrigin}${BASE_PATH}/`;
// Pass context per link, never through shared browser storage or the referrer.
export function contentLink(path = '', search = '', hash = '') {
  const url = new URL(path, DOCS_BASE);
  url.search = search;
  if (siteOrigin) url.searchParams.set('fedops_origin', siteOrigin);
  url.hash = hash;
  return url.href;
}
export const DOCS = contentLink();
export const BLOG = contentLink('blog/');
export const NEWS = contentLink('news/');
// 우선순위: 컨테이너 런타임 설정(/runtime-config.js) → 빌드 시점 REACT_APP_* → 기본값
declare global {
  interface Window {
    __FEDOPS_CONFIG__?: { consoleUrl?: string; registryUrl?: string };
  }
}
const runtime = (typeof window !== 'undefined' && window.__FEDOPS_CONFIG__) || {};

export const CONSOLE =
  runtime.consoleUrl ||
  process.env.REACT_APP_FEDOPS_CONSOLE_URL ||
  (process.env.NODE_ENV === 'production'
    ? `${siteOrigin}${BASE_PATH}/console/task`
    : 'http://127.0.0.1:4314/fedops/task');
export const REGISTRY =
  runtime.registryUrl || process.env.REACT_APP_FEDOPS_REGISTRY_URL || `${siteOrigin}${BASE_PATH}/console/registry`;
export const GITHUB = 'https://github.com/gachon-CCLab/FedOps';
export const doc = (path = '') => contentLink(`v1.3/${path}`);
