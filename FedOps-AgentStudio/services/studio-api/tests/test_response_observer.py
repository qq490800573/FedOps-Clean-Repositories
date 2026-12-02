import json,unittest
from io import BytesIO
from unittest.mock import patch
from studio_api.integrations.fedops_web import request_fedops_json
class Response(BytesIO):
    status=200;headers={'Content-Type':'application/json; charset=utf-8'}
class ObserverTest(unittest.TestCase):
    def test_optional_observer_receives_only_status_and_media_type(self):
        events=[]
        with patch('studio_api.integrations.fedops_web._auth_open',return_value=Response(b'{"items":[]}')):
            self.assertEqual(request_fedops_json({},'http://test/api',response_observer=lambda *e:events.append(e)),{'items':[]})
        self.assertEqual(events,[(200,'application/json; charset=utf-8')])
    def test_original_python_default_never_requires_response_metadata(self):
        with patch('studio_api.integrations.fedops_web._auth_open',return_value=BytesIO(b'{"python":true}')):
            self.assertEqual(request_fedops_json({},'http://test/api'),{'python':True})
