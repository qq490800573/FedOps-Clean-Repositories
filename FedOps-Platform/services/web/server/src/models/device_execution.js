import mongoose from 'mongoose';

// Independent, immutable execution scope. Delivery remains download-only.
const schema = new mongoose.Schema({
  _id: {type: String, required: true},
  taskId: {type: mongoose.Schema.Types.ObjectId, required: true, immutable: true},
  binding: {type: mongoose.Schema.Types.Mixed, required: true, immutable: true},
  bindingSha256: {type: String, required: true, immutable: true},
  evidence: {type: mongoose.Schema.Types.Mixed, required: true, immutable: true},
  evidenceSha256: {type: String, required: true, immutable: true},
  status: {type: String, enum: ['reported', 'certified', 'authorized', 'revoked'], required: true},
  revision: {type: Number, required: true, default: 0},
  expiresAt: Date,
  // State and its append-only audit event are persisted in the same atomic update.
  audit: {type: [mongoose.Schema.Types.Mixed], required: true},
}, {strict: 'throw', autoCreate: false, autoIndex: false, timestamps: true});

export default mongoose.models.DeviceExecution || mongoose.model('DeviceExecution', schema, 'fl.device_execution');
