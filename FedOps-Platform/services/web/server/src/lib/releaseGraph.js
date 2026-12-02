import { isDeepStrictEqual } from 'node:util';

// Optional for Python-only archives. An asserted graph is always fail-closed.
// entries have already passed the archive inventory SHA/size checks.
export function validateReleaseGraph(manifest, entries) {
  const descriptorEntry = entries.get('model_release/manifest.json');
  if (!descriptorEntry?.content) {
    if (manifest.modelRelease?.modelGraphDeclaration) throw new Error('RELEASE_GRAPH_DESCRIPTOR_MISSING');
    return;
  }
  const descriptor = JSON.parse(descriptorEntry.content.toString('utf8'));
  const proof = descriptor.modelGraphDeclaration;
  if (!isDeepStrictEqual(proof, manifest.modelRelease?.modelGraphDeclaration)) {
    throw new Error('RELEASE_GRAPH_DESCRIPTOR_MISMATCH');
  }
  if (!proof) return;
  if (proof.schemaVersion !== '1.0.0' || proof.kind !== 'source-fx-graph'
      || proof.checkpointSha256 !== manifest.modelRelease.sha256
      || proof.checkpointSha256 !== descriptor.sha256
      || proof.parameterSignatureFingerprint !== manifest.readiness.parameterSignatureFingerprint
      || proof.parameterSignatureFingerprint !== descriptor.parameterSignature?.fingerprint
      || !isDeepStrictEqual(proof.sourceHashes, descriptor.androidDefinition?.originalSourceHashes)
      || !proof.sourceHashes || !Object.keys(proof.sourceHashes).length
      || !Array.isArray(proof.files) || !proof.files.length
      || new Set(proof.files.map(row => row.path)).size !== proof.files.length) {
    throw new Error('RELEASE_GRAPH_IDENTITY_INVALID');
  }
  for (const [name, hash] of Object.entries(proof.sourceHashes)) {
    if (entries.get(name)?.sha256 !== hash) throw new Error('RELEASE_GRAPH_SOURCE_MISMATCH');
  }
  for (const row of proof.files) {
    const actual = entries.get(row.path);
    if (!actual || actual.sha256 !== row.sha256 || actual.size !== row.size) {
      throw new Error('RELEASE_GRAPH_FILE_MISMATCH');
    }
  }
  const graph = entries.get(proof.declarationPath);
  if (!graph?.content || !proof.files.some(row => row.path === proof.declarationPath)) {
    throw new Error('RELEASE_GRAPH_DECLARATION_MISSING');
  }
  const declaration = JSON.parse(graph.content.toString('utf8'));
  if (!['1.1.0', '1.2.0'].includes(declaration.schemaVersion)
      || declaration.model?.format !== 'fedops.declarative-torch-graph:v1'
      || !Array.isArray(declaration.model?.nodes) || !declaration.model.nodes.length
      || !isDeepStrictEqual(proof.input, declaration.model.input)
      || !isDeepStrictEqual(proof.output, declaration.model.output)) {
    throw new Error('RELEASE_GRAPH_SCHEMA_INVALID');
  }
}
