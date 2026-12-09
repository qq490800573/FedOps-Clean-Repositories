// Backend-to-backend adapter; never forwards login cookies, JWTs or passwords.
export function createEmailVerifier(http, { baseUrl, transport = 'gateway' }) {
  const base = baseUrl.replace(/\/+$/, '');
  if (!['gateway', 'fedops-web'].includes(transport)) {
    throw new Error('Unsupported EMAIL_VERIFICATION_TRANSPORT');
  }
  const options = { timeout: 15000, maxRedirects: 0 };
  return {
    async send(email) {
      if (transport === 'fedops-web') {
        await http.post(`${base}/auth/email/send-verification`, { email }, options);
      } else {
        await http.post(`${base}/members/emails/verification-requests`, null,
          { ...options, params: { email } });
      }
    },
    async verify(email, code) {
      try {
        const response = transport === 'fedops-web'
          ? await http.post(`${base}/auth/email/verify`, { email, code }, options)
          : await http.get(`${base}/members/emails/verifications`,
            { ...options, params: { email, code } });
        return (transport === 'fedops-web'
          ? response.data?.verified : response.data?.data?.verified) === true;
      } catch (error) {
        if (error.response?.status === 400) return false;
        throw error;
      }
    },
  };
}
