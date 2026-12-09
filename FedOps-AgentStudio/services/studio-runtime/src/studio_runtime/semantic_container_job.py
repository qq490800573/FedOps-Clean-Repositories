"""Operator-side Docker execution and signer-side verification of protected results."""
import argparse
from datetime import UTC, datetime
import hashlib
import json
import os
from pathlib import Path
import selectors
import stat
import subprocess
import tempfile
import time
import uuid

from .android_source import atomic_json, digest
from .semantic_signing_role import protected_job_input
from .source_declaration_signing import _secure_file
from .trusted_data_evidence import SEMANTIC_SCOPE, sha256, utc


def load_job(jobs, job_id):
    meta = jobs.lstat()
    if (not jobs.is_absolute() or jobs.resolve() != jobs or not stat.S_ISDIR(meta.st_mode)
            or meta.st_uid != os.getuid() or meta.st_mode & 0o077 or not sha256(job_id)):
        raise ValueError('SEMANTIC_JOB_DIRECTORY_UNTRUSTED')
    job = json.loads(protected_job_input(jobs / (job_id + '.json')))
    payload = protected_job_input(jobs / (job_id + '.input'))
    if (job.get('schemaVersion') not in ('1.0.0', '2.0.0') or digest(job) != job_id
            or job['expected'].get('scope') != SEMANTIC_SCOPE
            or utc(job['expiresAt']) <= datetime.now(UTC)
            or hashlib.sha256(payload).hexdigest() != job['inputSha256']):
        raise ValueError('SEMANTIC_JOB_UNAUTHORIZED')
    return job, payload


def validate_image(image):
    if not image.startswith('sha256:') or not sha256(image[7:]):
        raise ValueError('SEMANTIC_CONTAINER_IMAGE_UNPINNED')


def select_approved_verifier(job, payload, policy, deployments):
    """Resolve an exact job against operator-owned deployment and public policy."""
    identifier = job['verifierId']
    configured = deployments.get(identifier)
    approved = policy['verifiers'].get(identifier)
    if (not configured or not approved
            or job.get('schemaVersion') == '1.0.0' and len(deployments) != 1):
        raise ValueError('SEMANTIC_CONTAINER_VERIFIER_UNAPPROVED')
    image = configured['image']
    code = configured['codeDigest']
    validate_image(image)
    from .source_semantic_binding import formal_job_fields
    formal_job_fields(job, image, code)
    expected = job['expected']
    dependencies = expected['frozenDependencies']
    if (expected.get('scope') != SEMANTIC_SCOPE
            or SEMANTIC_SCOPE not in approved['scopes']
            or code != approved['codeDigest']
            or configured.get('version') != approved.get('version')
            or dependencies not in approved['dependencyProfiles']
            or payload.get('frozenDependencies') != dependencies):
        raise ValueError('SEMANTIC_CONTAINER_VERIFIER_UNAPPROVED')
    return image, code


def binding(job_id, job, image, verifier_code):
    return dict(schemaVersion='1.0.0', jobId=job_id, inputSha256=job['inputSha256'],
                registryBinding=job['registryBinding'], imageId=image,
                verifierId=job['verifierId'], verifierCodeSha256=verifier_code)


def read_result(jobs, job_id, job, image, program, now=None, *, approved_code=None):
    validate_image(image)
    result = json.loads(protected_job_input(jobs / (job_id + '.result')))
    verifier_code = (hashlib.sha256(program.read_bytes()).hexdigest()
                     if approved_code is None else approved_code)
    from .source_semantic_binding import formal_job_fields
    formal_job_fields(job, image, verifier_code)
    expected = binding(job_id, job, image, verifier_code)
    completed = utc(result['completedAt'])
    now = now or datetime.now(UTC)
    if (set(result) != set(expected) | {'completedAt', 'verification'}
            or any(result[key] != value for key, value in expected.items())
            or result['verification'] != {**job['expected'], 'result': 'PASS'}):
        raise ValueError('SEMANTIC_CONTAINER_RESULT_UNTRUSTED')
    if not 0 <= (now - completed).total_seconds() < 900 or now >= utc(job['expiresAt']):
        raise ValueError('SEMANTIC_CONTAINER_RESULT_EXPIRED')
    return result['verification'], completed


def run_bounded(command, payload, timeout, *, limit=65536):
    deadline = time.monotonic() + timeout
    with tempfile.TemporaryFile() as input_stream:
        input_stream.write(payload)
        input_stream.seek(0)
        with subprocess.Popen(command, stdin=input_stream, stdout=subprocess.PIPE,
                              stderr=subprocess.DEVNULL, env={'PATH': '/usr/bin:/bin'}) as process:
            try:
                output = bytearray()
                with selectors.DefaultSelector() as ready:
                    ready.register(process.stdout, selectors.EVENT_READ)
                    while ready.select(max(0, deadline - time.monotonic())):
                        chunk = os.read(process.stdout.fileno(), limit + 1 - len(output))
                        if not chunk:
                            break
                        output.extend(chunk)
                        if len(output) > limit:
                            raise ValueError('SEMANTIC_CONTAINER_OUTPUT_TOO_LARGE')
                    else:
                        raise TimeoutError('SEMANTIC_CONTAINER_DEADLINE')
                if process.wait(timeout=max(0, deadline - time.monotonic())):
                    raise ValueError('SEMANTIC_CONTAINER_EXECUTION_FAILED')
                return bytes(output)
            except BaseException:
                if process.poll() is None:
                    process.kill()
                raise


def execute(jobs, job_id, image, verifier_code, policy_file, *, deployments=None):
    job, payload = load_job(jobs, job_id)
    policy = json.loads(_secure_file(policy_file, private=False))
    legacy_version = policy['verifiers'].get(job['verifierId'], {}).get('version')
    image, verifier_code = select_approved_verifier(
        job, json.loads(payload), policy,
        deployments if deployments is not None else
        {job['verifierId']: {'image': image, 'codeDigest': verifier_code, 'version': legacy_version}},
    )
    name = 'fedops-semantic-' + uuid.uuid4().hex
    command = ['/usr/bin/docker', 'run', '--rm', '-i', '--pull=never', '--name', name,
               '--network=none', '--read-only', '--cap-drop=ALL', '--security-opt=no-new-privileges:true',
               '--user=65534:65534', '--no-healthcheck', '--ipc=none', '--pids-limit=128', '--memory=2g', '--cpus=2', '--log-driver=none',
               '--tmpfs=/tmp:rw,noexec,nosuid,nodev,mode=1777,size=256m', '--entrypoint=/bin/sh',
               image, '-ec',
               'test "$(sha256sum /verifier.py | cut -d" " -f1)" = "$1"; '
               'exec env -i PATH=/usr/bin:/bin /runtime/bin/python -I -B /verifier.py',
               'verify', verifier_code]
    timeout = min(60, (utc(job['expiresAt']) - datetime.now(UTC)).total_seconds())
    if timeout <= 0:
        raise ValueError('SEMANTIC_JOB_UNAUTHORIZED')
    try:
        verification = json.loads(run_bounded(command, payload, timeout))
    finally:
        subprocess.run(['/usr/bin/docker', 'rm', '-f', name], stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL, timeout=10, env={'PATH': '/usr/bin:/bin'})
    completed = datetime.now(UTC)
    if (completed >= utc(job['expiresAt'])
            or verification != {**job['expected'], 'result': 'PASS'}):
        raise ValueError('SEMANTIC_CONTAINER_VERIFICATION_FAILED')
    receipt = binding(job_id, job, image, verifier_code)
    receipt.update(completedAt=completed.isoformat(), verification=verification)
    atomic_json(jobs / (job_id + '.result'), receipt)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jobs', type=Path)
    parser.add_argument('job_id')
    parser.add_argument('image')
    parser.add_argument('verifier_code')
    parser.add_argument('policy', type=Path)
    args = parser.parse_args()
    os.umask(0o077)
    execute(args.jobs, args.job_id, args.image, args.verifier_code, args.policy)


if __name__ == '__main__':
    main()
