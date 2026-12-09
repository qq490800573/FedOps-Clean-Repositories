import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import Ajv2020 from 'ajv-2020/dist/2020.js';

const currentDir = path.dirname(fileURLToPath(import.meta.url));
const schemaDir = path.resolve(currentDir, '../../../../../contracts/platform-artifacts/v1');
const names = ['device-bundle', 'artifact-set', 'device-capabilities', 'artifact-resolution', 'release-binding'];
const ajv = new Ajv2020({ allErrors: true, strict: true, validateFormats: false });
const validators = new Map(names.map(name => [name, ajv.compile(JSON.parse(
  fs.readFileSync(path.join(schemaDir, `${name}.schema.json`), 'utf8'),
))]));
const sourceValidator = ajv.compile(JSON.parse(fs.readFileSync(path.join(schemaDir, 'source-artifact-set.schema.json'), 'utf8')));
const fail = (code, detail) => ({ valid: false, code, errors: [detail] });
const duplicates = list => new Set(list).size !== list.length;

export const validatePlatformArtifactContract = (name, payload) => {
  const validator = name === 'artifact-set' && payload?.schemaVersion === '1.2.0' ? sourceValidator : validators.get(name);
  if (name === 'artifact-set' && !['1.0.0', '1.1.0', '1.2.0'].includes(payload?.schemaVersion)) return fail('CONTRACT_UNSUPPORTED', 'Unsupported ArtifactSet version');
  if (!validator) return fail('UNKNOWN_CONTRACT', `Unknown contract: ${name}`);
  if (payload?.schemaVersion && !/^1\.\d+\.\d+$/.test(payload.schemaVersion)) {
    return fail('CONTRACT_UNSUPPORTED', 'Unsupported major contract version');
  }
  if (!validator(payload)) return { valid: false, code: 'SCHEMA_INVALID', errors: validator.errors.map(e => `${e.instancePath || '/'} ${e.message}`) };
  if (name === 'device-bundle' || name === 'artifact-set') {
    if (duplicates(payload.files.map(f => f.path))) return fail('DUPLICATE_FILE', 'Duplicate file path');
    if (duplicates(payload.modelContract.parameters.map(p => p.name))) return fail('DUPLICATE_PARAMETER', 'Duplicate parameter name');
    if (name === 'artifact-set') {
      if (payload.provenance && !['1.1.0', '1.2.0'].includes(payload.schemaVersion)) return fail('PROVENANCE_VERSION_REQUIRED', 'Snapshot provenance requires schemaVersion 1.1.0');
      if (payload.provenance && !['contracts/snapshot.json', 'contracts/approval-record.json'].every(p => payload.files.some(f => f.path === p))) return fail('PROVENANCE_FILES_REQUIRED', 'Full Snapshot and approval audit files are required');

      if (payload.schemaVersion === '1.2.0') {
        let inspected = payload.provenance.source.releaseId;
        while (true) {
          if (!inspected.trim() || ['.','..'].includes(inspected.trim()) || /[/\\\x00-\x1f\x7f]/.test(inspected)) return fail('UNSAFE_RELEASE_ID_PATH', 'Release ID path is unsafe');
          // Decode only ASCII escape sequences for safety inspection, preserving the opaque ID.
          const decoded = inspected.replace(/%([0-7][0-9a-f])/ig, (_m, n) => String.fromCharCode(parseInt(n,16)));
          if (decoded === inspected) break;
          inspected = decoded;
        }
        if (payload.fileStorage.some(f => f.storageReference !== payload.artifactSetId)) return fail('STORAGE_SOURCE_MISMATCH', 'Source-bound storage must reference this ArtifactSet');
        const roles = new Set(payload.files.filter(f => f.required).map(f => f.role));
        const required = ['inference-model','initial-parameters','parameter-mapping','preprocessing-contract','data-contract','training-contract','runtime-target','runtime-capability-evidence','source-provenance','snapshot','approval-evidence','conversion-report'];
        if (payload.capabilityProfile === 'fl-training') required.push('training-runtime');
        if (payload.publicationPolicy) {
          required.push('evaluation-model','optimizer-model','training-checkpoint','parameter-contract','optimizer-contract','server-verification');
          const expected = {
            'model/training_model.onnx':'training-runtime', 'model/eval_model.onnx':'evaluation-model',
            'model/optimizer_model.onnx':'optimizer-model', 'model/checkpoint':'training-checkpoint',
            'contracts/model_contract.json':'parameter-contract', 'contracts/optimizer_contract.json':'optimizer-contract',
            'contracts/server_verification.json':'server-verification',
            'contracts/training_parameter_mapping.json':'parameter-mapping',
          };
          if (Object.entries(expected).some(([p,r]) => !payload.files.some(f => f.path===p && f.role===r && f.required && f.size>0)))
            return fail('SERVER_ARTIFACT_INVENTORY_REQUIRED','Complete ORT Training inventory is required');
        }
        if (required.some(role => !roles.has(role))) return fail('ARTIFACT_ROLES_REQUIRED', 'Required profile roles missing');
        if (payload.runtime.versionRange !== '=' + payload.runtime.version) return fail('RUNTIME_VERSION_MISMATCH', 'Exact runtime identity required');
        if (payload.files.some(f => f.runtimeCompatibility.id !== payload.runtime.id || f.runtimeCompatibility.version !== payload.runtime.version)) return fail('RUNTIME_VERSION_MISMATCH', 'File runtime identity mismatch');
      }
      const paths = payload.fileStorage.map(f => f.path);
      if (duplicates(paths) || paths.length !== payload.files.length || paths.some(p => !payload.files.some(f => f.path === p))) return fail('STORAGE_FILE_MISMATCH', 'File storage entries differ from declared files');
    }
  }
  if (name === 'device-capabilities') {
    if (payload.supportedContracts.some(v => v.minMinor > v.maxMinor)) return fail('INVALID_VERSION_RANGE', 'minMinor exceeds maxMinor');
    if (duplicates(payload.runtimeProviders.map(r => r.id))) return fail('DUPLICATE_PROVIDER', 'Duplicate runtime provider ID');
  }
  if (name === 'release-binding') {
    if (duplicates(payload.artifactSets.map(a => a.artifactSetId))) return fail('DUPLICATE_ARTIFACT_SET', 'Duplicate Artifact Set reference');
    if (duplicates(payload.artifactSets.map(a => `${a.targetPlatform}:${a.runtimeProviderId}`))) return fail('AMBIGUOUS_ARTIFACT_BINDING', 'Ambiguous platform/provider binding');
  }
  return { valid: true, code: 'VALID', errors: [] };
};
export const knownPlatformArtifactContracts = Object.freeze([...names]);
