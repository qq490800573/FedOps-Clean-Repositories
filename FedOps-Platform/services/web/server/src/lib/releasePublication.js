import { randomUUID } from 'node:crypto';

// A durable per-task journal; no replica set or cross-document transaction required.
// A crashed worker's attempt is deliberately NOT automatically stolen.
export function makeReleasePublication({ Task, Release, Model, RegisteredModel,
  canManageTask, publishPolicy, now = () => new Date(), uuid = randomUUID }) {
  const fail = (message, status = 409) => { throw Object.assign(new Error(message), { status, statusCode: status }); };
  const won = r => r?.acknowledged !== false && (r?.matchedCount === 1 || r?.modifiedCount === 1);
  const write = async (model, filter, update, reason) => {
    if (!won(await model.updateOne(filter, update))) fail(reason);
  };
  const pointer = t => t.currentPublishedReleaseId || null;
  const readTask = async (taskId, user) => {
    const t = await Task.findById(taskId).select('+releasePublicationOp');
    if (!t) fail('Federated Task not found.', 404);
    if (!canManageTask(user, t)) fail('PYTHON_RELEASE_MANAGER_REQUIRED', 403);
    return t;
  };
  const readRelease = (taskId, releaseId) => Release.findOne({ taskId, releaseId });
  const ownerGuard = t => ({ ownerId: t.ownerId ?? null, 'user._id': t.user?._id ?? null });
  const scope = (taskId, op) => ({ _id: taskId, 'releasePublicationOp.id': op.id, 'releasePublicationOp.attemptId': op.attemptId });
  const sameTime = (a,b) => a && b && new Date(a).getTime() === new Date(b).getTime();
  const readOwned = async (taskId, user, op) => {
    const t = await readTask(taskId,user), j=t.releasePublicationOp;
    if (j?.id!==op.id || j.attemptId!==op.attemptId) fail('RELEASE_PUBLICATION_ATTEMPT_CHANGED');
    return t;
  };
  const releaseFilter = r => ({ _id:r._id, taskId:r.taskId, releaseId:r.releaseId });
  const claim = async ({taskId, releaseId, user, body, kind}) => {
    const t = await readTask(taskId,user), previous=pointer(t), existing=t.releasePublicationOp;
    const expected=body.expectedCurrentPublishedReleaseId;
    if (existing) {
      if (existing.kind!==kind || existing.releaseId!==releaseId || existing.attemptId) fail('RELEASE_PUBLICATION_IN_PROGRESS_OR_RECOVERY_REQUIRED');
      if (expected!==undefined && expected!==existing.previous && expected!==previous) fail('PUBLISH_POINTER_CHANGED');
      if (!['started','committed'].includes(existing.phase)) fail('RELEASE_PUBLICATION_JOURNAL_INVALID');
      const attemptId=uuid();
      await write(Task,{_id:taskId,...ownerGuard(t),currentPublishedReleaseId:previous,'releasePublicationOp.id':existing.id,'releasePublicationOp.attemptId':null},
        {$set:{'releasePublicationOp.attemptId':attemptId}},'RELEASE_PUBLICATION_IN_PROGRESS_OR_RECOVERY_REQUIRED');
      return {op:{...existing,attemptId}};
    }
    const r=await readRelease(taskId,releaseId);
    if (!r) fail('Task Release not found.',404);
    if (kind==='publish') {
      const policy=publishPolicy(t,body);
      if (!policy.allowed) fail(policy.message);
      if (previous===releaseId && t.registryStatus==='published' && r.status==='published' && !r.withdrawnAt && !r.publicationPreparedBy && r.publishedAt) return {done:r};
      if (expected!==undefined && expected!==previous) fail('PUBLISH_POINTER_CHANGED');
      if (r.status!=='ready' || r.withdrawnAt || r.publicationPreparedBy || r.publishedAt) fail('Only a Ready Task Release can be published.');
      if (r.extensionKey && r.parentReleaseId!==previous) fail('EXTENDED_RELEASE_PARENT_CHANGED');
      if (previous) {
        const old=await readRelease(taskId,previous);
        if (t.registryStatus!=='published' || !old || old.status!=='published' || old.withdrawnAt || old.publicationPreparedBy) fail('CURRENT_PUBLISHED_STATE_CONFLICT');
      } else if (t.registryStatus==='published') fail('CURRENT_PUBLISHED_STATE_CONFLICT');
    } else {
      if (r.withdrawnAt && previous!==releaseId) return {done:r};
      if (r.withdrawnAt) fail('CURRENT_WITHDRAWN_STATE_REQUIRES_REPAIR');
      if (!['ready','published','deprecated'].includes(r.status) || r.publicationPreparedBy) fail('RELEASE_WITHDRAW_STATE_INVALID');
    }
    const op={id:uuid(),attemptId:uuid(),kind,releaseId,previous,phase:'started',actorId:String(user._id),createdAt:now(),makePublic:body.makePublic===true};
    await write(Task,{_id:taskId,...ownerGuard(t),currentPublishedReleaseId:previous,registryStatus:t.registryStatus??null,visibility:t.visibility??null,releasePublicationOp:null},
      {$set:{releasePublicationOp:op}},'PUBLISH_POINTER_CHANGED_OR_OPERATION_BUSY');
    return {op};
  };
  const finish = async (taskId,user,op) => {
    let t=await readOwned(taskId,user,op), j=t.releasePublicationOp;
    let r=await readRelease(taskId,op.releaseId);
    if (!r) fail('RELEASE_PUBLICATION_TARGET_MISSING');
    if (j.phase==='started') {
      if (pointer(t)!==op.previous) fail('PUBLISH_POINTER_CHANGED');
      if (op.kind==='publish') {
        if (r.extensionKey && r.parentReleaseId!==op.previous) fail('EXTENDED_RELEASE_PARENT_CHANGED');
        // Prepare target status, but without publishedAt it is not historical/public Android material.
        if (r.status==='ready' && !r.withdrawnAt && !r.publicationPreparedBy && !r.publishedAt) {
          await write(Release,{...releaseFilter(r),status:'ready',withdrawnAt:null,publicationPreparedBy:null,publishedAt:null},
            {$set:{status:'published',publicationPreparedBy:op.id}},'RELEASE_PREPARE_CONFLICT');
        } else if (!(r.status==='published' && r.publicationPreparedBy===op.id && !r.publishedAt && !r.withdrawnAt)) fail('RELEASE_PREPARE_CONFLICT');
        t=await readOwned(taskId,user,op);
        if (pointer(t)!==op.previous) fail('PUBLISH_POINTER_CHANGED');
        const policy=publishPolicy(t,{makePublic:op.makePublic});
        if (!policy.allowed) fail(policy.message);
        const committedAt=now(), set={registryStatus:'published',visibility:policy.visibility,currentPublishedReleaseId:op.releaseId,publishedAt:committedAt,'releasePublicationOp.phase':'committed','releasePublicationOp.committedAt':committedAt,'releasePublicationOp.committedBy':String(user._id)};
        if (r.readme) set.cardMarkdown=r.readme;
        const c=r.catalog||r.readiness?.registryCatalog;
        if (c?.primaryModel?.displayName) set.primaryModel={...(t.primaryModel?.toObject?.()||t.primaryModel||{}),displayName:c.primaryModel.displayName,workingName:t.primaryModel?.workingName||c.primaryModel.displayName,framework:c.primaryModel.framework||null,format:c.primaryModel.format||null,parameterSignatureFingerprint:c.primaryModel.parameterSignatureFingerprint||null};
        await write(Task,{...scope(taskId,op),...ownerGuard(t),currentPublishedReleaseId:op.previous,visibility:t.visibility??null,'releasePublicationOp.phase':'started'},{$set:set},'PUBLISH_POINTER_CHANGED');
      } else {
        // Explicit withdrawal is intentionally fail-closed from the first durable revocation write.
        if (!r.withdrawnAt) await write(Release,{...releaseFilter(r),status:r.status,withdrawnAt:null,publicationPreparedBy:null},{$set:{withdrawnAt:op.createdAt,...(r.status==='published'?{status:'deprecated'}:{})}},'RELEASE_WITHDRAW_CONFLICT');
        else if (!sameTime(r.withdrawnAt,op.createdAt)) fail('RELEASE_WITHDRAW_CONFLICT');
        t=await readOwned(taskId,user,op);
        const set={'releasePublicationOp.phase':'committed','releasePublicationOp.committedAt':now()};
        const u={$set:set};
        if (op.previous===op.releaseId) {set.registryStatus='withdrawn';u.$unset={currentPublishedReleaseId:1,publishedAt:1};}
        await write(Task,{...scope(taskId,op),...ownerGuard(t),currentPublishedReleaseId:op.previous,'releasePublicationOp.phase':'started'},u,'WITHDRAW_POINTER_CHANGED');
      }
      t=await readOwned(taskId,user,op); j=t.releasePublicationOp;
    }
    if (j.phase!=='committed' || !j.committedAt) fail('RELEASE_PUBLICATION_JOURNAL_INVALID');
    if (op.kind==='publish') {
      if (pointer(t)!==op.releaseId || t.registryStatus!=='published' || !j.committedBy) fail('PUBLISH_POINTER_CHANGED');
      r=await readRelease(taskId,op.releaseId);
      if (!r || r.status!=='published' || r.withdrawnAt) fail('RELEASE_PROJECTION_CONFLICT');
      // The previous release cannot be republished: old readers may retry if they raced this projection.
      if (op.previous && op.previous!==op.releaseId) {
        const old=await readRelease(taskId,op.previous);
        if (!old || !['published','deprecated'].includes(old.status) || old.withdrawnAt) fail('RELEASE_PREVIOUS_PROJECTION_CONFLICT');
        if (old.status==='published') await write(Release,{...releaseFilter(old),status:'published',withdrawnAt:null},{$set:{status:'deprecated'}},'RELEASE_PREVIOUS_PROJECTION_CONFLICT');
      }
      if (r.publicationPreparedBy===op.id && !r.publishedAt) {
        await write(Release,{...releaseFilter(r),status:'published',publicationPreparedBy:op.id,publishedAt:null,withdrawnAt:null},{$set:{publishedAt:j.committedAt,publishedBy:j.committedBy},$unset:{publicationPreparedBy:1}},'RELEASE_PROJECTION_CONFLICT');
      } else if (r.publicationPreparedBy || !sameTime(r.publishedAt,j.committedAt) || String(r.publishedBy)!==j.committedBy) fail('RELEASE_PROJECTION_CONFLICT');
      const catalog=r.catalog||r.readiness?.registryCatalog;
      if (catalog?.primaryModel?.displayName) {
        const model=await Model.findById(r.modelVersionId).lean();
        if (model?.registeredModelId) await RegisteredModel.updateOne({_id:model.registeredModelId,taskId:t._id},{$set:{name:catalog.primaryModel.displayName}});
      }
    } else if (pointer(t)!==(op.previous===op.releaseId?null:op.previous)) fail('WITHDRAW_POINTER_CHANGED');
    r=await readRelease(taskId,op.releaseId);
    if (!r || (op.kind==='publish'?r.status!=='published'||r.publicationPreparedBy||!r.publishedAt:r.withdrawnAt==null)) fail('RELEASE_FINAL_READBACK_FAILED');
    await write(Task,{...scope(taskId,op),'releasePublicationOp.phase':'committed',currentPublishedReleaseId:op.kind==='publish'?op.releaseId:(op.previous===op.releaseId?null:op.previous)},{$unset:{releasePublicationOp:1}},'RELEASE_PUBLICATION_FINISH_CONFLICT');
    return r;
  };
  const execute=async ({taskId,releaseId,user,body={},kind}) => {
    const {op,done}=await claim({taskId,releaseId,user,body,kind});
    if (done) return done;
    try {return await finish(taskId,user,op);}
    finally {
      // A normal rejected request can be retried. A crash before this write leaves
      // an attempt token; only a separately verified recovery procedure may clear it.
      await Task.updateOne(scope(taskId,op),{$unset:{'releasePublicationOp.attemptId':1}});
    }
  };
  return {publish:args=>execute({...args,kind:'publish'}),withdraw:args=>execute({...args,kind:'withdraw'})};
}
