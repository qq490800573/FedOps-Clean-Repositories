"""Operator-staged semantic jobs for the existing protected Unix signer."""
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
import hashlib
import json
import os
from pathlib import Path
import socket
import stat
import subprocess

from .source_declaration_signing import _secure_file

OPERATION = 'issue-semantic-evidence-v1'
REGISTRY_FIELDS = {'taskId', 'releaseId', 'modelVersionId', 'sourceIdentityDigest'}
MAX_INPUT = 64 * 1024 * 1024


def protected_job_input(path):
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), 'rb') as stream:
        meta = os.fstat(stream.fileno())
        if (not stat.S_ISREG(meta.st_mode) or meta.st_uid != os.getuid()
                or meta.st_mode & 0o077 or meta.st_size > MAX_INPUT):
            raise ValueError('SEMANTIC_JOB_INPUT_UNTRUSTED')
        data = stream.read(MAX_INPUT + 1)
    if len(data) > MAX_INPUT:
        raise ValueError('SEMANTIC_JOB_INPUT_UNTRUSTED')
    return data


def spki_sha256(path, *, private=False):
    _secure_file(path, private=private)
    arguments = [] if private else ['-pubin']
    result = subprocess.run(['/usr/bin/openssl', 'pkey', *arguments, '-in', str(path),
                             '-pubout', '-outform', 'DER'], capture_output=True, check=True, timeout=5)
    return hashlib.sha256(result.stdout).hexdigest()


def sandboxed_verifier(program, input_bytes, *, runtime):
    """Run without the host namespace, protected files, socket or signer environment."""
    command = ['/usr/bin/bwrap', '--unshare-all', '--die-with-parent', '--new-session',
               '--clearenv', '--ro-bind', '/usr', '/usr', '--symlink', 'usr/bin', '/bin',
               '--symlink', 'usr/lib', '/lib', '--symlink', 'usr/lib64', '/lib64',
               '--proc', '/proc', '--dev', '/dev', '--tmpfs', '/tmp', '--chdir', '/tmp',
               '--ro-bind', str(program), '/verifier.py']
    executable = '/usr/bin/python3'
    if runtime is not None:
        # A dedicated python environment, never a general operator directory.
        command.extend(['--ro-bind', str(runtime), '/runtime'])
        executable = '/runtime/bin/python'
    result = subprocess.run([*command, '--', executable, '-I', '-B', '/verifier.py'],
                            input=input_bytes, capture_output=True, check=True, timeout=60)
    return json.loads(result.stdout)


@dataclass(frozen=True)
class SemanticSigningRole:
    store: Path
    jobs: Path
    private_key: Path
    verifier_file: Path
    issuer_id: str
    key_id: str
    runtime: Path | None = None
    container_image: str | None = None
    operator_socket: Path | None = None
    verifier_deployments: Path | None = None

    @contextmanager
    def trust_generation(self):
        from .verified_prepared_source import evidence_root
        with evidence_root() as root:
            yield Path(root) if root else self.store

    def check_configuration(self, source_private_key):
        from .trusted_data_evidence import select_semantic_anchor

        for folder in (self.store, self.jobs):
            info = folder.lstat()
            if (not folder.is_absolute() or not stat.S_ISDIR(info.st_mode)
                    or info.st_uid != os.getuid() or info.st_mode & 0o077):
                raise ValueError('SEMANTIC_ROLE_CONFIG_INVALID')
        if self.container_image is not None:
            from .semantic_container_job import validate_image
            validate_image(self.container_image)
            if self.runtime is not None:
                raise ValueError('SEMANTIC_ROLE_CONFIG_INVALID')
        if self.operator_socket is not None and (self.container_image is None
                or not self.operator_socket.is_absolute() or not self.operator_socket.is_socket()):
            raise ValueError('SEMANTIC_OPERATOR_CONFIG_INVALID')
        if self.verifier_deployments is not None:
            if (self.operator_socket is None or not self.verifier_deployments.is_absolute()
                    or self.verifier_deployments.resolve() != self.verifier_deployments):
                raise ValueError('SEMANTIC_VERIFIER_DEPLOYMENT_UNTRUSTED')
            _secure_file(self.verifier_deployments, private=True)
        isolated_roots = (Path('/usr'),)
        protected_paths = (self.store, self.jobs, self.private_key, source_private_key)
        if any(not path.is_absolute() or any(path.resolve().is_relative_to(root)
                                             for root in isolated_roots)
               for path in protected_paths):
            raise ValueError('SEMANTIC_ROLE_CONFIG_INVALID')
        if self.runtime is not None:
            if (not self.runtime.is_absolute() or not self.runtime.is_dir()
                    or self.runtime.resolve() != self.runtime
                    or any(path.resolve().is_relative_to(self.runtime) for path in protected_paths)):
                raise ValueError('SEMANTIC_ROLE_RUNTIME_INVALID')
        with self.trust_generation() as trust:
            policy = json.loads(_secure_file(trust / 'policy.json', private=False))
            _, anchor = select_semantic_anchor(policy, trust / 'authority.pub', self.issuer_id, self.key_id)
            pub_id = spki_sha256(anchor)
            if (pub_id != self.key_id or spki_sha256(self.private_key, private=True) != pub_id
                    or spki_sha256(source_private_key, private=True) == pub_id
                    or spki_sha256(trust / 'authority.pub') == pub_id):
                raise ValueError('SEMANTIC_ROLE_KEY_REUSE_OR_MISMATCH')

    def issue(self, request):
        with self.trust_generation() as trust:
            return self._issue(request, trust)

    def _issue(self, request, trust):
        from .android_source import atomic_json, digest
        from .trusted_data_evidence import SEMANTIC_SCOPE, issue_evidence, sha256, utc, verify_evidence

        if set(request) != {'operation', 'jobId'} or request['operation'] != OPERATION or not sha256(request['jobId']):
            raise ValueError('SEMANTIC_ROLE_REQUEST_INVALID')
        job_id = request['jobId']
        job = json.loads(_secure_file(self.jobs / (job_id + '.json'), private=True))
        fields = {'schemaVersion', 'verifierId', 'expected', 'registryBinding', 'inputSha256', 'expiresAt'}
        from .source_semantic_binding import formal_job_fields
        if isinstance(job, dict) and job.get('schemaVersion') == '2.0.0':
            fields |= {'semanticAuthorizationDigest', 'imageId', 'verifierCodeSha256'}
        if (not isinstance(job, dict) or set(job) != fields or job['schemaVersion'] not in ('1.0.0', '2.0.0')
                or digest(job) != job_id or utc(job['expiresAt']) <= datetime.now(UTC)
                or job['expected'].get('scope') != SEMANTIC_SCOPE):
            raise ValueError('SEMANTIC_JOB_UNAUTHORIZED')
        image = self.container_image
        program_file = self.verifier_file
        inputs = protected_job_input(self.jobs / (job_id + '.input'))
        if hashlib.sha256(inputs).hexdigest() != job['inputSha256']:
            raise ValueError('SEMANTIC_JOB_INPUT_MISMATCH')
        if self.verifier_deployments is not None and job['schemaVersion'] == '2.0.0':
            from .semantic_container_job import select_approved_verifier
            deployments = json.loads(_secure_file(self.verifier_deployments, private=True))
            scoped_policy = json.loads(_secure_file(trust / 'policy.json', private=False))
            image, code = select_approved_verifier(job, json.loads(inputs), scoped_policy, deployments)
            name = deployments[job['verifierId']].get('program')
            if not isinstance(name, str) or not name.endswith('.py') or Path(name).name != name:
                raise ValueError('SEMANTIC_VERIFIER_DEPLOYMENT_UNTRUSTED')
            program_file = self.verifier_deployments.parent / name
            if hashlib.sha256(_secure_file(program_file, private=False)).hexdigest() != code:
                raise ValueError('SEMANTIC_CONTAINER_VERIFIER_CHANGED')
        formal = formal_job_fields(job, image, hashlib.sha256(
            _secure_file(program_file, private=False)).hexdigest())
        receipts = self.store / 'semantic-job-receipts'
        receipts.mkdir(mode=0o700, exist_ok=True)
        info = receipts.lstat()
        if (not stat.S_ISDIR(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077):
            raise ValueError('SEMANTIC_JOB_RECEIPT_UNTRUSTED')
        pointer = receipts / (job_id + '.json')
        policy = trust / 'policy.json'
        public = trust / 'authority.pub'
        revocations = trust / 'revocations.json'
        try:
            recent = json.loads(_secure_file(pointer, private=True))
        except FileNotFoundError:
            recent = None
        if recent is not None:
            if image is not None:
                if (set(recent) != {'envelope', 'jobId', 'imageId'}
                        or recent['jobId'] != job_id or recent['imageId'] != image):
                    raise ValueError('SEMANTIC_JOB_RECEIPT_UNTRUSTED')
                recent = recent['envelope']
            elif 'envelope' in recent:
                raise ValueError('SEMANTIC_JOB_RECEIPT_UNTRUSTED')
            if (recent['certificate']['schemaVersion'] != '2.0.0'
                    or recent['certificate']['issuerId'] != self.issuer_id
                    or recent['certificate']['keyId'] != self.key_id):
                raise ValueError('SEMANTIC_JOB_RECEIPT_UNTRUSTED')
            revoked = json.loads(_secure_file(revocations, private=False))
            if recent['certificate']['evidenceId'] in revoked.get('revoked', []):
                raise ValueError('DATA_EVIDENCE_REVOKED')
            try:
                verify_evidence(recent, policy_file=policy, public_key_file=public,
                                revocation_file=revocations,
                                expected={**job['expected'], **formal, 'registryBinding': job['registryBinding']})
            except ValueError as error:
                if str(error) != 'DATA_EVIDENCE_EXPIRED':
                    raise
            else:
                return recent
        deadline = utc(job['expiresAt'])
        protected_verification = None
        if image is not None:
            from .semantic_container_job import read_result
            try:
                protected_verification, completed = read_result(
                    self.jobs, job_id, job, image, program_file)
            except (FileNotFoundError, ValueError) as error:
                if self.operator_socket is None or (isinstance(error, ValueError)
                        and str(error) != 'SEMANTIC_CONTAINER_RESULT_EXPIRED'):
                    raise
                wait = min(85, (deadline - datetime.now(UTC)).total_seconds())
                if wait <= 0:
                    raise ValueError('SEMANTIC_JOB_UNAUTHORIZED')
                with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as connection:
                    connection.settimeout(wait)
                    connection.connect(str(self.operator_socket))
                    connection.sendall((job_id + '\n').encode('ascii'))
                    with connection.makefile('rb') as response:
                        if response.readline(16) != b'READY\n':
                            raise ValueError('SEMANTIC_OPERATOR_FAILED')
                protected_verification, completed = read_result(
                    self.jobs, job_id, job, image, program_file)
            verifier_policy = json.loads(_secure_file(policy, private=False))['verifiers'][job['verifierId']]
            deadline = min(deadline, completed + timedelta(seconds=verifier_policy['maxAgeSeconds']))

        def run_verifier(program, payload):
            if protected_verification is not None:
                if program.read_bytes() != program_file.read_bytes():
                    raise ValueError('SEMANTIC_CONTAINER_VERIFIER_CHANGED')
                return protected_verification
            return sandboxed_verifier(program, payload, runtime=self.runtime)

        envelope = issue_evidence(
            verifier_id=job['verifierId'], verifier_file=program_file, input_bytes=inputs,
            private_key_file=self.private_key, policy_file=policy,
            public_key_file=public, revocation_file=revocations,
            expected=job['expected'], certificate_directory=self.store / 'certificates',
            semantic_identity={'issuerId': self.issuer_id, 'keyId': self.key_id,
                               'registryBinding': job['registryBinding'], **formal},
            verifier_runner=run_verifier,
            authorization_expires_at=deadline,
        )
        stored = (envelope if image is None else
                  dict(envelope=envelope, jobId=job_id, imageId=image))
        atomic_json(pointer, stored)
        return envelope


def request_semantic_evidence(socket_path, job_id):
    from .android_source import canonical_bytes
    from .trusted_data_evidence import sha256

    if not sha256(job_id):
        raise ValueError('SEMANTIC_ROLE_REQUEST_INVALID')
    from .source_declaration_signing import MAX_BYTES
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as client:
        client.settimeout(90)
        client.connect(str(socket_path))
        client.sendall(canonical_bytes({'operation': OPERATION, 'jobId': job_id}))
        client.shutdown(socket.SHUT_WR)
        with client.makefile('rb') as response:
            body = response.read(MAX_BYTES + 1)
    if not body or len(body) > MAX_BYTES:
        raise ValueError('SEMANTIC_ROLE_ISSUANCE_REJECTED')
    return json.loads(body)
