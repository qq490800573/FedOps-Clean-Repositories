/** Legacy Main user sessions remain valid; scoped service capabilities are not user sessions. */
export const validUserSessionClaims = decoded => Boolean(decoded && typeof decoded === 'object'
  && /^[a-f0-9]{24}$/i.test(String(decoded._id || '')) && Number.isFinite(decoded.exp)
  && (!decoded.purpose || decoded.purpose === 'fedops-user-session'));
