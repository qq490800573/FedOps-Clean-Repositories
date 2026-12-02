"""Real FX export on isolated synthetic checkpoints; no training or business API."""
import json
import zipfile
from pathlib import Path
from unittest.mock import patch

import pytest
import torch
import yaml
from safetensors.torch import save_file

from studio_runtime import release_graph as graph
from studio_runtime import federated_task as task
from studio_runtime.android_conversion_contract import parameter_contract


def project(root, width=5, regression=False):
    root.mkdir()
    for name in ['federated_task/local_training', 'federated_task/conf', 'model_release', '.fedops-studio']:
        (root / name).mkdir(parents=True, exist_ok=True)
    for name in ['federated_task/__init__.py', 'federated_task/local_training/__init__.py']:
        (root / name).write_text('')
    model_code = f'''import torch
def build_model(config):
    return torch.nn.Sequential(torch.nn.Linear({width}, 7), torch.nn.ReLU(), torch.nn.Linear(7, 2))
'''
    (root / 'federated_task/local_training/model.py').write_text(model_code)
    data = f'''import torch
from torch.utils.data import TensorDataset, DataLoader, random_split
def describe_input_features():
    return {{'features':[{{'name':'features','shape':[{width}],'dtype':'float32','axes':['feature']}}],
            'label':{{'name':'target','dtype':{'"float32"' if regression else '"int64"'},{'"shape":[2]' if regression else '"classes":[0,1]'}}}}}
def build_smoke_loaders(sample_count, batch_size, seed):
    x = torch.arange(sample_count * {width}, dtype=torch.float32).reshape(sample_count, {width}) / 100
    y = {'torch.zeros(sample_count, 2)' if regression else 'torch.arange(sample_count) % 2'}
    loader = DataLoader(TensorDataset(x, y), batch_size=batch_size)
    return loader, loader
def build_contract_probe(batch_size):
    return torch.zeros(batch_size, {width})
def load_partition(data, seed):
    test_size = int(len(data) * 0.2)
    generator = torch.Generator().manual_seed(seed)
    train, test = random_split(data, [len(data) - test_size, test_size], generator=generator)
    return DataLoader(train, shuffle=True), test
'''
    (root / 'federated_task/local_training/data_preparation.py').write_text(data)
    training = '''import torch
import math
from torch import nn
def train_model(model, loader, learning_rate):
    optimizer = torch.optim.Adam(model.parameters(), lr=learning_rate)
    loss = nn.LOSS()
    raise AssertionError('Training must never be invoked by graph export tests')
'''.replace('LOSS', 'MSELoss' if regression else 'CrossEntropyLoss')
    if regression:
        from studio_runtime.evaluation_contract import PATTERN
        training += PATTERN.replace("'source-target-shape'", '-1, 2').replace("'source-absolute-tolerance'", '1.0').replace("'source-relative-tolerance'", '0.1')
    (root / 'federated_task/local_training/training.py').write_text(training)
    (root / 'federated_task/conf/config.yaml').write_text(yaml.safe_dump({'model': {}, 'random_seed': 42, 'local_training': {'learning_rate': .001, 'epochs': 1, 'batch_size': 4}, 'dataset': {'validation_split': .1}}))
    (root / 'uv.lock').write_text('isolated fixture lock')
    (root / '.fedops-studio/task-binding.json').write_text(json.dumps({'schemaVersion': 1, 'taskId': 'a'*24, 'workspaceRole': 'owner', 'runtimeContract': {'name': 'federated-task-v3'}}))
    (root / '.fedops-studio/baseline.json').write_text(json.dumps({'baseline': {'release_version': '0.19.1'}}))
    model = torch.nn.Sequential(torch.nn.Linear(width, 7), torch.nn.ReLU(), torch.nn.Linear(7, 2))
    checkpoint = root / 'model_release/model.safetensors'
    save_file(model.state_dict(), str(checkpoint))
    manifest = {'framework': 'pytorch', 'status': 'ready', 'format': 'safetensors', 'sha256': graph.sha(checkpoint), 'size': checkpoint.stat().st_size, 'parameterSignature': parameter_contract(model)['signature']}
    (root / 'model_release/manifest.json').write_text(json.dumps(manifest))
    return root


@pytest.mark.parametrize('width,regression', [(5, False), (9, False), (3, True)])
def test_automatic_real_graph_and_immutable_archive(tmp_path, width, regression):
    root = project(tmp_path / 'generic', width, regression)
    protected = {n: p.read_bytes() for p in task._source_files(root) if (n := p.relative_to(root).as_posix()) != 'model_release/manifest.json'}
    assert graph.export_graph(root)['status'] == 'GRAPH_ATTESTED'
    proof = graph.inspect_graph(root)['declaration']
    assert proof['input']['shape'] == [width]
    assert proof['output']['shape'] == [2]
    assert all((root / n).read_bytes() == raw for n, raw in protected.items())
    report = {'mode': 'release', 'ok': True, 'checkerVersion': 'fixture', 'sourceFingerprint': task.source_fingerprint(root), 'parameterSignatureFingerprint': proof['parameterSignatureFingerprint']}
    task._persist_readiness(root, 'release', json.dumps(report))
    archived = task.build_release_archive(root, 'b'*24, tmp_path / 'candidate.zip')
    assert archived['manifest']['modelRelease']['modelGraphDeclaration'] == proof
    with zipfile.ZipFile(archived['path']) as archive:
        published_descriptor = json.loads(archive.read('model_release/manifest.json'))
        assert published_descriptor['modelGraphDeclaration'] == proof
        assert archive.read(proof['declarationPath']) == (root / proof['declarationPath']).read_bytes()
        # Same bytes the Published-source diagnostic consumes, not a second export.
        from studio_runtime.android_source import model_export_diagnostic
        diagnostic = model_export_diagnostic(root, archived['manifest']['files'])
        assert diagnostic is None if not regression else diagnostic['classification'] == 'MODEL_EXPORT_UNSUPPORTED'
    assert graph.export_graph(root)['declaration'] == proof


@pytest.mark.parametrize('name', ['federated_task/task-execution.json', 'federated_task/conversion-probes.npz', 'federated_task/local_training/model.py', 'model_release/model.safetensors'])
def test_stale_missing_and_changed_graph_rejected(tmp_path, name):
    root = project(tmp_path / 'generic')
    graph.export_graph(root)
    (root / name).write_bytes(b'tampered')
    with pytest.raises((ValueError, OSError)):
        graph.inspect_graph(root)


def test_python_only_unsupported_never_blocks_main_release(tmp_path):
    root = project(tmp_path / 'generic')
    p = root / 'federated_task/local_training/training.py'
    p.write_text(p.read_text().replace('Adam(', 'SGD('))
    before = task.source_fingerprint(root)
    assert graph.export_graph(root)['status'] == 'UNSUPPORTED'
    assert task.source_fingerprint(root) == before
    assert graph.inspect_graph(root)['status'] == 'UNSUPPORTED'
    report = {'mode': 'release', 'ok': True, 'checkerVersion': 'fixture', 'sourceFingerprint': before, 'parameterSignatureFingerprint': json.loads((root / 'model_release/manifest.json').read_text())['parameterSignature']['fingerprint']}
    task._persist_readiness(root, 'release', json.dumps(report))
    assert 'modelGraphDeclaration' not in task.build_release_archive(root, 'b'*24, tmp_path / 'python.zip')['manifest']['modelRelease']


def test_external_edit_during_export_never_installs_graph(tmp_path):
    root = project(tmp_path / 'generic')
    from studio_runtime.owner_source_export import export_owner_source
    def changed(stage, **kwargs):
        result = export_owner_source(stage, **kwargs)
        (root / 'uv.lock').write_text('concurrent change')
        return result
    with patch('studio_runtime.owner_source_export.export_owner_source', changed):
        with pytest.raises(ValueError, match='RELEASE_GRAPH_SOURCE_CHANGED'):
            graph.export_graph(root)
    assert 'modelGraphDeclaration' not in json.loads((root / 'model_release/manifest.json').read_text())


def test_local_train_run_wraps_original_command_in_selected_environment(tmp_path, monkeypatch):
    root = project(tmp_path / 'generic')
    monkeypatch.setattr(task, 'validate_task_contract', lambda _: ({'schema-version': 3, 'runtime-module': 'federated_task.main'}, []))
    calls = []
    def command(project_root, owner, argv, env_id):
        calls.append(argv)
        return argv, {}, {'environmentId': 'selected'}
    monkeypatch.setattr(task, 'uv_run_command', command)
    monkeypatch.setattr(task.RUN_MANAGER, 'start_command', lambda **kw: kw)
    run = task.task_action_run(root, 'local:generic', 'local-train', data_path='/user-data')
    assert calls[-1] == ['python', '-m', 'studio_runtime.release_graph', '--project', str(root), '--after-command', '-m', 'federated_task.main', 'local-train', '--data-root', '/user-data']
    assert run['kind'] == 'local-train' and run['environment_id'] == 'selected'


def test_failed_main_command_never_exports_or_changes_exit_code(monkeypatch):
    from types import SimpleNamespace
    monkeypatch.setattr(graph.sys, 'argv', ['release-graph', '--project', '/unused', '--after-command', '-m', 'federated_task.main'])
    monkeypatch.setattr(graph.subprocess, 'run', lambda *a, **kw: SimpleNamespace(returncode=7))
    monkeypatch.setattr(graph, 'export_graph', lambda *a: pytest.fail('Failed training must not export'))
    with pytest.raises(SystemExit) as stopped:
        graph.main()
    assert stopped.value.code == 7


def test_graph_missing_is_rejected_and_manual_json_is_not_required(tmp_path):
    root = project(tmp_path / 'generic')
    # A stale hand-authored legacy receipt must not become an input requirement.
    (root / 'federated_task/source-authoring.json').write_text('{"obsolete":true}')
    assert graph.export_graph(root)['status'] == 'GRAPH_ATTESTED'
    (root / 'federated_task/task-execution.json').unlink()
    with pytest.raises(ValueError):
        graph.inspect_graph(root)


def test_actual_output_must_match_declared_target(tmp_path):
    root = project(tmp_path / 'generic')
    p = root / 'federated_task/local_training/data_preparation.py'
    p.write_text(p.read_text().replace('"classes":[0,1]', '"classes":[0,1,2]').replace("'classes':[0,1]", "'classes':[0,1,2]"))
    before = task.source_fingerprint(root)
    assert graph.export_graph(root)['status'] == 'UNSUPPORTED'
    assert task.source_fingerprint(root) == before


def test_legacy_generated_declaration_is_archived_before_replacement(tmp_path):
    root = project(tmp_path / 'generic')
    assert graph.export_graph(root)['status'] == 'GRAPH_ATTESTED'
    legacy = root / 'federated_task/android-conversion.json'
    current = root / 'federated_task/task-execution.json'
    legacy.write_bytes(current.read_bytes())
    current.unlink()
    assert graph.export_graph(root)['status'] == 'GRAPH_ATTESTED'
    assert not legacy.exists()
    assert list((root / '.fedops-studio/android-contract-history').glob('*.json'))


@pytest.mark.parametrize('width,regression', [(5,False),(9,False),(3,True)])
def test_main_source_zip_does_not_require_inline_modelversion(tmp_path,width,regression):
    root=project(tmp_path/'generic',width,regression)
    proof=graph.export_graph(root)['declaration']
    model_id='b'*24
    expected={'modelVersionId':model_id,'checkpointSha256':proof['checkpointSha256'],
              'parameterSignatureFingerprint':proof['parameterSignatureFingerprint']}
    (root/'release-manifest.json').write_text(json.dumps({'modelVersionId':model_id}))
    checkpoint=root/'model_release/model.safetensors'
    exact=checkpoint.read_bytes();checkpoint.unlink()
    with pytest.raises(ValueError,match='CHECKPOINT_MISSING'):graph.inspect_graph(root)
    state=graph.inspect_graph(root,expected_model=expected)
    assert state['checkpointVerification']=='BOUND_MODEL_DOWNLOAD_REQUIRED'
    for field in expected:
        with pytest.raises(ValueError,match='MODEL_'):
            graph.inspect_graph(root,expected_model={**expected,field:'0'*len(expected[field])})
    checkpoint.write_bytes(b'wrong downloaded model')
    with pytest.raises(ValueError,match='MODEL_MISMATCH'):graph.inspect_graph(root,expected_model=expected)
    checkpoint.write_bytes(exact)
    assert graph.inspect_graph(root,expected_model=expected)['checkpointVerification']=='SHA_VERIFIED'
