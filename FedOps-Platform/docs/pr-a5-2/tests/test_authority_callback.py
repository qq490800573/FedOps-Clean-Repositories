import copy,json,os,secrets,unittest
from pathlib import Path
from unittest.mock import patch
from fastapi import HTTPException
from starlette.requests import Request
from studio_api.features.android_conversion.source_registry import RegistryApprovalVerification,verify_trusted_approval
class CallbackAuthorityTest(unittest.TestCase):
    def setUp(self):
        state=json.loads(Path(os.environ['FEDOPS_SNAPSHOT_FIXTURES']).read_text());self.row=next(r for r in state['runs'] if r.get('manifest'))
        self.m=self.row['manifest'];s=self.m['provenance']['source'];self.binding=json.loads(os.environ['FEDOPS_AUTHORITY_TEST_BINDINGS'])[0];self.key=secrets.token_hex(32)
        env=patch.dict(os.environ,{'FEDOPS_SOURCE_AUTHORITIES':json.dumps([self.binding]),'FEDOPS_SOURCE_SERVER_ID':self.binding['canonicalServerId'],'FEDOPS_SOURCE_APPROVAL_KEYS':json.dumps({'test':self.key})});env.start();self.addCleanup(env.stop)
        self.proof={'schemaVersion':'1.0.0','authorityId':self.binding['authorityId'],'canonicalServerId':self.binding['canonicalServerId'],'historicalServerId':s['serverId'],'backendBaseUrl':self.binding['backendBaseUrl'],'ownerId':self.row['reviewerIdentity'],**{k:s[k] for k in ('taskId','accountKey','releaseId','revision','modelVersionId','sourceIdentityDigest','sourceReleaseBundleSha256','sourceReleaseManifestSha256','checkpointSha256','parameterSignatureFingerprint')}}
        module='studio_api.features.android_conversion.source_registry'
        for target,value in [('projection_for_source',(self.m,{})),('conversion_run',{}),('build_source_snapshot',{}),('output_root',Path('/unused-output')),('snapshot_store_root',Path('/unused-root')),('source_snapshot_root',Path('/unused')),('publication_review',{'reviewType':'OWNER_MANAGED','reviewerIdentity':self.row['reviewerIdentity']})]:
            mock=patch(module+'.'+target,return_value=value);mock.start();self.addCleanup(mock.stop)
    def call(self,proof=None,key=None):
        request=Request({'type':'http','headers':[(b'authorization',('Bearer '+(key or self.key)).encode()),(b'x-fedops-key-id',b'test')]})
        body=RegistryApprovalVerification(manifest=self.m,manifestSha256=self.row['artifactSetManifestSha256'],nonce='a'*48,stage='publish',sourceAuthority=proof or self.proof)
        return verify_trusted_approval(request,body)
    def test_exact_authority_proof_still_requires_matching_persisted_review_owner(self):
        self.assertTrue(self.call()['approved']);proof=copy.deepcopy(self.proof);proof['ownerId']='f'*24
        with self.assertRaises(HTTPException) as error:self.call(proof)
        self.assertEqual(error.exception.status_code,409)
    def test_other_account_or_origin_proof_cannot_inherit_review(self):
        for field in ['accountKey','backendBaseUrl','releaseId','sourceIdentityDigest']:
            proof=copy.deepcopy(self.proof);proof[field]='wrong'
            with self.assertRaises(HTTPException) as error:self.call(proof)
            self.assertEqual(error.exception.status_code,409)
    def test_wrong_service_key_rejected_before_any_authority(self):
        with self.assertRaises(HTTPException) as error:self.call(key='wrong-key')
        self.assertEqual(error.exception.status_code,401)
