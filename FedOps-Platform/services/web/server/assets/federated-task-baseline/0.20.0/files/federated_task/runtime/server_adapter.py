"""Main Flower engine with explicit success/failure, never finally=completed."""
import json,logging,os,time
import requests
from fedops.server.app import FLServer
from fedops.server import server_api,server_utils
from .execution_contract import normalize_metrics,validate

_NativeAPI=server_api.ServerAPI
class AllocationServerAPI(_NativeAPI):
    def _headers(self):
        from urllib.parse import urlsplit
        token=urlsplit(os.environ['FEDOPS_RELEASE_ARCHIVE_URL']).path.split('/')[-2]
        return {'X-FedOps-Runtime-Capability':token}
    def put_server_status(self,raw):
        data=json.loads(raw);data.update(Campaign_run_id=os.environ['FEDOPS_CAMPAIGN_RUN_ID'],
            Base_GL_Model_V=int(os.environ['FEDOPS_BASE_GLOBAL_MODEL_VERSION']),
            Target_GL_Model_V=int(os.environ['FEDOPS_TARGET_GLOBAL_MODEL_VERSION']))
        result=requests.put(f'{self.server_manager_url}/FLSe/FLSeUpdate/{self.task_id}',json=data,headers=self._headers(),timeout=10)
        result.raise_for_status()
    def put_fl_round_fin(self):
        result=requests.put(f'{self.server_manager_url}/FLSe/FLRoundFin/{self.task_id}',
            params={'FLSeReady':'false','campaign_run_id':os.environ['FEDOPS_CAMPAIGN_RUN_ID']},headers=self._headers(),timeout=10)
        result.raise_for_status()
server_api.ServerAPI=AllocationServerAPI

class ContractServer(FLServer):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.contract_regression = self.cfg.execution_contract.training_type == 'regression'

    def report_client_evaluation(self,server_round,summary):
        if self.contract_regression:
            summary=dict(summary);summary['gl_accuracy']=None
        return super().report_client_evaluation(server_round,summary)

    def start(self):
        started=time.time();api=server_api.ServerAPI(self.task_id)
        callback=os.environ['FEDOPS_RELEASE_ARCHIVE_URL'].rsplit('/archive',1)[0]+'/campaign-result'
        def report(payload):
            response=requests.post(callback,json={'runId':os.environ['FEDOPS_CAMPAIGN_RUN_ID'],**payload},timeout=30)
            response.raise_for_status()
        try:
            from pathlib import Path
            import torch,hashlib
            s3=server_utils.aws_session().client('s3',**server_utils.s3_options())
            bucket=os.environ['BUCKET_NAME'];run_id=os.environ['FEDOPS_CAMPAIGN_RUN_ID']
            base=int(os.environ.get('FEDOPS_BASE_GLOBAL_MODEL_VERSION','0'))
            self.next_model=self.init_model;self.next_model_name=self.init_model_name;self.server.last_gl_model_v=base
            if base:
                key=os.environ['FEDOPS_BASE_MODEL_KEY'];blob=s3.get_object(Bucket=bucket,Key=key)['Body'].read()
                if hashlib.sha256(blob).hexdigest()!=os.environ['FEDOPS_BASE_MODEL_SHA256']:raise ValueError('BASE_CHECKPOINT_IDENTITY_MISMATCH')
                import io
                self.next_model.load_state_dict(torch.load(io.BytesIO(blob),map_location='cpu',weights_only=True),strict=True)
            self.server.gl_model_v=base+1
            expected=int(os.environ.get('FEDOPS_TARGET_GLOBAL_MODEL_VERSION',self.server.gl_model_v))
            if self.server.gl_model_v!=expected:raise ValueError('GLOBAL_MODEL_LINEAGE_MISMATCH')
            api.put_server_status(json.dumps({'FLSeReady':True,'GL_Model_V':expected,'FLServer_start':str(time.time())}))
            name=self.init_gl_model_registration(self.next_model,self.next_model_name)
            file=f'{name}_gl_model_V{expected}.pth'
            storage_prefix=self.task_id+'/runs/'+run_id
            server_utils.upload_model_to_bucket(storage_prefix,file)
            # Verify object existence after the native upload before successful completion.
            raw=Path(file).read_bytes()
            # Main's native upload uses the task prefix and the same basename.
            actual=s3.get_object(Bucket=bucket,Key=storage_prefix+'/'+file)['Body'].read()
            if hashlib.sha256(actual).digest()!=hashlib.sha256(raw).digest():raise ValueError('GLOBAL_MODEL_UPLOAD_IDENTITY_MISMATCH')
            from fedops.client.parameter_contract import parameter_signature
            signature=parameter_signature(self.next_model,self.model_type)['fingerprint']
            manifest=json.loads(Path('model_release/manifest.json').read_text())
            if signature!=manifest['parameterSignature']['fingerprint']:raise ValueError('GLOBAL_MODEL_PARAMETER_ABI_MISMATCH')
            report({'status':'completed','artifactKey':storage_prefix+'/'+file,'sha256':hashlib.sha256(raw).hexdigest(),
                    'parameterSignatureFingerprint':signature})
            try:api.put_server_time_result(json.dumps({'fl_task_id':self.task_id,'server_operation_time':time.time()-started,'gl_model_v':expected}))
            except Exception:logging.warning('Server performance observation failed after model upload')
            try:api.put_fl_round_fin()
            except Exception:logging.warning('Model committed; Manager completion observation unavailable')
        except Exception as error:
            logging.exception('Campaign failed; completion not reported')
            try:report({'status':'failed','error':type(error).__name__})
            except Exception:logging.warning('Failure observation unavailable; Campaign not marked completed')
            api.put_server_status(json.dumps({'FLSeReady':False,'Campaign_status':'failed'}))
            raise
