"""Explicit adapters for the immutable pinned Core, scoped to this Task process.

Only identity, metric labels and observation transport change; native Flower
training, parameter exchange and evaluation remain the Core implementation.
"""
import hashlib,json,logging,os
import requests
from .execution_contract import client_identity,normalize_metrics,validate

def install(config):
    contract=validate(config);regression=contract['training_type']=='regression'
    from fedops.client import client_api,client_utils,client_fl
    client_utils.get_mac_address=client_identity
    native_api=client_api.ClientServerAPI
    class SessionAPI(native_api):
        def _observation(self,kind,raw):
            data=json.loads(raw) if isinstance(raw,str) else dict(raw)
            data=normalize_metrics(data,regression)
            data.update(client_mac=client_identity(),metric_semantics=contract['training_type'])
            token=os.environ.get('FEDOPS_PARTICIPANT_CAPABILITY','')
            event=hashlib.sha256((os.environ.get('FEDOPS_PARTICIPANT_SESSION_ID','')+':'+kind+':'+str(data.get('round',0))+':'+str(data.get('gl_model_v',0))).encode()).hexdigest()
            try:
                response=requests.put(f'{self.client_performance_url}/client_perf/v2/{kind}/{self.task_id}',json=data,
                    headers={'Authorization':'Bearer '+token,'X-FedOps-Event-Id':event},timeout=5)
                # Observations never reverse an already successful FIT/Evaluate.
                result={'status':'Passed' if response.ok else 'Failed','httpStatus':response.status_code,'eventId':event,'kind':kind}
            except requests.RequestException as error:
                result={'status':'Failed','kind':kind,'eventId':event,'errorType':type(error).__name__}
            logging.info('FEDOPS_TELEMETRY %s',json.dumps(result))
            return result
        def put_train_result(self,raw):return self._observation('train_result',raw)
        def put_test_result(self,raw):return self._observation('test_result',raw)
        def put_client_time_result(self,raw):return self._observation('client_time_result',raw)
        def put_client_system(self,raw):return self._observation('client_system',raw)
    client_api.ClientServerAPI=SessionAPI
    native_client=client_fl.FLClient
    class ContractClient(native_client):
        def fit(self,*args,**kwargs):
            parameters,count,metrics=super().fit(*args,**kwargs)
            return parameters,count,normalize_metrics(metrics,regression)
        def evaluate(self,*args,**kwargs):
            loss,count,metrics=super().evaluate(*args,**kwargs)
            return loss,count,normalize_metrics(metrics,regression)
    client_fl.FLClient=ContractClient
    native_emit=client_fl.emit_runtime_event
    def emit(*args,**kwargs):
        if 'metrics' in kwargs:kwargs['metrics']=normalize_metrics(kwargs['metrics'],regression)
        return native_emit(*args,**kwargs)
    client_fl.emit_runtime_event=emit
