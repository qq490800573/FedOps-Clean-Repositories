import test from 'node:test';import assert from 'node:assert/strict';
import Participant from '../src/models/task_participant.js';
import {canDevelopTask,canManageTask,taskPermissions} from '../src/lib/taskAccess.js';
const owner='a'.repeat(24),member='b'.repeat(24),tid='c'.repeat(24),task={_id:tid,ownerId:owner,visibility:'public',registryStatus:'published',currentPublishedReleaseId:'release-test'},user=_id=>({_id});
test('Owner publishes; scoped participant qualification never confers management',async()=>{
 const old=Participant.exists;try{
  Participant.exists=async q=>{assert.equal(String(q.taskId),tid);assert.equal(String(q.userId),member);assert.equal(q.status,'approved');assert.equal(q.reviewedBy.$type,'objectId');assert.equal(q.reviewedAt.$type,'date');return {_id:'f'.repeat(24)};};
  assert.equal(await canDevelopTask(user(owner),task),true);assert.equal(await canDevelopTask(user(member),task),true);assert.equal(canManageTask(user(member),task),false);
  const p=await taskPermissions(user(member),task,{status:'approved',reviewedBy:owner,reviewedAt:new Date()});assert.equal(p.canPublish,true);assert.equal(p.authorizationSource,'APPROVED_PARTICIPANT');assert.equal(p.canManage,false);
 }finally{Participant.exists=old;}
});
test('pending/rejected/revoked/left and ambiguous old approval never become publishers',async()=>{
 for(const status of ['requested','rejected','revoked','left','approved']){
  const p=await taskPermissions(user(member),task,{status});assert.equal(p.canPublish,false);assert.equal(p.canManage,false);
 }
 const old=Participant.exists;try{Participant.exists=async()=>false;assert.equal(await canDevelopTask(null,task),false);assert.equal(await canDevelopTask(user(member),task),false);}finally{Participant.exists=old;}
});

test('ambiguous open-policy legacy records are not promoted without explicit Owner audit origin',async()=>{const row={status:'approved',reviewedBy:owner,reviewedAt:new Date()};const open={...task,participationPolicy:'open'};assert.equal((await taskPermissions(user(member),open,row)).canPublish,false);assert.equal((await taskPermissions(user(member),open,{...row,approvalOrigin:'owner-review-v1'})).canPublish,true);});
