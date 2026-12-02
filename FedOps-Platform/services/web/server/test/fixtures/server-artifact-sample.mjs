import { sourceArtifactSet, bytes, sha } from './source-artifact-sample.mjs';
export function serverManifest() {
  const m=sourceArtifactSet();
  m.capabilityProfile='fl-training';
  m.publicationPolicy={schemaVersion:'1.0.0',stage:'server-artifact-publication',deviceCertification:'not-certified'};
  m.runtime={id:'onnxruntime-training-cpu',version:'1.19.2+fedops.1',versionRange:'=1.19.2+fedops.1',
    requiredCapabilities:['local-inference','explicit-parameter-inputs','parameter-roundtrip','full-model-training']};
  const paths={ 'model/training_model.onnx':'training-runtime','model/eval_model.onnx':'evaluation-model',
    'model/optimizer_model.onnx':'optimizer-model','model/checkpoint':'training-checkpoint',
    'contracts/model_contract.json':'parameter-contract','contracts/optimizer_contract.json':'optimizer-contract',
    'contracts/server_verification.json':'server-verification','contracts/training_parameter_mapping.json':'parameter-mapping'};
  for (const [path,role] of Object.entries(paths)) m.files.push({path,role,sha256:sha,size:bytes.length,format:'binary',version:'1.0.0',required:true});
  for (const f of m.files) f.runtimeCompatibility={id:m.runtime.id,version:m.runtime.version};
  m.fileStorage=m.files.map(f=>({path:f.path,storageKind:'registry-blob',storageReference:m.artifactSetId}));
  return m;
}
