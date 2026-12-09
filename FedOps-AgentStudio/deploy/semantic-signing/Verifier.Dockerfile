ARG BASE_IMAGE
FROM ${BASE_IMAGE}
COPY runtime /runtime
COPY --chmod=0444 verifier.py /verifier.py
USER 65534:65534
