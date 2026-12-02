import base64,hashlib,hmac,json,os,sys,time,unittest
from datetime import datetime,timedelta,timezone
from types import SimpleNamespace as N
from unittest.mock import patch
sys.path.insert(0,'/source/services/server/fl_performance')
import participant_telemetry as t
from bson import ObjectId
class Collection:
 def __init__(self,record=None):self.record=record
 def find_one(self,*args,**kwargs):return self.record
 def update_one(self,key,update,upsert=False):
  new=self.record is None
  if new:self.record=update['$setOnInsert']
  return N(upserted_id='id' if new else None)
class TelemetryTests(unittest.TestCase):
 def setUp(self):
  self.env=patch.dict(os.environ,{'FEDOPS_TELEMETRY_SECRET':'unit-test-only-key'});self.env.start();self.addCleanup(self.env.stop)
  self.claims={'purpose':'python-participant-telemetry','version':1,'expiresAt':time.time()+60,'sessionId':'s1','actorId':'a'*24,'taskId':'b'*24,
    'runtimeKey':'task-key','runId':'run1','releaseId':'release1','clientId':'session:abc','targetGlobalModelVersion':2}
  self.db={'fl.participant_session':Collection({'sessionId':'s1'}),'fl.campaign_run':Collection({'status':'completed','endedAt':datetime.now(timezone.utc)}),
   **{v:Collection() for v in t.KINDS.values()}}
  self.data={'client_mac':'session:abc','gl_model_v':2,'test_loss':.5,'mae':.2,'metric_semantics':'regression'}
 def token(self):
  body=base64.urlsafe_b64encode(json.dumps(self.claims).encode()).decode().rstrip('=')
  sig=base64.urlsafe_b64encode(hmac.new(b'unit-test-only-key',body.encode(),hashlib.sha256).digest()).decode().rstrip('=')
  return body+'.'+sig
 def request(self):return N(headers={'authorization':'Bearer '+self.token(),'x-fedops-event-id':'c'*64})
 def accept(self):return t.accept(self.db,'task-key','test_result',self.data,self.request())
 def test_valid_tail_and_duplicate_do_not_mutate_campaign(self):
  self.assertTrue(self.accept()['tail']);self.assertTrue(self.accept()['duplicate'])
  self.assertEqual(self.db['fl.campaign_run'].record['status'],'completed')
 def test_changed_duplicate_is_rejected(self):
  self.accept();self.data['test_loss']=99
  with self.assertRaises(t.HTTPException) as error:self.accept()
  self.assertEqual(error.exception.detail['code'],'DUPLICATE_EVENT_PAYLOAD_MISMATCH')
 def test_expired_and_revoked_tail_rejected(self):
  self.db['fl.campaign_run'].record['endedAt']=datetime.now(timezone.utc)-timedelta(seconds=301)
  with self.assertRaises(t.HTTPException):self.accept()
  self.db['fl.participant_session'].record['revokedAt']=datetime.now(timezone.utc)
  with self.assertRaises(t.HTTPException):self.accept()
 def test_wrong_model_or_identity_rejected(self):
  self.data['gl_model_v']=3
  with self.assertRaises(t.HTTPException):self.accept()
 def test_mae_is_not_accepted_as_accuracy(self):
  self.data['test_accuracy']=.2
  with self.assertRaises(t.HTTPException) as error:self.accept()
  self.assertEqual(error.exception.detail['code'],'REGRESSION_ACCURACY_FORBIDDEN')
if __name__=='__main__':unittest.main()
