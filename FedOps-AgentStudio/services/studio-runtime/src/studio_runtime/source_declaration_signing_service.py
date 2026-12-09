"""Local Ed25519 signer. Its private key is mounted only in the signer service."""
import argparse
import hashlib
import stat
import json
import os
import re
import socketserver
import subprocess
import tempfile
from pathlib import Path
from datetime import UTC, datetime

from .android_source import canonical_bytes
from .source_declaration_signing import MAX_BYTES, _secure_file
from .source_assertion import authorize_registration


def verify_ed25519(public_key, body, signature):
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        (root / 'public.pem').write_text(public_key, encoding='ascii')
        (root / 'statement').write_bytes(body)
        (root / 'signature').write_bytes(bytes.fromhex(signature))
        return subprocess.run(['/usr/bin/openssl', 'pkeyutl', '-verify', '-rawin', '-pubin',
                               '-inkey', str(root / 'public.pem'), '-in', str(root / 'statement'),
                               '-sigfile', str(root / 'signature')], capture_output=True, timeout=5).returncode == 0


def persist_once(path, body, *, allow_repeat):
    with tempfile.NamedTemporaryFile(dir=path.parent) as pending:
        pending.write(body)
        pending.flush()
        os.fsync(pending.fileno())
        try:
            os.link(pending.name, path)
        except FileExistsError:
            if not allow_repeat or _secure_file(path, private=True) != body:
                raise
        fd = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)


def register_request(server, request):
    if not server.registration:
        raise ValueError('SOURCE_REGISTRATION_UNAVAILABLE')
    root, platform_key, declaration_key = server.registration
    claims = authorize_registration(request, platform_key=platform_key,
                                    declaration_key=declaration_key, verify=verify_ed25519)
    statement = request['statement']
    persist_once(root / 'used' / claims['assertionId'], canonical_bytes(claims), allow_repeat=False)
    persist_once(root / (claims['sourceIdentityDigest'] + '.json'),
                 canonical_bytes(statement), allow_repeat=True)
    return statement


class SigningRequest(socketserver.StreamRequestHandler):
    def handle(self):
        self.request.settimeout(5)
        try:
            body = self.rfile.read(MAX_BYTES + 1)
            if len(body) > MAX_BYTES:
                return
            request = json.loads(body)
            from .semantic_signing_role import OPERATION
            if request.get('operation') == OPERATION:
                role = getattr(self.server, 'semantic_role', None)
                if role is not None:
                    self.wfile.write(canonical_bytes(role.issue(request)))
                return
            registered = request.get('operation') == 'register-and-sign-v1'
            statement = register_request(self.server, request) if registered else request
            body = canonical_bytes(statement) if registered else body
            identity = statement['identity']['sourceIdentityDigest']
            reviewer = statement['reviewer']
            if not re.fullmatch('[a-f0-9]{64}', identity) or not isinstance(reviewer, str) or not reviewer:
                return
            root = self.server.registration[0] if registered else self.server.candidates
            candidate = json.loads(_secure_file(root / (identity + '.json'), private=True))
            if (body != canonical_bytes(candidate)
                    or datetime.fromisoformat(candidate['expiresAt']) <= datetime.now(UTC)):
                return
            with tempfile.NamedTemporaryFile() as message:
                message.write(body)
                message.flush()
                signature = subprocess.run(['/usr/bin/openssl', 'pkeyutl', '-sign', '-rawin',
                                            '-inkey', str(self.server.key), '-in', message.name],
                                           capture_output=True, timeout=5, check=True).stdout
            if len(signature) == 64:
                self.wfile.write(signature.hex().encode('ascii'))
        except (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError):
            return


def pinned_platform_key(path, expected):
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, 'rb') as stream:
        meta = os.fstat(stream.fileno())
        if not stat.S_ISREG(meta.st_mode) or meta.st_mode & 0o022 or meta.st_size > 1024:
            raise ValueError('SOURCE_REGISTRATION_KEY_INVALID')
        key = stream.read(1025)
    if hashlib.sha256(key).hexdigest() != expected:
        raise ValueError('SOURCE_REGISTRATION_KEY_INVALID')
    return key.decode('ascii')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--socket', type=Path, required=True)
    parser.add_argument('--private-key', type=Path, required=True)
    parser.add_argument('--candidates', type=Path, required=True)
    parser.add_argument('--registration-directory', type=Path)
    parser.add_argument('--platform-assertion-public-key', type=Path)
    parser.add_argument('--declaration-public-key', type=Path)
    parser.add_argument('--platform-assertion-key-sha256')
    parser.add_argument('--semantic-store', type=Path)
    parser.add_argument('--semantic-jobs', type=Path)
    parser.add_argument('--semantic-private-key', type=Path)
    parser.add_argument('--semantic-verifier', type=Path)
    parser.add_argument('--semantic-issuer-id')
    parser.add_argument('--semantic-key-id')
    parser.add_argument('--semantic-runtime', type=Path)
    parser.add_argument('--semantic-container-image')
    parser.add_argument('--semantic-operator-socket', type=Path)
    parser.add_argument('--semantic-verifier-deployments', type=Path)
    options = parser.parse_args()
    from .semantic_signing_role import SemanticSigningRole
    semantic = (options.semantic_store, options.semantic_jobs, options.semantic_private_key,
                options.semantic_verifier, options.semantic_issuer_id, options.semantic_key_id)
    role = None
    if any(semantic) or options.semantic_runtime is not None or options.semantic_container_image is not None or options.semantic_operator_socket is not None or options.semantic_verifier_deployments is not None:
        if not all(semantic):
            raise ValueError('SEMANTIC_ROLE_CONFIG_INVALID')
        role = SemanticSigningRole(*semantic, runtime=options.semantic_runtime,
                                   container_image=options.semantic_container_image,
                                   operator_socket=options.semantic_operator_socket,
                                   verifier_deployments=options.semantic_verifier_deployments)
        role.check_configuration(options.private_key)
    _secure_file(options.private_key, private=True)
    os.umask(0o077)
    if options.socket.is_socket():
        options.socket.unlink()
    with socketserver.UnixStreamServer(str(options.socket), SigningRequest) as server:
        server.key = options.private_key
        server.semantic_role = role
        server.candidates = options.candidates
        server.registration = None
        registration = (options.registration_directory, options.platform_assertion_public_key,
                        options.declaration_public_key)
        if any(registration):
            if not all(registration) or not all(path.is_absolute() for path in registration):
                raise ValueError('SOURCE_REGISTRATION_CONFIG_INVALID')
            root, platform, declaration = registration
            for directory in (root, root / 'used'):
                directory.mkdir(mode=0o700, exist_ok=True)
                meta = directory.lstat()
                if directory.is_symlink() or not directory.is_dir() or meta.st_uid != os.getuid() or meta.st_mode & 0o077:
                    raise ValueError('SOURCE_REGISTRATION_CONFIG_INVALID')
            keys = [pinned_platform_key(platform, options.platform_assertion_key_sha256),
                    _secure_file(declaration, private=False).decode('ascii')]
            if keys[0] == keys[1]:
                raise ValueError('SOURCE_REGISTRATION_KEY_REUSE')
            server.registration = (root, *keys)
        server.serve_forever()


if __name__ == '__main__':
    main()
