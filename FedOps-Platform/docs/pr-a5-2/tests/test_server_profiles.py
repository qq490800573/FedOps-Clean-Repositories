import unittest
from unittest.mock import patch
from tempfile import TemporaryDirectory
from pathlib import Path

from studio_api.server_profiles import ServerProfile, session_server, add_server, get_server, browser_web_url
from studio_api.integrations.fedops_web import fedops_api_url, _auth_open, _NoAuthRedirect, login_to_fedops
from studio_api.account import create_account_identity
import urllib.request


class ServerProfilesTest(unittest.TestCase):
    def test_browser_link_mapping_never_changes_api_target_or_identity(self):
        profile = ServerProfile('test', 'Test', 'http://backend:4000/fedops', True)
        subject = profile.account_subject('user')
        with patch.dict('os.environ', {'FEDOPS_BROWSER_URLS': '{"http://backend:4000/fedops":"http://127.0.0.1:28580"}'}):
            self.assertEqual(browser_web_url(profile.web_url), 'http://127.0.0.1:28580')
            self.assertEqual(profile.api_url('tasks'), 'http://backend:4000/fedops/api/tasks')
            self.assertEqual(profile.account_subject('user'), subject)
        with patch.dict('os.environ', {'FEDOPS_BROWSER_URLS': '{"http://backend:4000/fedops":"https://user:secret@example.com"}'}):
            with self.assertRaises(ValueError): browser_web_url(profile.web_url)
    def test_login_uses_selected_server_and_retains_identity(self):
        profile = ServerProfile('f', 'F', 'http://192.9.201.220/fedops', True)
        with patch('studio_api.integrations.fedops_web._auth_open') as opened:
            response = opened.return_value.__enter__.return_value
            response.headers.get_all.return_value = ['access_token=test-only-cookie; HttpOnly']
            response.read.return_value = b'{"_id":"test-user"}'
            authentication = login_to_fedops('test-user', 'test-only', profile)
        self.assertEqual(opened.call_args.args[0].full_url,
                         'http://192.9.201.220/fedops/api/auth/login')
        self.assertIs(authentication['server_profile'], profile)

    def test_authenticated_redirect_is_rejected_even_to_same_host(self):
        request = urllib.request.Request('https://f.example/api/tasks')
        with self.assertRaises(RuntimeError):
            _NoAuthRedirect().redirect_request(request, None, 302, '', {},
                                               'https://f.example/login')

    def test_server_failure_does_not_retry_main(self):
        profile = ServerProfile('f', 'F', 'https://f.example/fedops')
        with patch('studio_api.integrations.fedops_web._auth_open',
                   side_effect=RuntimeError('offline')) as opened:
            with self.assertRaises(RuntimeError):
                login_to_fedops('test-user', 'test-only', profile)
        self.assertEqual(opened.call_count, 1)
        self.assertEqual(opened.call_args.args[0].full_url,
                         'https://f.example/fedops/api/auth/login')

    def test_url_and_identity_isolation(self):
        main = ServerProfile("main", "Main", "https://main.example/fedops/")
        other = ServerProfile("f-onprem", "F", "https://f.example")
        self.assertEqual(main.api_url("tasks"), "https://main.example/fedops/api/tasks")
        self.assertEqual(main.account_subject("same-user"), "same-user")
        self.assertNotEqual(main.account_subject("same-user"), other.account_subject("same-user"))
        self.assertIs(session_server({"fedops_auth": {"server_profile": other}}), other)

    def test_reject_unsafe_urls(self):
        for url in ("http://f.example", "https://user:password@f.example",
                    "https://f.example?token=x", "https://f.example#x",
                    "file:///tmp", "https://f.example:bad", "https://f.example\\x"):
            with self.subTest(url=url), self.assertRaises(ValueError):
                ServerProfile("f", "F", url)

    def test_explicit_http_and_relative_paths(self):
        profile = ServerProfile("f", "F", "http://web.fedops.test", allow_http=True)
        with self.assertRaises(ValueError):
            profile.api_url("https://another.example/api")
        with self.assertRaises(ValueError):
            profile.api_url("//another.example/api")

    def test_persisted_identity_and_duplicate_url(self):
        with TemporaryDirectory() as root, patch('studio_api.server_profiles.PROFILE_FILE', Path(root) / 'servers.json'):
            profile = add_server('F', 'https://f.example/')
            self.assertEqual(get_server(profile.id), profile)
            self.assertEqual(add_server('Other name', 'https://f.example').id, profile.id)
            with self.assertRaises(ValueError):
                get_server('missing')

    def test_session_target_and_credential_boundary(self):
        profile = ServerProfile('f', 'F', 'https://f.example')
        session = {'fedops_auth': {'server_profile': profile}}
        self.assertEqual(fedops_api_url('tasks', session=session), 'https://f.example/api/tasks')
        with self.assertRaises(RuntimeError):
            _auth_open(urllib.request.Request('https://other.example/api/tasks'), session)

    def test_real_account_keys_are_separated(self):
        with TemporaryDirectory() as root, patch('studio_api.account.WORKSPACE_DIR', root):
            raw = {'_id': 'same-id', 'username': 'same-user'}
            legacy = create_account_identity(raw, 'same-user')
            main = create_account_identity(raw, 'same-user', ServerProfile('main', 'Main', 'https://main.example'))
            other = create_account_identity(raw, 'same-user', ServerProfile('f', 'F', 'https://f.example'))
            self.assertEqual(legacy['accountKey'], main['accountKey'])
            self.assertNotEqual(main['accountKey'], other['accountKey'])


if __name__ == "__main__":
    unittest.main()
