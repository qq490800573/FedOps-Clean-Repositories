import { getJson } from './androidHttp'
export interface RegisteredDevice {
  deviceId: string; accountId: string; registrationStatus: string; lastSeenAt: string
  androidApi: number; abis: string[]; runtimeCapabilities: string[]; capabilityEvidence: 'device-reported'
  installedArtifact: null | { artifactSetId: string; releaseId: string; sourceIdentityDigest: string; verification: 'device-reported' }
  deliveryAuthorization: string; deviceCertification: 'not-certified'; executionAuthorized: false
}
export interface DeviceDiscovery { schemaVersion: '1.0.0'; serverId: string; taskId: string; items: RegisteredDevice[] }
export const readRegisteredDevices = (projectId: string, signal?: AbortSignal) => getJson<DeviceDiscovery>(
  `/api/v1/federated-learning/device-conversions/${encodeURIComponent(projectId)}/devices`, signal, 30000)
