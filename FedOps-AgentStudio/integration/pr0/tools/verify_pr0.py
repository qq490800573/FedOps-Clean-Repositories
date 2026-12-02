#!/usr/bin/env python3
"""Read-only PR0 baseline/BOM/isolation checks. No app execution or deployment."""
import hashlib,json,subprocess,sys
from pathlib import Path
def digest(p):return hashlib.sha256(p.read_bytes()).hexdigest()
root=Path(__file__).resolve().parents[3]
docs=root/'integration/pr0'
bom=json.loads((docs/'INTEGRATION-BOM.json').read_text())
manifest=json.loads((docs/'SOURCE-MANIFEST.json').read_text())
env=json.loads((docs/'environment/isolation-plan.json').read_text())
errors=[]
for r in manifest['files']:
 p=root/r['path']
 if p.is_symlink() or not p.is_file() or digest(p)!=r['sha256']:errors.append('imported file mismatch: '+r['path'])
for label,r in bom['repositories'].items():
 p=Path(r['directory'])
 other=p/'integration/pr0/INTEGRATION-BOM.json'
 if not other.is_file() or other.read_bytes()!=(docs/'INTEGRATION-BOM.json').read_bytes():errors.append('BOM mismatch: '+label)
 q=subprocess.run(['git','-C',str(p),'cat-file','-t',r['baselineCommit']],capture_output=True,text=True)
 if q.returncode or q.stdout.strip()!='commit':errors.append('missing baseline commit: '+label)
 baseline=json.loads(subprocess.check_output(['git','-C',str(p),'show',r['baselineCommit']+':integration/pr0/SOURCE-MANIFEST.json'],text=True))
 if baseline!=json.loads((p/'integration/pr0/SOURCE-MANIFEST.json').read_text()):errors.append('baseline manifest changed: '+label)
if env['clusterName']!='fedops-maincompat' or env['context']!='kind-fedops-maincompat' or env['namespace']!='fedops-maincompat-int':errors.append('wrong isolated target')
proot=Path(bom['repositories']['platform']['directory']).resolve();sroot=Path(bom['repositories']['studio']['directory']).resolve()
if Path(env['hostStateRoot']).resolve()!=proot/'.local-state':errors.append('host state root escapes workspace')
if Path(env['secretRoot']).resolve()!=proot/'.local-secrets':errors.append('secret root escapes workspace')
if Path(env['studioWorkspace']).resolve()!=proot/'.local-state/studio-workspace':errors.append('Studio workspace escapes isolated state root')
for row in env['persistence']:
 if row['reuseExisting'] or not row['nodePath'].startswith('/var/local/fedops-maincompat/'):errors.append('unsafe persistence: '+row['component'])
for url in env['externalEndpoints'].values():
 if '.fedops-maincompat-int.svc.cluster.local:'not in url:errors.append('foreign endpoint')
if len({v['host'] for v in env['ports'].values()})!=len(env['ports']):errors.append('duplicate host ports')
for name in ['kind.config.template.json','platform.values.template.json','resource-inventory.json']:
 json.loads((docs/'environment'/name).read_text())
if errors:
 print(json.dumps({'staticChecks':'FAIL','errors':errors},indent=2));sys.exit(1)
print(json.dumps({'staticChecks':'PASS','importedFilesVerified':len(manifest['files']),'bomSha256':digest(docs/'INTEGRATION-BOM.json'),'deploymentReadiness':'BLOCKED_AS_DESIGNED','unresolved':env['deploymentBlockers'],'applicationTests':'NOT_RUN','runtimeVerification':'PENDING'},indent=2))
