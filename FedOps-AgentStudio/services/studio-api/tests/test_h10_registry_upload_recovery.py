import base64,copy,hashlib
import pytest
from studio_api.features.android_conversion import source_registry as reg

def fixture(monkeypatch):
 data=b'exact immutable source';file={'path':'model.bin','size':len(data),'sha256':hashlib.sha256(data).hexdigest()};manifest={'artifactSetId':'source-'+'a'*64,'taskId':'b'*24,'modelVersionId':'c'*24,'schemaVersion':'1.2.0','files':[file],'provenance':{'source':{'releaseId':'release-current','sourceIdentityDigest':'d'*64},'snapshotDigest':'e'*64}}
 remote={'artifactSetId':manifest['artifactSetId'],'taskId':manifest['taskId'],'modelVersionId':manifest['modelVersionId'],'schemaVersion':'1.2.0','manifest':copy.deepcopy(manifest),'provenance':copy.deepcopy(manifest['provenance']),'manifestSha256':reg.digest(manifest),'status':'uploading','files':[file|{'fileId':base64.urlsafe_b64encode(file['path'].encode()).decode().rstrip('=')}]};calls=[];stored={}
 monkeypatch.setattr(reg,'session_projection',lambda *a:(manifest,{'model.bin':data}));monkeypatch.setattr(reg,'registry_capabilities',lambda *a:{'uploadInspectionV1':True})
 def http(session,path,**kw):
  calls.append((path,kw.get('method','GET')))
  if path.endswith('/verification'):return {'artifactSetId':manifest['artifactSetId'],'manifestSha256':reg.digest(manifest),'path':file['path'],'status':'present' if stored else 'missing',**({'size':file['size'],'sha256':file['sha256']}if stored else {})}
  if path.endswith('/verify'):remote['status']='ready';return remote
  return remote
 monkeypatch.setattr(reg,'registry_http',http)
 def upload(session,path,source,**kw):
  assert source.read_bytes()==data;assert kw['headers']['X-FedOps-SHA256']==file['sha256'];stored['model.bin']=data;calls.append((path,'PUT'));return file
 monkeypatch.setattr(reg,'upload_fedops_binary',upload)
 return manifest,remote,calls,stored

def test_same_uploading_transaction_is_resumed_without_recreation_then_repeat_is_read_only(monkeypatch):
 m,r,c,s=fixture(monkeypatch);result=reg._register_source(None,None,{},'project','run',m['provenance']['snapshotDigest'],m,{'model.bin':b'exact immutable source'})
 assert result['status']=='ready' and s and sum(method=='PUT'for _,method in c)==1
 assert not any(method=='POST' and not path.endswith('/verify')for path,method in c)
 c.clear();reg._register_source(None,None,{},'project','run',m['provenance']['snapshotDigest'],m,{'model.bin':b'exact immutable source'});assert all(method=='GET'for _,method in c)

@pytest.mark.parametrize('change',['release','source','snapshot','manifest'])
def test_different_identity_cannot_reuse_uploading_transaction(monkeypatch,change):
 m,r,c,s=fixture(monkeypatch)
 if change=='release':r['manifest']['provenance']['source']['releaseId']='other-release'
 elif change=='source':r['manifest']['provenance']['source']['sourceIdentityDigest']='0'*64
 elif change=='snapshot':r['provenance']['snapshotDigest']='0'*64
 else:r['manifestSha256']='0'*64
 with pytest.raises(reg.RegistryRecoveryError):reg._register_source(None,None,{},'project','run',m['provenance']['snapshotDigest'],m,{'model.bin':b'exact immutable source'})
 assert not s and all(method=='GET'for _,method in c)
