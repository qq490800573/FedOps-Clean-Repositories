"""Upload retry-state regression using fake connections only; never opens a socket."""
import http.client
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from studio_api.integrations import fedops_web as adapter

class Response:
    def __init__(self, body=b'{"releaseId":"release-fixture","revision":1,"status":"ready"}', error=None, status=201):
        self.body=body;self.error=error;self.status=status
    def read(self):
        if self.error:raise self.error
        return self.body

class Connection:
    def __init__(self,response=None,error=None):
        self.response=response or Response();self.error=error;self.sent=b'';self.headers={};self.closed=False
    def putrequest(self,method,target):
        self.method=method;self.target=target
        if self.error:raise self.error
    def putheader(self,key,value):self.headers[key]=value
    def endheaders(self):pass
    def send(self,chunk):self.sent+=chunk
    def getresponse(self):return self.response
    def close(self):self.closed=True

class UploadRetryStateTest(unittest.TestCase):
    def upload(self,connections,**kwargs):
        with tempfile.TemporaryDirectory(prefix='lc00-upload-') as directory:
            source=Path(directory)/'artifact.bin';source.write_bytes(b'same immutable bytes')
            with patch.object(adapter,'fedops_api_url',return_value='https://lc00.invalid/fedops/api/fixture'), \
                 patch.object(adapter,'_fedops_headers',return_value={'Cookie':'isolated-fixture'}), \
                 patch.object(adapter,'_connection',side_effect=[(c,'/fixture') for c in connections]) as factory, \
                 patch.object(adapter.time,'sleep'):
                try:return adapter.upload_fedops_binary({},'fixture',source,content_type='application/octet-stream',**kwargs),factory.call_count
                finally:
                    for c in connections[:factory.call_count]:self.assertTrue(c.closed)

    def test_first_success_preserves_legacy_release_response(self):
        c=Connection();result,count=self.upload([c])
        self.assertEqual(result,{'releaseId':'release-fixture','revision':1,'status':'ready'})
        self.assertEqual(count,1);self.assertEqual(c.sent,b'same immutable bytes');self.assertEqual(c.method,'POST')

    def test_first_failure_then_retry_success_uses_same_upload(self):
        first=Connection(error=OSError('first connection lost'));second=Connection()
        result,count=self.upload([first,second])
        self.assertEqual(count,2);self.assertEqual(result['status'],'ready')
        self.assertEqual(second.sent,b'same immutable bytes')

    def test_lost_first_body_then_failed_retry_cannot_reuse_stale_201(self):
        first=Connection(Response(error=OSError('first response body lost')))
        second=Connection(error=OSError('retry connection failed'))
        with self.assertRaisesRegex(RuntimeError,'Could not upload') as raised:self.upload([first,second])
        self.assertIsInstance(raised.exception.__cause__,OSError)
        self.assertIn('retry connection failed',str(raised.exception))

    def test_two_response_body_failures_cannot_return_empty_json(self):
        first=Connection(Response(error=OSError('first body lost')))
        second=Connection(Response(error=OSError('second body lost')))
        with self.assertRaisesRegex(RuntimeError,'Could not upload'):self.upload([first,second])

    def test_two_connection_failures_are_reported(self):
        with self.assertRaisesRegex(RuntimeError,'Could not upload'):
            self.upload([Connection(error=OSError('one')),Connection(error=OSError('two'))])

    def test_malformed_json_fails_without_an_extra_write_retry(self):
        c=Connection(Response(b'{"partial":'))
        with self.assertRaisesRegex(RuntimeError,'not valid JSON'):self.upload([c])
        self.assertTrue(c.closed)

    def test_http_incomplete_read_is_never_an_empty_success(self):
        c=Connection(Response(error=http.client.IncompleteRead(b'{',20)))
        with self.assertRaises(http.client.IncompleteRead):self.upload([c])

    def test_model_upload_and_put_keep_original_method_headers_and_fields(self):
        c=Connection(Response(b'{"modelVersionId":"model-fixture","sha256":"unchanged"}'))
        result,count=self.upload([c],method='PUT',headers={'X-FedOps-SHA256':'a'*64})
        self.assertEqual(result,{'modelVersionId':'model-fixture','sha256':'unchanged'})
        self.assertEqual(c.method,'PUT');self.assertEqual(c.headers['X-FedOps-SHA256'],'a'*64);self.assertEqual(count,1)

    def test_complete_empty_204_response_remains_backward_compatible(self):
        result,count=self.upload([Connection(Response(b'',status=204))])
        self.assertEqual(result,{});self.assertEqual(count,1)

if __name__=='__main__':unittest.main()
