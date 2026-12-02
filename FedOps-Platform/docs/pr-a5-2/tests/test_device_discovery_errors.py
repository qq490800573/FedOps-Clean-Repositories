import unittest
from urllib.error import HTTPError, URLError
from studio_api.features.android_conversion.device_discovery_errors import discovery_failure

class DiscoveryErrorsTest(unittest.TestCase):
    def test_upstream_status_preserved_without_sensitive_body(self):
        for status in (401,403,404,409,422,500,502,503):
            with self.subTest(status=status):
                error = RuntimeError("sensitive upstream body")
                error.__cause__ = HTTPError("http://private",status,"secret",{},None)
                actual, code = discovery_failure(error)
                self.assertEqual(actual,status)
                self.assertTrue(code.startswith("DEVICE_DISCOVERY_"))
                self.assertNotIn("secret",code)
    def test_timeout_and_transport(self):
        self.assertEqual(discovery_failure(URLError(TimeoutError()))[0],504)
        self.assertEqual(discovery_failure(RuntimeError("offline"))[0],503)
    def test_scope_mismatch_is_not_service_outage(self):
        self.assertEqual(discovery_failure(ValueError("DEVICE_DISCOVERY_SCOPE_MISMATCH")),(502,"DEVICE_DISCOVERY_INVALID_RESPONSE"))
    def test_access_denied_remains_denied(self):
        self.assertEqual(discovery_failure(PermissionError())[0],403)
