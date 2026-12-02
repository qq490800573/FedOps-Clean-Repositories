"""HTTP artifact opt-in is scoped to the selected server, before each request."""
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import urllib.request

from fastapi import HTTPException

from studio_api.features.registry.router import artifact_download_response
from studio_api.integrations.fedops_web import _ArtifactRedirect, download_fedops_artifact
from studio_api.server_profiles import ServerProfile


def session(host='f.example.test', allow=True):
    return {'fedops_auth': {'server_profile': ServerProfile(
        'server-test', 'Test', f'https://{host}/fedops', allow),
        'cookieHeader': 'test-cookie', 'accessToken': 'test-token'}}


class Response(io.BytesIO):
    def __init__(self, url, content=b'model'):
        super().__init__(content)
        self.url = url

    def geturl(self):
        return self.url


class ArtifactPolicyTests(unittest.TestCase):
    def test_opt_in_allows_same_host_storage_port_without_credentials(self):
        url = 'http://f.example.test:30900/models/model'
        with tempfile.TemporaryDirectory() as root, patch(
            'studio_api.integrations.fedops_web.urllib.request.build_opener'
        ) as opener:
            opener.return_value.open.return_value = Response(url)
            destination = Path(root) / 'model'
            download_fedops_artifact(url, destination, 5, session=session())
            self.assertEqual(destination.read_bytes(), b'model')
            request = opener.return_value.open.call_args.args[0]
            self.assertEqual(request.header_items(), [('Accept', 'application/octet-stream')])

    def test_http_scope_does_not_transfer_between_servers(self):
        url = 'http://f.example.test:30900/model'
        for selected in [session(allow=False), session('g.example.test'), None, {}]:
            with self.subTest(selected=selected is None), tempfile.TemporaryDirectory() as root, patch(
                'studio_api.integrations.fedops_web.urllib.request.build_opener'
            ) as opener:
                with self.assertRaisesRegex(RuntimeError, 'unsupported artifact URL'):
                    download_fedops_artifact(url, Path(root) / 'model', 5, session=selected)
                opener.assert_not_called()

    def test_legacy_global_environment_cannot_bypass_server_opt_in(self):
        with patch.dict('os.environ', {'STUDIO_ALLOW_INSECURE_ARTIFACT_URLS': '1'}), \
             tempfile.TemporaryDirectory() as root:
            with self.assertRaisesRegex(RuntimeError, 'unsupported artifact URL'):
                download_fedops_artifact('http://f.example.test/model', Path(root) / 'model', 5)

    def test_https_external_storage_remains_supported(self):
        url = 'https://storage.example.test/model'
        with tempfile.TemporaryDirectory() as root, patch(
            'studio_api.integrations.fedops_web.urllib.request.build_opener'
        ) as opener:
            opener.return_value.open.return_value = Response(url)
            download_fedops_artifact(url, Path(root) / 'model', 5, session=session(allow=False))

    def test_cross_host_redirect_is_rejected_before_request(self):
        for newurl in ['http://g.example.test/model', 'https://g.example.test/model',
                       'http://169.254.169.254/latest/meta-data/']:
            with self.subTest(newurl=newurl), patch.object(
                urllib.request.HTTPRedirectHandler, 'redirect_request'
            ) as follow:
                policy = _ArtifactRedirect(session())
                policy.validate('http://f.example.test:30900/model')
                with self.assertRaises(RuntimeError):
                    policy.redirect_request(urllib.request.Request('http://f.example.test:30900/model'),
                                            None, 302, 'Found', {}, newurl)
                follow.assert_not_called()

    def test_same_host_redirect_and_https_upgrade_work(self):
        policy = _ArtifactRedirect(session())
        policy.validate('http://f.example.test:30900/model')
        for newurl in ['http://f.example.test:30901/model', 'https://f.example.test/model']:
            redirected = policy.redirect_request(urllib.request.Request('http://f.example.test:30900/model'),
                                                  None, 302, 'Found', {}, newurl)
            self.assertEqual(redirected.full_url, newurl)

    def test_https_downgrade_to_unapproved_host_is_rejected(self):
        for selected in [session(), session(allow=False)]:
            policy = _ArtifactRedirect(selected)
            policy.validate('https://storage.example.test/model')
            with self.assertRaises(RuntimeError):
                policy.validate('http://storage.example.test/model')

    def test_embedded_credentials_and_invalid_urls_are_rejected(self):
        for url in ['http://user:password@f.example.test/model', 'file:///tmp/model',
                    'http://f.example.test:bad/model', 'http://[invalid/model',
                    'http://f.example.test/\nmodel']:
            with self.subTest(url=url):
                with self.assertRaises(RuntimeError):
                    _ArtifactRedirect(session()).validate(url)

    def test_final_response_validation_and_size_checks_remove_partial_file(self):
        for final_url, content in [('http://g.example.test/model', b'model'),
                                   ('http://f.example.test/model', b'too-large'),
                                   ('http://f.example.test/model', b'x')]:
            with self.subTest(final_url=final_url, content=content), tempfile.TemporaryDirectory() as root, patch(
                'studio_api.integrations.fedops_web.urllib.request.build_opener'
            ) as opener:
                opener.return_value.open.return_value = Response(final_url, content)
                destination = Path(root) / 'model'
                with self.assertRaises(RuntimeError):
                    download_fedops_artifact('http://f.example.test/model', destination, 5, session=session())
                self.assertFalse(destination.exists())


class RegistryHttpTests(unittest.IsolatedAsyncioTestCase):
    async def test_http_file_is_proxied_without_redirect_or_credentials(self):
        url = 'http://f.example.test:30900/file'
        with patch('studio_api.integrations.fedops_web.urllib.request.build_opener') as opener:
            opener.return_value.open.return_value = Response(url)
            response = await artifact_download_response(session(), {'url': url, 'size': 5}, fallback_name='model.bin')
            self.assertEqual(Path(response.path).read_bytes(), b'model')
            self.assertEqual(response.filename, 'model.bin')
            await response.background()
            self.assertFalse(Path(response.path).exists())

    async def test_registry_rejects_unapproved_http_before_network_access(self):
        with patch('studio_api.integrations.fedops_web.urllib.request.build_opener') as opener:
            with self.assertRaises(HTTPException) as caught:
                await artifact_download_response(session(allow=False), {'url': 'http://f.example.test/model'}, fallback_name='model')
            self.assertEqual(caught.exception.status_code, 502)
            opener.assert_not_called()


if __name__ == '__main__':
    unittest.main()
