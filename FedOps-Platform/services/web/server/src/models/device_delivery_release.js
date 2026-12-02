import mongoose from 'mongoose';
// New lifecycle only. Existing TaskRelease, Campaign and ArtifactSet documents are never updated.
const schema = new mongoose.Schema({
  _id: { type: String, required: true, immutable: true },
  deliveryReleaseId: { type: String, required: true, immutable: true },
  taskId: { type: mongoose.Schema.Types.ObjectId, required: true, immutable: true },
  createdBy: { type: mongoose.Schema.Types.ObjectId, required: true, immutable: true },
  binding: { type: mongoose.Schema.Types.Mixed, required: true, immutable: true },
  bindingSha256: { type: String, required: true, immutable: true },
  status: { type: String, enum: ['draft', 'download-authorized', 'revoked'], default: 'draft' },
  authorizedBy: { type: mongoose.Schema.Types.ObjectId },
}, { timestamps: true, strict: 'throw', autoCreate: false, autoIndex: false });
export default mongoose.models.DeviceDeliveryRelease || mongoose.model('DeviceDeliveryRelease', schema);
