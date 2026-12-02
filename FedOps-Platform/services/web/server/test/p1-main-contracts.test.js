import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
const target=fileURLToPath(new URL('../../../../',import.meta.url));
const main=process.env.FEDOPS_MAIN_REFERENCE;
const files=(root)=>fs.readdirSync(root,{withFileTypes:true}).flatMap(entry=>entry.isDirectory()?files(path.join(root,entry.name)):[path.join(root,entry.name)]);

test('every Main baseline artifact including Python training and communication remains exact',t=>{
 if(!main){t.skip('read-only Main reference required');return;}
 const root=path.join(main,'services/web/server/assets/federated-task-baseline');let count=0;
 for(const file of files(root)){
  const relative=path.relative(main,file);assert.deepEqual(fs.readFileSync(path.join(target,relative)),fs.readFileSync(file),relative);count++;
 }
 assert.ok(count>0);
});

test('all Main Backend and Manager route methods and paths remain available',t=>{
 if(!main){t.skip('read-only Main reference required');return;}
 for(const [relative,pattern] of [
  ['services/web/server/src/api/serverControl/index.js',/serverControl\.(get|post|put|delete|patch)\(\s*['"]([^'"]+)['"]/g],
  ['services/server/server_manager/app.py',/@app\.(get|post|put|delete|patch)\(\s*['"]([^'"]+)['"]/g],
 ]){
  const routes=base=>new Set([...fs.readFileSync(path.join(base,relative),'utf8').matchAll(pattern)].map(match=>match[1]+' '+match[2]));
  const actual=routes(target);for(const route of routes(main))assert.ok(actual.has(route),relative+': '+route);
 }
});

test('Main Python discovery compatibility remains intact with Android discovery untouched',t=>{
 if(!main){t.skip('read-only Main reference required');return;}
 const relative='services/web/server/src/lib/taskClientCompatibility.js';
 assert.deepEqual(fs.readFileSync(path.join(target,relative)),fs.readFileSync(path.join(main,relative)));
});
