import mongoose, { Schema } from 'mongoose';

const schema = new Schema({
  allocationId: { type: String, required: true, unique: true },
  taskId: { type: Schema.Types.ObjectId, required: true, index: true },
  runtimeKey: { type: String, required: true },
  runtimeKind: { type: String, enum: ['python', 'android-device'], required: true },
  contractVersion: String,
  releaseId: { type: String, required: true },
  modelVersionId: { type: Schema.Types.ObjectId, required: true },
  bundleSha256: String,
  checkpointSha256: String,
  parameterSignatureFingerprint: String,
  deploymentName: String,
  deploymentUid: String,
  state: { type: String, enum: ['preparing', 'ready', 'stopped', 'revoked', 'failed'], default: 'preparing' },
  expiresAt: { type: Date, required: true },
  lastControllerEvidence: Schema.Types.Mixed,
}, { timestamps: true });
schema.index({ taskId: 1, createdAt: -1 });
export default mongoose.model('RuntimeAllocation', schema, 'fl.runtime_allocation');
