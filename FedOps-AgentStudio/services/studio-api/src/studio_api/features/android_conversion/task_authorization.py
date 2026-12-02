"""Single Backend participant authority. Local role/username never grants rights."""
import re
from fastapi import HTTPException
from ...integrations.fedops_web import fedops_request, quote_segment
from .source_identity import session_authority

def task_developer(account,session,task_id):
    if not re.fullmatch('[a-f0-9]{24}',str(task_id)):raise PermissionError('TASK_IDENTITY_REQUIRED')
    context=fedops_request(session,'task-releases/tasks/'+quote_segment(task_id)+'/context')
    p=context.get('permissions',{}) if isinstance(context,dict) else {}
    if str(context.get('taskId'))!=task_id:raise PermissionError('TASK_IDENTITY_MISMATCH')
    if p.get('subjectUserId') is not None and p['subjectUserId']!=account.user_id:raise PermissionError('TASK_ACCOUNT_MISMATCH')
    authority=session_authority(session)
    if authority and p.get('serverId') is not None and p['serverId']!=authority['canonicalServerId']:raise PermissionError('TASK_SERVER_AUTHORITY_MISMATCH')
    if p.get('canManage') is not True:
        raise PermissionError('TASK_DEVELOPER_REQUIRED')
    if p.get('isOwner') is not True and p.get('isAdmin') is not True:
        raise PermissionError('TASK_DEVELOPER_REQUIRED')
    return context
