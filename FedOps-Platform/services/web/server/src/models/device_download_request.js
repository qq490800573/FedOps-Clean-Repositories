import mongoose from 'mongoose';
const schema = new mongoose.Schema({
 _id:{type:String,required:true}, taskId:{type:mongoose.Schema.Types.ObjectId,required:true,immutable:true},
 accountId:{type:mongoose.Schema.Types.ObjectId,required:true,immutable:true}, deviceId:{type:String,required:true,immutable:true},
 binding:{type:mongoose.Schema.Types.Mixed,required:true,immutable:true},
 status:{type:String,enum:['PENDING','APPROVING','AUTHORIZED','REJECTED','INSTALLED','REVOKED'],required:true},
 attempt:{type:Number,required:true},revision:{type:Number,required:true},
 compatibility:{type:mongoose.Schema.Types.Mixed,required:true}, expiresAt:{type:Date,required:true},
 grantId:String,grantExpiresAt:Date,approvalLeaseUntil:Date,reason:String,transfer:mongoose.Schema.Types.Mixed,installedVerification:mongoose.Schema.Types.Mixed,audit:{type:[mongoose.Schema.Types.Mixed],required:true}
},{strict:'throw',autoCreate:false,autoIndex:false,timestamps:true});
export default mongoose.models.DeviceDownloadRequest || mongoose.model('DeviceDownloadRequest',schema,'fl.device_download_request');
