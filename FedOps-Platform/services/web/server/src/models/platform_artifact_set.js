import mongoose, { Schema } from 'mongoose';

// This collection is independent of TaskRelease and ModelVersion lifecycles.
// DB-level uniqueness prevents a retry from creating a second immutable identity.
const ArtifactFileSchema = new Schema({
  path: { type: String, required: true },
  size: { type: Number, required: true, min: 0 },
  sha256: { type: String, required: true, match: /^[0-9a-f]{64}$/ },
  contentType: String,
  registryFileName: { type: String, required: true },
}, { _id: false, strict: 'throw' });

const PlatformArtifactSetSchema = new Schema({
  artifactSetId: { type: String, required: true, immutable: true },
  taskId: { type: Schema.Types.ObjectId, ref: 'Task', required: true, immutable: true },
  modelVersionId: { type: Schema.Types.ObjectId, ref: 'ModelVersion', required: true, immutable: true },
  targetPlatform: { type: String, required: true, immutable: true },
  schemaVersion: { type: String, required: true, immutable: true },
  sourceFingerprint: { type: String, required: true, immutable: true },
  modelSha256: { type: String, required: true, match: /^[0-9a-f]{64}$/, immutable: true },
  manifestSha256: { type: String, required: true, match: /^[0-9a-f]{64}$/, immutable: true },
  manifest: { type: Schema.Types.Mixed, required: true, immutable: true },
  files: { type: [ArtifactFileSchema], default: [] },
  activeUploads: { type: Number, default: 0, min: 0 },
  uploadLeaseId: String,
  uploadLeaseExpiresAt: Date,
  verificationLeaseId: String,
  verificationLeaseExpiresAt: Date,
  status: { type: String, required: true, enum: ['uploading', 'verifying', 'ready', 'failed', 'published'], default: 'uploading' },
  failureCode: String,
  readyAt: Date,
  publishedAt: Date,
  publishedBy: { type: Schema.Types.ObjectId, ref: 'User' },
  failedAt: Date,
  createdBy: { type: Schema.Types.ObjectId, ref: 'User', required: true, immutable: true },
}, { timestamps: true, strict: 'throw' });

PlatformArtifactSetSchema.index({ artifactSetId: 1 }, { unique: true });
PlatformArtifactSetSchema.index({ taskId: 1, modelVersionId: 1, targetPlatform: 1, manifestSha256: 1 }, { unique: true });
PlatformArtifactSetSchema.index({ taskId: 1, modelVersionId: 1, status: 1, createdAt: -1 });

// Source identifies frozen input, not a unique conversion or published artifact.
PlatformArtifactSetSchema.index({ taskId: 1, targetPlatform: 1, sourceFingerprint: 1,
  'manifest.capabilityProfile': 1, status: 1 },
{ name: 'android_source_artifact_lookup_v2', partialFilterExpression: { schemaVersion: '1.2.0' } });

// Protect immutable published metadata even through query updates.
PlatformArtifactSetSchema.pre('save', function(next) {
  if (!this.isNew && ['artifactSetId', 'taskId', 'modelVersionId', 'targetPlatform',
    'schemaVersion', 'sourceFingerprint', 'modelSha256', 'manifestSha256',
    'manifest', 'createdBy'].some((key) => this.isModified(key))) {
    return next(new Error('ARTIFACT_IDENTITY_IMMUTABLE'));
  }
  if (!this.isNew && this.isModified('status')) return next(new Error('ARTIFACT_ATOMIC_TRANSITION_REQUIRED'));
  if (!this.isNew && this.isModified('files') && ['ready','published'].includes(this.status)) {
    return next(new Error('ARTIFACT_READY_IMMUTABLE'));
  }
  next();
});

// All PR02 service transitions use only these fields and atomic operators.
// This guard applies to Mongoose update queries; raw MongoDB writes bypass ODM hooks.
const mutable = new Set(['uploadLeaseId','uploadLeaseExpiresAt','status', 'activeUploads', 'verificationLeaseId',
  'verificationLeaseExpiresAt', 'publishedBy', 'publishedAt', 'readyAt', 'failedAt', 'failureCode', 'updatedAt']);
function guardArtifactUpdate(next) {
  const update = this.getUpdate() || {};
  const operators = Object.keys(update);



  if (!operators.every(k => ['$set', '$unset', '$inc', '$setOnInsert'].includes(k)))
    return next(new Error('ARTIFACT_UPDATE_FORBIDDEN'));
  for (const [op, fields] of Object.entries(update)) {
    if (op === '$setOnInsert') {
      // Mongoose timestamps automatically adds createdAt.
      // No other insert-only field is permitted.
      if (Object.keys(fields || {}).some(key => key !== 'createdAt'))
        return next(new Error('ARTIFACT_UPDATE_FORBIDDEN'));
      continue;
    }
    for (const [key] of Object.entries(fields || {})) {
      if (!mutable.has(key) || (op === '$inc' && key !== 'activeUploads'))
        return next(new Error('ARTIFACT_IDENTITY_IMMUTABLE'));
    }
  }
  // No mutation is allowed against a Ready record, including metadata/counters.
  const query = this.getQuery();
  const publish = this.op === 'findOneAndUpdate' && query.schemaVersion === '1.2.0' && query.status === 'ready' &&
    query.manifestSha256 && update.$set?.status === 'published' && update.$set?.publishedAt &&
    Object.keys(update.$set).every(k => ['status','publishedAt','publishedBy','updatedAt'].includes(k)) &&
    Object.keys(update).every(k => k === '$set' || k === '$setOnInsert');
  this.setQuery({ $and: [query, { status: { $nin: publish ? ['published'] : ['ready','published'] } }] });
  next();
}
PlatformArtifactSetSchema.pre('findOneAndUpdate', guardArtifactUpdate);
PlatformArtifactSetSchema.pre('updateOne', guardArtifactUpdate);
PlatformArtifactSetSchema.pre('updateMany', guardArtifactUpdate);
for (const op of ['replaceOne', 'findOneAndReplace']) {
  PlatformArtifactSetSchema.pre(op, function(next) {
    next(new Error('ARTIFACT_REPLACEMENT_FORBIDDEN'));
  });
}

export default mongoose.models.PlatformArtifactSet || mongoose.model(
  'PlatformArtifactSet', PlatformArtifactSetSchema, 'fl.platform_artifact_set',
);
