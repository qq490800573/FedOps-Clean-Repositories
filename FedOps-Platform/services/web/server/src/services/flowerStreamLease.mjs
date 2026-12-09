import {connect, constants} from 'node:http2';
import {isIP} from 'node:net';
import {JOIN_PATH} from './flowerJoinGrant.mjs';

// A transport must honor signal abort by closing this request's upstream and
// downstream streams. Closing one lease must not stop the Worker.
export function monitorFlowerStream(lease) {
 const controller = new AbortController();
 const abort = () => controller.abort(new Error('FLOWER_STREAM_AUTHORIZATION_ENDED'));
 const deadline = setTimeout(abort, Math.max(0, lease.expiresAt - Date.now()));
 let check;
 function schedule() {
  check = setTimeout(async () => {
   try {
    await lease.revalidate();
    if (!controller.signal.aborted) schedule();
   } catch {
    abort();
   }
  }, 2000);
 }
 controller.signal.addEventListener('abort', () => {
  clearTimeout(deadline);
  clearTimeout(check);
 }, {once:true});
 schedule();
 return {signal:controller.signal,close:abort};
}

// Call only after the Backend has authorized this exact upstream stream.
// Cancellation affects the two stream IDs, never their shared sessions.
export function bindFlowerHttp2Streams(lease, downstream, upstream) {
 const monitor = monitorFlowerStream(lease);
 function cancel(){
  for (const stream of [upstream,downstream]) {
   if (!stream.closed && !stream.destroyed) stream.close(constants.NGHTTP2_CANCEL);
  }
 }
 monitor.signal.addEventListener('abort',cancel,{once:true});
 let remaining=2;
 function release(){
  remaining--;
  if (remaining===0) monitor.close();
 }
 downstream.once('close',release);
 upstream.once('close',release);
 return monitor.signal;
}

// The caller supplies a Worker observation obtained from Manager authority,
// never from downstream request headers. Forward only Flower transport metadata.
export function relayAuthorizedFlowerStream(downstream, headers, {lease, runtime}) {
 const address = runtime?.podIp;
 const family = isIP(address);
 if (!family || !Number.isInteger(runtime.targetPort) || runtime.targetPort<1 || runtime.targetPort>65535 || downstream.closed || downstream.destroyed ||
     lease.expiresAt<=Date.now()) throw Error('FLOWER_STREAM_TARGET_UNAVAILABLE');
 const host = family===6 ? `[${address}]` : address;
 const session = connect(`http://${host}:${runtime.targetPort}`);
 function fail(){
  if (!downstream.closed && !downstream.destroyed) downstream.close(constants.NGHTTP2_INTERNAL_ERROR);
 }
 session.once('error',fail);
 const metadata={':method':'POST',':path':JOIN_PATH,'content-type':headers['content-type'],te:'trailers'};
 for (const name of ['grpc-timeout','grpc-encoding','grpc-accept-encoding']) {
  if (typeof headers[name]==='string') metadata[name]=headers[name];
 }
 const upstream=session.request(metadata);
 const signal=bindFlowerHttp2Streams(lease,downstream,upstream);
 let trailers;
 upstream.once('response',response=>{
  if (downstream.closed || downstream.destroyed) return;
  const safe={':status':response[':status']};
  for (const name of ['content-type','grpc-encoding','grpc-accept-encoding','grpc-status','grpc-message','grpc-status-details-bin']) {
   if (response[name]!==undefined) safe[name]=response[name];
  }
  downstream.respond(safe,{waitForTrailers:safe['grpc-status']===undefined});
 });
 upstream.once('trailers',value=>{
  trailers={};
  for (const name of ['grpc-status','grpc-message','grpc-status-details-bin']) {
   if (value[name]!==undefined) trailers[name]=value[name];
  }
 });
 downstream.once('wantTrailers',()=>{
  if (!downstream.closed && !downstream.destroyed) downstream.sendTrailers(trailers?.['grpc-status']!==undefined?trailers:{'grpc-status':'2'});
 });
 upstream.once('error',fail);
 downstream.once('error',()=>{
  if (!upstream.closed && !upstream.destroyed) upstream.close(constants.NGHTTP2_CANCEL);
 });
 downstream.once('close',()=>{
  // Avoid destroying a session from a stream callback.
  setImmediate(()=>session.destroy());
 });
 downstream.pipe(upstream);
 upstream.pipe(downstream);
 return signal;
}
