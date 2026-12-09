// Adapter for existing ModelVersion mongoose model and AWS SDK v2 object storage.
// Server composition root supplies createObjectStorage() and configured BUCKET_NAME.
export function registryProviders({ModelVersion,s3,bucket}) {
 if(typeof bucket!=='string'||!bucket||!ModelVersion||!s3)throw Error('REGISTRY_PROVIDER_CONFIG');
 return Object.freeze({bucket,
  async findReadyGlobalModels(taskId,baseVersion){
   if(!/^[a-f0-9]{24}$/.test(taskId)||!Number.isSafeInteger(baseVersion)||baseVersion<=0)throw Error('REGISTRY_QUERY_SCOPE');
   return ModelVersion.find({taskId,globalModelVersion:baseVersion,status:'ready',role:'global'}).limit(2).lean().exec();
  },
  async openObject(requestBucket,key){
   if(requestBucket!==bucket)throw Error('REGISTRY_BUCKET_SCOPE');
   const request=s3.getObject({Bucket:bucket,Key:key});
   // Current object only: no assumption that historical bytes are immutable.
   return {body:request.createReadStream(),versionId:null};
  }
 });
}
