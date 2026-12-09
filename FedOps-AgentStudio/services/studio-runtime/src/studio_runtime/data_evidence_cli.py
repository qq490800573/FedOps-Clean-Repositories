"""Operator entry point. Standard input keeps verification data out of argv and logs."""
import argparse
import json
from pathlib import Path
import sys

from .trusted_data_evidence import issue_evidence, verify_evidence


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--store', type=Path, required=True)
    commands = parser.add_subparsers(dest='command', required=True)
    issue = commands.add_parser('issue')
    issue.add_argument('--verifier-id', required=True)
    issue.add_argument('--verifier', type=Path, required=True)
    issue.add_argument('--key', type=Path, required=True)
    issue.add_argument('--expectation', type=Path, required=True)
    verify = commands.add_parser('verify')
    verify.add_argument('--certificate', type=Path, required=True)
    request = commands.add_parser('request-semantic')
    request.add_argument('--socket', type=Path, required=True)
    request.add_argument('--job-id', required=True)
    request.add_argument('--expectation', type=Path, required=True)
    args = parser.parse_args()
    root = args.store
    config = dict(policy_file=root/'policy.json', public_key_file=root/'authority.pub',
                  revocation_file=root/'revocations.json')
    if args.command == 'issue':
        result = issue_evidence(verifier_id=args.verifier_id, verifier_file=args.verifier,
                                input_bytes=sys.stdin.buffer.read(64*1024*1024+1),
                                private_key_file=args.key,
                                expected=json.loads(args.expectation.read_bytes()),
                                certificate_directory=root/'certificates', **config)['certificate']
    elif args.command == 'request-semantic':
        from .semantic_signing_role import request_semantic_evidence
        envelope = request_semantic_evidence(args.socket, args.job_id)
        result = verify_evidence(envelope, expected=json.loads(args.expectation.read_bytes()), **config)
    else:
        result = verify_evidence(json.loads(args.certificate.read_bytes()), expected=json.load(sys.stdin), **config)
    print(json.dumps({k:result[k] for k in ('evidenceId','scope','result','expiresAt')}))


if __name__ == '__main__':
    main()
