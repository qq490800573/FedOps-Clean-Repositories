// Explicit deployment policy; never fall back from Standard to Trusted or vice versa.
export function standardAccountEnabled(env=process.env) {
  if(env.FEDOPS_STANDARD_ACCOUNT_FL_ENABLED !== 'true') return false;
  if(env.FEDOPS_STANDARD_ACCOUNT_FL_POLICY !== 'standard-only')
    throw Object.assign(Error('FLOWER_JOIN_STANDARD_POLICY_REQUIRED'),{status:503});
  return true;
}
