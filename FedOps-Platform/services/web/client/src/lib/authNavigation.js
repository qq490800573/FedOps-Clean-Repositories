const FEDOPS_ROOT = '/fedops/console';
const LOGIN_PATH = '/fedops/console/login';
const LEGACY_ROOT = '/fedops';

// Console이 /fedops 에서 /fedops/console 로 옮겨지기 전의 주소(예: 옛 링크의 ?next=/fedops/task)
const fromLegacyPath = (pathname) => (
  pathname === LEGACY_ROOT
  || (pathname.startsWith(`${LEGACY_ROOT}/`) && !pathname.startsWith(`${FEDOPS_ROOT}/`) && pathname !== FEDOPS_ROOT)
    ? pathname.replace(LEGACY_ROOT, FEDOPS_ROOT)
    : pathname
);

export const safeFedOpsReturnPath = (value) => {
  if (typeof value !== 'string' || !value) return FEDOPS_ROOT;
  if (value.startsWith('//')) return FEDOPS_ROOT;

  try {
    const parsed = new URL(value, 'https://fedops.local');
    parsed.pathname = fromLegacyPath(parsed.pathname);
    const isInternal = parsed.origin === 'https://fedops.local'
      && (
        parsed.pathname === FEDOPS_ROOT
        || parsed.pathname.startsWith(`${FEDOPS_ROOT}/`)
      );
    if (!isInternal || parsed.pathname === LOGIN_PATH) return FEDOPS_ROOT;
    return `${parsed.pathname}${parsed.search}${parsed.hash}`;
  } catch (error) {
    return FEDOPS_ROOT;
  }
};

export const loginPathFor = (value) => {
  const returnPath = safeFedOpsReturnPath(value);
  return returnPath === FEDOPS_ROOT
    ? LOGIN_PATH
    : `${LOGIN_PATH}?next=${encodeURIComponent(returnPath)}`;
};

export const returnPathFromSearch = (search) => {
  const next = new URLSearchParams(search || '').get('next');
  return safeFedOpsReturnPath(next);
};
