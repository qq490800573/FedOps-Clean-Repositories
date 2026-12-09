import {JOIN_PATH} from '../../services/flowerJoinGrant.mjs';
import Router from 'koa-router';
import {devicePresenceController as devices} from './devicePresence.ctrl.js';
import {deviceDownloadRequestsController as modelAccess} from './deviceDownloadRequests.ctrl.js';
import {sourceDeviceDeliveryController as deliveryV2} from './sourceDeviceDelivery.ctrl.js';
import {readAndroidFlAdmission} from './androidFlAdmission.ctrl.js';
import {readFlowerEndpoint} from './flowerEndpoint.ctrl.js';
import {issueFlowerJoin, authorizeFlowerJoin, authorizeFixedFlowerHttp, revalidateFixedFlowerHttp} from './flowerJoin.ctrl.js';
import {nativeEvidence} from './nativeEvidence.ctrl.js';

import checkLoggedIn from '../../lib/checkLoggedIn.js';
import * as controller from './taskReleases.ctrl.js';
import * as deviceArtifacts from './deviceArtifacts.ctrl.js';
import * as pr05Ingest from './platformArtifactIngest.ctrl.js';


const releases = new Router();

releases.get('/runtime-artifacts/:token/archive', controller.downloadRuntimeArchive);
releases.get('/runtime-artifacts/:token/model', controller.downloadRuntimeModel);
releases.post('/tasks/:taskId/models', checkLoggedIn, controller.uploadInitialModel);
releases.post('/tasks/:taskId/releases', checkLoggedIn, controller.uploadRelease);
releases.post('/tasks/:taskId/releases/extended', checkLoggedIn, controller.createExtendedRelease);
releases.get('/tasks/:taskId/context', checkLoggedIn, controller.readTaskContext);
releases.get('/tasks/:taskId/releases', checkLoggedIn, controller.listReleases);
releases.get('/tasks/:taskId/releases/:releaseId', checkLoggedIn, controller.readRelease);
releases.post('/tasks/:taskId/releases/:releaseId/source-declaration-assertion', checkLoggedIn, controller.issueDeclarationAssertion);
releases.post('/tasks/:taskId/releases/:releaseId/publish', checkLoggedIn, controller.publishRelease);
releases.post('/tasks/:taskId/releases/:releaseId/withdraw', checkLoggedIn, controller.withdrawRelease);
releases.get('/tasks/:taskId/published', checkLoggedIn, controller.readPublishedRelease);
releases.get(
  '/tasks/:taskId/participation-manifest',
  checkLoggedIn,
  controller.readParticipationManifest,
);
// Android-only, authenticated, live FL admission; never changes Python Main routes.
releases.get('/tasks/:taskId/android-fl-admission', checkLoggedIn, readAndroidFlAdmission);
releases.get('/tasks/:taskId/flower-endpoint', checkLoggedIn, readFlowerEndpoint);
// PFIT34-C1: disabled until native certification and paired execution proof exist.
// Native evidence only; disabled unless explicitly configured.
releases.post('/tasks/:taskId/native-training-evidence/challenge', checkLoggedIn, nativeEvidence.issue);
releases.post('/tasks/:taskId/native-training-evidence/verify', checkLoggedIn, nativeEvidence.verify);
releases.post('/tasks/:taskId/flower-join-token', checkLoggedIn, issueFlowerJoin);
releases.post('/flower-gateway/authorize', authorizeFlowerJoin);
releases.post('/flower-gateway/authorize-fixed'+JOIN_PATH, authorizeFixedFlowerHttp);
releases.post('/flower-gateway/authorize-fixed/revalidate', revalidateFixedFlowerHttp);
releases.get('/tasks/:taskId/published/archive', checkLoggedIn, controller.downloadPublishedArchive);
releases.get(
  '/tasks/:taskId/published/files/:fileId/preview',
  checkLoggedIn,
  controller.previewPublishedFile,
);
releases.get(
  '/tasks/:taskId/published/files/:fileId/artifact',
  checkLoggedIn,
  controller.downloadPublishedFile,
);
releases.get(
  '/tasks/:taskId/models/:modelVersionId/artifact',
  checkLoggedIn,
  controller.downloadModelArtifact,
);


// P2-A9: Android Artifact Registry integration.
// Keep Python Release lifecycle unchanged.
releases.get('/tasks/:taskId/platform-artifact-capabilities', checkLoggedIn, pr05Ingest.capabilities);
releases.get('/tasks/:taskId/platform-artifact-status', checkLoggedIn, pr05Ingest.publicationStatus);
releases.post('/tasks/:taskId/platform-artifacts/:artifactSetId/publish', checkLoggedIn, pr05Ingest.publish);
releases.get('/tasks/:taskId/platform-artifacts/:artifactSetId/files/:fileId/verification', checkLoggedIn, pr05Ingest.inspectFile);
releases.get('/tasks/:taskId/platform-artifacts/:artifactSetId/files/:fileId', checkLoggedIn, pr05Ingest.downloadFile);
releases.post('/tasks/:taskId/platform-artifacts', checkLoggedIn, pr05Ingest.create);
releases.put('/tasks/:taskId/platform-artifacts/:artifactSetId/files/:fileId', checkLoggedIn, pr05Ingest.uploadFile);
releases.post('/tasks/:taskId/platform-artifacts/:artifactSetId/verify', checkLoggedIn, pr05Ingest.verify);
releases.get('/tasks/:taskId/platform-artifacts/:artifactSetId/readiness', checkLoggedIn, pr05Ingest.readiness);
releases.get('/tasks/:taskId/platform-artifacts/:artifactSetId', checkLoggedIn, pr05Ingest.read);
releases.get('/tasks/:taskId/device-artifacts', checkLoggedIn, deviceArtifacts.readDeviceArtifactManifest);
releases.post('/tasks/:taskId/device-artifacts/resolve', checkLoggedIn, deviceArtifacts.resolveDeviceArtifactCapability);
releases.get('/tasks/:taskId/device-artifacts/:artifactSetId/files/:fileId', checkLoggedIn, deviceArtifacts.downloadDeviceArtifactFile);

// C1: task-scoped registration only. No download or execution grant.
releases.get('/tasks/:taskId/devices',checkLoggedIn,devices.list);
releases.post('/tasks/:taskId/devices',checkLoggedIn,devices.register);
releases.post('/tasks/:taskId/devices/:deviceId/presence',checkLoggedIn,devices.presence);
releases.post('/tasks/:taskId/devices/:deviceId/revoke',checkLoggedIn,devices.revoke);

// C2-C: automatic participant delivery only.
releases.get('/tasks/:taskId/model-access',checkLoggedIn,modelAccess.list);
releases.post('/tasks/:taskId/model-access',checkLoggedIn,modelAccess.request);
releases.get('/tasks/:taskId/model-access/:requestId/manifest',checkLoggedIn,modelAccess.manifest);
releases.post('/tasks/:taskId/model-access/:requestId/progress',checkLoggedIn,modelAccess.progress);
releases.post('/tasks/:taskId/model-access/:requestId/installed',checkLoggedIn,modelAccess.installed);
releases.get('/tasks/:taskId/model-access/:requestId/readiness',checkLoggedIn,modelAccess.readiness);
releases.get('/tasks/:taskId/device-delivery/v2/releases',checkLoggedIn,deliveryV2.list);
releases.get('/tasks/:taskId/device-delivery/v2/releases/:deliveryReleaseId/manifest',checkLoggedIn,deliveryV2.manifest);
releases.get('/tasks/:taskId/device-delivery/v2/releases/:deliveryReleaseId/files/:fileId',checkLoggedIn,deliveryV2.download);

export default releases;
