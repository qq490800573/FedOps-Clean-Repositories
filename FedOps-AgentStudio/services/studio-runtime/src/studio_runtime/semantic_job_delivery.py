"""Socket-activated deployment operator. The signer supplies only a preauthorized job ID."""
import argparse
import base64
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

from .android_source import atomic_json
from .semantic_container_job import execute, load_job, read_result, run_bounded, validate_image
from .semantic_signing_role import MAX_INPUT
from .source_declaration_signing import _secure_file
from .trusted_data_evidence import sha256

JOBS = Path('/protected-jobs')
PROGRAM = Path('/runtime-source/studio_runtime/semantic_csv_verifier.py')


def transfer(operation, job_id, image, approved_code=None):
    job, payload = load_job(JOBS, job_id)
    if operation == 'export':
        sys.stdout.write(json.dumps({'job': job, 'input': base64.b64encode(payload).decode('ascii')}))
        return
    if operation != 'publish':
        raise ValueError('SEMANTIC_DELIVERY_OPERATION_INVALID')
    value = json.loads(sys.stdin.buffer.read(65537))
    os.umask(0o077)
    with tempfile.TemporaryDirectory() as directory:
        atomic_json(Path(directory) / (job_id + '.result'), value)
        if approved_code is not None and not sha256(approved_code):
            raise ValueError('SEMANTIC_DELIVERY_CONFIG_INVALID')
        read_result(Path(directory), job_id, job, image, PROGRAM, approved_code=approved_code)
    atomic_json(JOBS / (job_id + '.result'), value)


def deliver(job_id, image, verifier, policy, volume, runtime_source, *, deployments=None):
    validate_image(image)
    if not sha256(job_id) or not sha256(verifier) or not re.fullmatch(r'[\w.-]+', volume, re.ASCII):
        raise ValueError('SEMANTIC_DELIVERY_CONFIG_INVALID')
    def command(operation, selected_image, selected_code=None):
        option = ',readonly' if operation == 'export' else ''
        return ['/usr/bin/docker', 'run', '--rm', '--pull=never', '-i', '--network=none',
                '--read-only', '--cap-drop=ALL', '--security-opt=no-new-privileges:true',
                '--user=0:0', '--log-driver=none', '--tmpfs=/tmp:mode=1777,noexec,nosuid,nodev',
                '--mount', f'type=volume,src={volume},dst={JOBS},volume-subpath=semantic-jobs{option}',
                '--mount', f'type=bind,src={runtime_source},dst=/runtime-source,readonly',
                '--env', 'PYTHONPATH=/runtime-source', '--entrypoint=/runtime/bin/python',
                image, '-B', '-m', 'studio_runtime.semantic_job_delivery',
                '--transfer', operation, job_id, selected_image,
                *([selected_code] if selected_code is not None else [])]
    exported = json.loads(run_bounded(command('export', image), b'', 12, limit=MAX_INPUT * 2))
    with tempfile.TemporaryDirectory() as directory:
        jobs = Path(directory)
        atomic_json(jobs / (job_id + '.json'), exported['job'])
        fd = os.open(jobs / (job_id + '.input'), os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, 'wb') as stream:
            stream.write(base64.b64decode(exported['input'], validate=True))
        execute(jobs, job_id, image, verifier, policy, deployments=deployments)
        receipt = (jobs / (job_id + '.result')).read_bytes()
        selected = json.loads(receipt)
        selected_image, selected_code = selected['imageId'], selected['verifierCodeSha256']
        validate_image(selected_image)
        run_bounded(command('publish', selected_image, selected_code), receipt, 12)


def main():
    if len(sys.argv) in (5, 6) and sys.argv[1] == '--transfer':
        transfer(*sys.argv[2:])
        return
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('image')
    parser.add_argument('verifier')
    parser.add_argument('policy', type=Path)
    parser.add_argument('volume')
    parser.add_argument('runtime_source', type=Path)
    parser.add_argument('--deployments', type=Path)
    options = parser.parse_args()
    os.umask(0o077)
    job_id = sys.stdin.buffer.readline(66).decode('ascii')
    if not job_id.endswith('\n') or not sha256(job_id[:-1]):
        raise ValueError('SEMANTIC_DELIVERY_REQUEST_INVALID')
    deployments = None
    if options.deployments is not None:
        if not options.deployments.is_absolute() or options.deployments.resolve() != options.deployments:
            raise ValueError('SEMANTIC_DELIVERY_CONFIG_INVALID')
        deployments = json.loads(_secure_file(options.deployments, private=True))
    deliver(job_id[:-1], options.image, options.verifier, options.policy,
            options.volume, options.runtime_source, deployments=deployments)
    sys.stdout.buffer.write(b'READY\n')


if __name__ == '__main__':
    main()
