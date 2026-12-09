import mongoose from 'mongoose';
const schema=new mongoose.Schema({
  _id:{type:String,required:true,immutable:true},
  serverId:{type:String,required:true,immutable:true}, taskId:{type:mongoose.Schema.Types.ObjectId,required:true,immutable:true},
  accountId:{type:mongoose.Schema.Types.ObjectId,required:true,immutable:true}, installationId:{type:String,required:true,immutable:true},
  status:{type:String,enum:['registered','revoked'],required:true},
  registeredAt:{type:Date,required:true},lastSeenAt:{type:Date,required:true},
  androidApi:{type:Number,required:true},abis:{type:[String],required:true},runtimeCapabilities:{type:[String],required:true},
  installedArtifact:{type:mongoose.Schema.Types.Mixed,default:null},
},{strict:'throw',autoCreate:false,autoIndex:false});
export default mongoose.models.DeviceRegistration || mongoose.model('DeviceRegistration',schema);
