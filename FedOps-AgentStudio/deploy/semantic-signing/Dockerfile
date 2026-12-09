ARG SIGNER_BASE
FROM ${SIGNER_BASE}
# The caller supplies the digest-checked package payload. Install it without setuid.
COPY --chmod=0755 bwrap /usr/bin/bwrap
RUN ["/usr/bin/bwrap", "--version"]
