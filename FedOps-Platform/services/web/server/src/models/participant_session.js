import mongoose, { Schema } from 'mongoose';
const schema = new Schema({
  sessionId: { type: String, required: true, unique: true },
  actorId: { type: Schema.Types.ObjectId, required: true },
  taskId: { type: Schema.Types.ObjectId, required: true },
  runtimeKey: String, runId: String, releaseId: String, allocationId: String,
  runtimeInstanceId: String, clientId: String,
  clientRuntime: String, serverId: String, deviceId: String,
  modelVersionId: Schema.Types.ObjectId,
  checkpointSha256: String, bundleSha256: String, parameterSignatureFingerprint: String,
  expiresAt: Date, revokedAt: Date,
}, { timestamps: true });
schema.index({ taskId: 1, runId: 1, actorId: 1, runtimeInstanceId: 1 }, { unique: true });
export default mongoose.model('ParticipantSession', schema, 'fl.participant_session');
