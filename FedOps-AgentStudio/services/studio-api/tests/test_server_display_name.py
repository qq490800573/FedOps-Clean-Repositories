"""Operator labels do not change transport, identity or authentication."""
import json
from studio_api import server_profiles as profiles

def test_main_default_remains_compatible(monkeypatch, tmp_path):
    monkeypatch.delenv('FEDOPS_SERVER_NAME', raising=False)
    monkeypatch.setattr(profiles,'PROFILE_FILE',tmp_path/'servers.json')
    current=profiles.get_server('main')
    assert current.name=='Main FedOps'
    assert current.id=='main'
    assert current.account_subject('owner')=='owner'

def test_h4_label_changes_neither_target_nor_account_namespace(monkeypatch,tmp_path):
    monkeypatch.setenv('FEDOPS_SERVER_NAME','H4 Isolated FedOps')
    monkeypatch.setattr(profiles,'PROFILE_FILE',tmp_path/'servers.json')
    current=profiles.get_server('main')
    assert current.name=='H4 Isolated FedOps'
    assert current.web_url==profiles.FEDOPS_BASE_URL
    assert current.api_url('auth/login')==profiles.FEDOPS_BASE_URL+'/api/auth/login'
    assert current.account_subject('owner')=='owner'
    assert profiles.session_server({}).name=='H4 Isolated FedOps'

def test_separate_main_profile_keeps_separate_identity(monkeypatch,tmp_path):
    monkeypatch.setenv('FEDOPS_SERVER_NAME','H4 Isolated FedOps')
    monkeypatch.setattr(profiles,'PROFILE_FILE',tmp_path/'servers.json')
    remote=profiles.add_server('Original Main FedOps','http://studio-local-gateway:8082/fedops',True)
    assert remote.id!='main'
    assert remote.account_subject('owner')!=profiles.get_server('main').account_subject('owner')
    assert profiles.get_server(remote.id).api_url('auth/login')=='http://studio-local-gateway:8082/fedops/api/auth/login'
    assert profiles.get_server('main').web_url==profiles.FEDOPS_BASE_URL

def test_empty_label_retains_original_default(monkeypatch,tmp_path):
    monkeypatch.setenv('FEDOPS_SERVER_NAME','  ')
    monkeypatch.setattr(profiles,'PROFILE_FILE',tmp_path/'servers.json')
    assert profiles.get_server('main').name=='Main FedOps'
