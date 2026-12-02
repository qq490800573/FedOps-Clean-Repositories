import test from 'node:test';import assert from 'node:assert/strict';import http from 'node:http';import fs from 'node:fs';import os from 'node:os';import path from 'node:path';import crypto from 'node:crypto';
import {putRegistryFile,downloadRegistryFile} from '../src/integrations/registryApi.js';
test('Artifact credentials/checksum and missing/auth are exact; Python transport unchanged',async()=>{
 const token='fixture-only-token-'.repeat(3),bytes=Buffer.from('immutable fixture'),sha=crypto.createHash('sha256').update(bytes).digest('hex');let seen=[];
 const server=http.createServer((req,res)=>{seen.push({url:req.url,token:req.headers['x-fedops-artifact-token']});if(req.url.includes('/platform-artifacts/')&&req.headers['x-fedops-artifact-token']!==token){res.writeHead(401).end();return;}if(req.url.endsWith('/missing')){res.writeHead(404).end();return;}if(req.url.endsWith('/redirect')){res.writeHead(302,{location:'/leak'}).end();return;}if(req.method==='PUT'){assert.equal(req.headers['x-artifact-sha256'],sha);let body=[];req.on('data',x=>body.push(x));req.on('end',()=>{assert.deepEqual(Buffer.concat(body),bytes);res.end('{}')});return;}res.end(bytes);});
 await new Promise(r=>server.listen(0,'127.0.0.1',r));const dir=fs.mkdtempSync(path.join(os.tmpdir(),'h10-registry-'));process.env.REGISTRY_API_BASE_URL='http://127.0.0.1:'+server.address().port;process.env.PLATFORM_ARTIFACT_REGISTRY_TOKEN=token;const filePath=path.join(dir,'source');fs.writeFileSync(filePath,bytes);let counter=0;const get=(namespace,fileName)=>downloadRegistryFile({namespace,taskId:'t',fileName,destination:path.join(dir,'read'+counter++)});
 try{
 await putRegistryFile({namespace:'platform-artifacts',taskId:'t',fileName:'f',filePath,artifactSha256:sha});await get('platform-artifacts','f');assert.deepEqual(fs.readFileSync(path.join(dir,'read0')),bytes);
 await assert.rejects(get('platform-artifacts','missing'),e=>e.isRegistryApiError&&e.response.statusCode===404);
 process.env.PLATFORM_ARTIFACT_REGISTRY_TOKEN='wrong'.repeat(10);await assert.rejects(get('platform-artifacts','f'),e=>e.isRegistryApiError&&e.response.statusCode===401);
 delete process.env.PLATFORM_ARTIFACT_REGISTRY_TOKEN;await assert.rejects(get('platform-artifacts','f'),/ARTIFACT_REGISTRY_TOKEN_NOT_CONFIGURED/);
 await get('tasks','f');assert.equal(seen.at(-1).token,undefined);
 process.env.PLATFORM_ARTIFACT_REGISTRY_TOKEN=token;await get('platform-artifacts','redirect');assert.ok(!seen.some(x=>x.url==='/leak'));
 await assert.rejects(putRegistryFile({namespace:'platform-artifacts',taskId:'t',fileName:'f',filePath}),/ARTIFACT_SOURCE_CHECKSUM_REQUIRED/);
 }finally{await new Promise(r=>server.close(r));fs.rmSync(dir,{recursive:true,force:true});}
});
