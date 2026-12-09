"""Bounded client-network gRPC observation; no Join, training, or business retry."""
import json
import os
import subprocess
import time
from urllib.parse import urlsplit
from .environments import uv_run_command

PROBE_SECONDS = 5
OBSERVATION_SECONDS = 30
GRPC_PROBE_PROGRAM = r"""
import json,sys,time
started=time.monotonic()
try:
 import grpc
 target=sys.argv[1];seconds=float(sys.argv[2])
 channel=grpc.insecure_channel(target,options=[('grpc.enable_retries',0)])
 try:
  grpc.channel_ready_future(channel).result(timeout=seconds)
  remaining=max(.1,seconds-(time.monotonic()-started))
  try:
   channel.unary_unary('/flwr.proto.FlowerService/__fedops_transport_preflight__')(b'',timeout=remaining)
   raise RuntimeError('Unexpected probe response')
  except grpc.RpcError as error:
   if error.code()!=grpc.StatusCode.UNIMPLEMENTED:raise
  print(json.dumps({'state':'grpc-ready','stage':'grpc','error':None}))
 finally:channel.close()
except Exception as error:
 print(json.dumps({'state':'transport-unreachable','stage':'grpc','error':type(error).__name__+': '+str(error)[:300]}))
"""

def transport_identity(server):
    return [server.get(key) for key in ('aggregationServer','managerUrl','serviceName','serviceUid','nodePort')]

def current_transport(server, observation):
    try:
        return bool(isinstance(observation,dict) and observation.get('identity')==transport_identity(server)
                    and -2 <= time.time()-float(observation.get('checkedAtEpoch',0)) <= OBSERVATION_SECONDS)
    except (TypeError,ValueError):return False

def probe_transport(project_root,local_project_id,server,environment_id=None):
    result={'state':'transport-unreachable','stage':'publication','endpoint':server.get('aggregationServer'),
            'service':server.get('serviceName'),'serviceUid':server.get('serviceUid'),
            'nodePort':server.get('nodePort'),'timeoutSeconds':PROBE_SECONDS,
            'checkedAtEpoch':time.time(),'identity':transport_identity(server),'error':None}
    def reject(stage,message):
        result.update(stage=stage,error=message);return result
    try:
        if server.get('transportError'):
            return reject('publication',str(server['transportError'])[:300])
        target=str(server.get('aggregationServer') or '')
        parsed=urlsplit('//'+target)
        if not parsed.hostname or not parsed.port or parsed.username or parsed.password or parsed.path or parsed.query or parsed.fragment:
            return reject('publication','INVALID_AGGREGATION_ENDPOINT')
        if server.get('networkMode')=='native-k8s':
            if not server.get('serviceUid') or parsed.port!=server.get('nodePort'):
                return reject('service-identity','SERVICE_IDENTITY_UNAVAILABLE_OR_CHANGED')
            if server.get('endpointReady') is not True:
                return reject('endpoint','SERVICE_ENDPOINT_NOT_READY')
        if not server.get('applicationReady',server.get('ready')):
            return reject('application','FLOWER_SERVER_NOT_RUNNING')
        argv,environment,_=uv_run_command(project_root,local_project_id,
            ['python','-B','-c',GRPC_PROBE_PROGRAM,target,str(PROBE_SECONDS)],environment_id)
        observed=subprocess.run(argv,cwd=project_root,env={**os.environ,**environment},
            capture_output=True,text=True,timeout=PROBE_SECONDS+3,check=False)
        if observed.returncode!=0:
            return reject('python-environment','GRPC_PROBE_PROCESS_FAILED')
        payload=json.loads(observed.stdout.strip().splitlines()[-1])
        if not isinstance(payload,dict) or payload.get('state') not in ('grpc-ready','transport-unreachable'):
            return reject('grpc','INVALID_GRPC_PROBE_RESULT')
        result.update({key:payload.get(key) for key in ('state','stage','error')})
        return result
    except FileNotFoundError as error:
        return reject('python-environment',str(error)[:300])
    except (OSError,ValueError,IndexError,subprocess.TimeoutExpired) as error:
        return reject('grpc',type(error).__name__+': '+str(error)[:300])
