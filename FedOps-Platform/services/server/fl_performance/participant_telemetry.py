"""Authenticated, idempotent observations, separate from training outcomes."""
import base64,hashlib,hmac,json,os,time,math,re
from datetime import datetime,timezone
from bson import ObjectId
from fastapi import HTTPException
from pymongo.errors import DuplicateKeyError

KINDS={'train_result':'fl-client_train_result_log','test_result':'fl-client_test_result_log',
       'client_time_result':'fl-client_time_result_log','client_system':'fl-client_basic_system_log'}
def capability(token,now=None):
    try:
        body,signature=token.split('.')
        secret=os.getenv('FEDOPS_TELEMETRY_SECRET','')
        expected=base64.urlsafe_b64encode(hmac.new(secret.encode(),body.encode(),hashlib.sha256).digest()).decode().rstrip('=')
        if not secret or not hmac.compare_digest(signature,expected):raise ValueError('signature')
        claims=json.loads(base64.urlsafe_b64decode(body+'='*(-len(body)%4)))
        if claims.get('purpose')!='python-participant-telemetry' or claims.get('version')!=1 or claims['expiresAt']<=(now or time.time()):raise ValueError('expiry')
        for key in ['sessionId','actorId','taskId','runtimeKey','runId','releaseId','clientId','targetGlobalModelVersion']:
            if not claims.get(key):raise ValueError(key)
        return claims
    except (ValueError,KeyError,TypeError):raise HTTPException(403,detail={'code':'INVALID_OR_EXPIRED_PARTICIPANT_CAPABILITY'})

def accept(db,task,kind,data,request):
    if kind not in KINDS:raise HTTPException(404,detail={'code':'UNKNOWN_OBSERVATION_KIND'})
    metadata={'fl_task_id','client_mac','client_name','gl_model_v','round','wandb_name','metric_semantics','cluster_id','clusterId'}
    for key,value in data.items():
        if key in metadata:continue
        if not re.fullmatch(r'(train_|val_|test_)?[a-zA-Z][a-zA-Z0-9_]{0,63}',key) or isinstance(value,bool) or not isinstance(value,(int,float)) or not math.isfinite(value):
            raise HTTPException(422,detail={'code':'TELEMETRY_NUMERIC_METRIC_REQUIRED','field':key})
    c=capability(request.headers.get('authorization','').removeprefix('Bearer '))
    if c['runtimeKey']!=task or data.get('client_mac')!=c['clientId'] or data.get('gl_model_v')!=c['targetGlobalModelVersion']:
        raise HTTPException(409,detail={'code':'TELEMETRY_IDENTITY_OR_MODEL_MISMATCH'})
    session=db['fl.participant_session'].find_one({'sessionId':c['sessionId'],'actorId':ObjectId(c['actorId']),
        'taskId':ObjectId(c['taskId']),'runId':c['runId'],'releaseId':c['releaseId'],'clientId':c['clientId']})
    if not session or session.get('revokedAt'):raise HTTPException(403,detail={'code':'SESSION_REVOKED'})
    run=db['fl.campaign_run'].find_one({'runId':c['runId'],'taskId':ObjectId(c['taskId']),'releaseId':c['releaseId'],
                                      'targetGlobalModelVersion':c['targetGlobalModelVersion']})
    if not run:raise HTTPException(409,detail={'code':'CAMPAIGN_BINDING_MISMATCH'})
    terminal=run['status'] in ['completed','stopped','failed']
    if terminal:
        ended=run.get('endedAt')
        if not ended or (datetime.now(timezone.utc)-ended.replace(tzinfo=timezone.utc)).total_seconds()>300:
            raise HTTPException(403,detail={'code':'TELEMETRY_TAIL_WINDOW_EXPIRED'})
    elif run['status'] not in ['starting','running','stopping','recovering']:
        raise HTTPException(409,detail={'code':'CAMPAIGN_NOT_ACCEPTING_OBSERVATIONS'})
    event=request.headers.get('x-fedops-event-id','')
    if len(event)!=64 or any(x not in '0123456789abcdef' for x in event):raise HTTPException(422,detail={'code':'EVENT_ID_REQUIRED'})
    if data.get('metric_semantics')=='regression' and any(k=='accuracy' or k.endswith('_accuracy') for k in data):
        raise HTTPException(422,detail={'code':'REGRESSION_ACCURACY_FORBIDDEN'})
    digest=hashlib.sha256(json.dumps(data,sort_keys=True,separators=(',',':'),allow_nan=False).encode()).hexdigest()
    collection=db[KINDS[kind]]
    key={'participantSessionId':c['sessionId'],'eventId':event}
    document={**data,'fl_task_id':task,**key,'payloadSha256':digest,'campaignRunId':c['runId'],
              'sourceReleaseId':c['releaseId'],'actorId':c['actorId'],'receivedAt':datetime.now(timezone.utc),'tail':terminal}
    try:result=collection.update_one(key,{'$setOnInsert':document},upsert=True)
    except DuplicateKeyError:result=None
    stored=collection.find_one(key,{'payloadSha256':1})
    if not stored or stored['payloadSha256']!=digest:raise HTTPException(409,detail={'code':'DUPLICATE_EVENT_PAYLOAD_MISMATCH'})
    return {'status':'accepted','duplicate':not bool(result and result.upserted_id),'eventId':event,'tail':terminal}

def install(app,db):
    from fastapi import Request
    # Request is resolved from module globals by FastAPI.
    globals()['Request']=Request
    for name in KINDS.values():
        db[name].create_index([('participantSessionId',1),('eventId',1)],unique=True,
            partialFilterExpression={'participantSessionId':{'$type':'string'},'eventId':{'$type':'string'}})
    @app.put('/client_perf/v2/{kind}/{task_id}')
    def observation(kind:str,task_id:str,data:dict,request:Request):return accept(db,task_id,kind,data,request)
