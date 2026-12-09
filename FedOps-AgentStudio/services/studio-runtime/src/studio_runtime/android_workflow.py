"""A journal of existing jobs/Release references, not a Release/Registry controller."""
from contextlib import contextmanager
import fcntl
import hashlib
import json
import os
from .owner_source_authoring import safe


def paths(project,scope):
    key=hashlib.sha256(json.dumps(scope,sort_keys=True,separators=(',',':')).encode()).hexdigest()
    root=safe(project,'.fedops-studio/android-workflows')
    return root/(key+'.json'),root/(key+'.lock')


def read(project,scope):
    path,_=paths(project,scope)
    if not path.exists():return None
    if path.is_symlink():raise ValueError('WORKFLOW_SYMLINK_REJECTED')
    value=json.loads(path.read_text())
    if value.get('scope')!=scope:raise ValueError('WORKFLOW_SCOPE_MISMATCH')
    return value


def save(project,state):
    path,_=paths(project,state['scope'])
    previous=read(project,state['scope'])
    if previous and previous['workflowId']!=state['workflowId']:
        import uuid
        name=str(uuid.UUID(previous['workflowId']))
        history=safe(project,'.fedops-studio/android-workflow-history/'+name+'.json')
        history.parent.mkdir(parents=True,exist_ok=True)
        if history.exists():raise ValueError('WORKFLOW_HISTORY_ALREADY_ARCHIVED')
        history.write_text(json.dumps(previous))
    state['version']=state.get('version',0)+1
    path.parent.mkdir(parents=True,exist_ok=True)
    temporary=path.with_suffix('.pending')
    with temporary.open('w') as stream:
        json.dump(state,stream);stream.flush();os.fsync(stream.fileno())
    temporary.replace(path)
    return state


@contextmanager
def lock(project,scope):
    _,path=paths(project,scope);path.parent.mkdir(parents=True,exist_ok=True)
    if path.is_symlink():raise ValueError('WORKFLOW_SYMLINK_REJECTED')
    with path.open('a') as stream:
        try:fcntl.flock(stream,fcntl.LOCK_EX|fcntl.LOCK_NB)
        except OSError:raise ValueError('WORKFLOW_BUSY') from None
        yield
