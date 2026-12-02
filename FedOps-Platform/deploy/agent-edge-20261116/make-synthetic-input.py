"""Create explicitly synthetic classification inputs from a verified immutable Source contract."""
import argparse, hashlib, json, math, pathlib, random
p=argparse.ArgumentParser();p.add_argument('--contract',required=True);p.add_argument('--expected-sha256',required=True);p.add_argument('--output',required=True);p.add_argument('--count',type=int,default=512);a=p.parse_args()
raw=pathlib.Path(a.contract).read_bytes();assert hashlib.sha256(raw).hexdigest()==a.expected_sha256,'Source contract SHA mismatch'
c=json.loads(raw);d=c['data'];inp=d['input'];target=d['target'];assert target['semantic']=='class-index','This diagnostic generator requires declared classification targets'
assert inp['dtype'] in ('uint8','float32');shape=inp['shape'];width=math.prod(shape);assert all(isinstance(x,int)and x>0 for x in shape)
assert 2<=a.count<=10000 and width*a.count<=16000000
rng=random.Random(20261116);classes=target['classes'];assert classes==list(range(len(classes)))
samples=[{'values':[rng.randrange(256)if inp['dtype']=='uint8'else rng.uniform(-1,1)for _ in range(width)],'target':i%len(classes)}for i in range(a.count)]
out={'schemaVersion':'1.0.0','dtype':inp['dtype'],'shape':shape,'samples':samples,'diagnostic':{'synthetic':True,'notPersonalData':True,'sourceContractSha256':a.expected_sha256,'purpose':'runtime-step-and-inference-smoke-not-model-accuracy'}}
if d.get('split',{}).get('policy')!='torch-random-split-v1':
 out['trainIndices']=list(range(a.count*3//4));out['evalIndices']=list(range(a.count*3//4,a.count))
path=pathlib.Path(a.output);assert not path.exists(),'Refuse overwriting existing dataset'
path.write_text(json.dumps(out,separators=(',',':')));print(json.dumps({'path':str(path),'samples':a.count,'sha256':hashlib.sha256(path.read_bytes()).hexdigest(),'size':path.stat().st_size,'synthetic':True}))
