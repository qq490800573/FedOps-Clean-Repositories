/* Proxy-Wasm ABI 0.2.1. This filter follows ext_authz and precedes the router.
 * Install only after stripping incoming lease headers before ext_authz.
 */
#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>

#define EXPORT __attribute__((visibility("default"), used))
#define IMPORT(name) __attribute__((import_module("env"), import_name(#name)))
#define STR(s) s, sizeof(s)-1

enum { REQUEST_HEADERS=0, CALLOUT_HEADERS=6, PLUGIN_CONFIG=7, REQUEST_STREAM=0 };
#ifndef FEDOPS_REVALIDATION_TIMEOUT_MS
#define FEDOPS_REVALIDATION_TIMEOUT_MS 3000
#endif
#if FEDOPS_REVALIDATION_TIMEOUT_MS < 1500 || FEDOPS_REVALIDATION_TIMEOUT_MS > 5000
#error "Flower revalidation timeout must be within the approved evaluation range"
#endif
enum { MAX_STREAMS=128, TICK_MS=1000, CALLOUT_MS=FEDOPS_REVALIDATION_TIMEOUT_MS };
IMPORT(proxy_get_buffer_bytes) int proxy_get_buffer_bytes(int,uint32_t,uint32_t,const char **,size_t *);
IMPORT(proxy_get_header_map_value) int proxy_get_header_map_value(int,const char *,size_t,const char **,size_t *);
IMPORT(proxy_remove_header_map_value) int proxy_remove_header_map_value(int,const char *,size_t);
IMPORT(proxy_set_tick_period_milliseconds) int proxy_set_tick_period_milliseconds(uint32_t);
IMPORT(proxy_get_current_time_nanoseconds) int proxy_get_current_time_nanoseconds(uint64_t *);
IMPORT(proxy_set_effective_context) int proxy_set_effective_context(uint32_t);
IMPORT(proxy_close_stream) int proxy_close_stream(int);
IMPORT(proxy_log) int proxy_log(int,const char *,size_t);
IMPORT(proxy_http_call) int proxy_http_call(const char *,size_t,const void *,size_t,const char *,size_t,
                           const void *,size_t,uint32_t,uint32_t *);
IMPORT(proxy_send_local_response) int proxy_send_local_response(uint32_t,const char *,size_t,const char *,size_t,
                                     const char *,size_t,uint32_t);

static char scratch[16384];
EXPORT void *malloc(size_t n) { return n<=sizeof(scratch) ? scratch : NULL; }
EXPORT void proxy_abi_version_0_2_1(void) {}

typedef struct {
 uint32_t id, token;
 uint64_t expires_ms, call_deadline_ms, check_started_ms;
 bool pending, revalidated;
 char lease[64];
} Stream;
static Stream streams[MAX_STREAMS];
static char authority[254], flower_host[254], identity[64];
static size_t authority_len, flower_host_len;
static char route_revision[64];
static bool route_enabled;
static const char revalidate_path[]="/fedops/api/task-releases/flower-gateway/authorize-fixed/revalidate";

static void copy(char *out,const char *in,size_t n){for(size_t i=0;i<n;i++)out[i]=in[i];}
static bool equal(const char *a,size_t n,const char *b,size_t m){
 if(n!=m)return false;
 for(size_t i=0;i<n;i++)if(a[i]!=b[i])return false;
 return true;
}
static bool hex(const char *s,size_t n){
 if(n!=64)return false;
 for(size_t i=0;i<n;i++)if(!((s[i]>='0'&&s[i]<='9')||(s[i]>='a'&&s[i]<='f')))return false;
 return true;
}
static bool read_header(int map,const char *key,size_t key_len,const char **value,size_t *len){
 return proxy_get_header_map_value(map,key,key_len,value,len)==0;
}
static bool clock_ms(uint64_t *out){
 uint64_t ns;
 if(proxy_get_current_time_nanoseconds(&ns)!=0)return false;
 *out=ns/1000000;
 return true;
}
static bool parse_ms(const char *s,size_t n,uint64_t *ms){
 if(!n||n>15)return false;
 *ms=0;
 for(size_t i=0;i<n;i++){
  if(s[i]<'0'||s[i]>'9')return false;
  *ms=*ms*10+(uint64_t)(s[i]-'0');
 }
 return true;
}
static int deny(void){
 proxy_send_local_response(503,STR("flower_lease_required"),NULL,0,NULL,0,14);
 return 1;
}
static void release(Stream *s){
 s->id=0;
 s->pending=false;
 for(size_t i=0;i<sizeof(s->lease);i++)s->lease[i]=0;
}
static void reset(Stream *s,uint32_t root){
 uint32_t id=s->id;
 release(s);
 if(proxy_set_effective_context(id)==0){
  proxy_close_stream(REQUEST_STREAM);
  proxy_set_effective_context(root);
 }
}

/* Local Envoy context ID only. Never log authorization headers or lease bytes. */
static size_t decimal(char *out,uint64_t id){
 char digits[20];
 unsigned n=0;
 do {digits[n++]=(char)('0'+id%10);id/=10;} while(id);
 size_t size=n;
 while(n)*out++=digits[--n];
 return size;
}
static void trace(uint32_t id,const char *event,size_t len){
 char msg[96];
 const char prefix[]="FLOWER_STREAM id=";
 size_t at=sizeof(prefix)-1;
 copy(msg,prefix,at);
 at+=decimal(msg+at,id);
 msg[at++]=' ';
 if(len>sizeof(msg)-at)return;
 copy(msg+at,event,len);
 proxy_log(3,msg,at+len);
}
static void trace_check(Stream *s,const char *event,size_t len){
 char detail[74];
 size_t at=decimal(detail,s->id);
 detail[at++]='-';
 at+=decimal(detail+at,s->check_started_ms);
 detail[at++]=' ';
 if(len>sizeof(detail)-at)return;
 copy(detail+at,event,len);
 trace(s->id,detail,at+len);
}
// One plugin configuration per VM. The two hostnames and identity are
// deployment-supplied, newline-separated values; never taken from a client.
EXPORT int proxy_on_configure(uint32_t root,uint32_t length){
 (void)root;
 const char *data;
 size_t n,first=0,second,third;
 if(length>sizeof(authority)+sizeof(flower_host)+sizeof(identity)+sizeof(route_revision)+3||
    proxy_get_buffer_bytes(PLUGIN_CONFIG,0,length,&data,&n)!=0)return 0;
 while(first<n&&data[first]!='\n')first++;
 second=first+1;
 while(second<n&&data[second]!='\n')second++;
 third=second+1;
 while(third<n&&data[third]!='\n')third++;
 if(!first||first>=sizeof(authority)||second>=n||third>=n||
    second==first+1||second-first-1>=sizeof(flower_host)||
    !hex(data+second+1,third-second-1))return 0;
 route_enabled=hex(data+third+1,n-third-1);
 if(!route_enabled&&!equal(data+third+1,n-third-1,STR("disabled")))return 0;
 if(route_enabled)copy(route_revision,data+third+1,sizeof(route_revision));
 authority_len=first;
 flower_host_len=second-first-1;
 copy(authority,data,authority_len);
 copy(flower_host,data+first+1,flower_host_len);
 copy(identity,data+second+1,sizeof(identity));
 return proxy_set_tick_period_milliseconds(TICK_MS)==0;
}
EXPORT int proxy_on_request_headers(uint32_t id,uint32_t count,uint32_t ended){
 (void)count;(void)ended;
 const char *value;
 size_t len;
 if(!read_header(REQUEST_HEADERS,STR(":path"),&value,&len)||
    !equal(value,len,STR("/flwr.proto.FlowerService/Join")))return 0;
 if(!route_enabled||!read_header(REQUEST_HEADERS,STR("x-fedops-authorized-route-revision"),&value,&len)||
    !equal(value,len,route_revision,sizeof(route_revision)))return deny();
 Stream *slot=NULL;
 for(size_t i=0;i<MAX_STREAMS;i++)if(!streams[i].id){slot=&streams[i];break;}
 if(!slot||!authority_len||!read_header(REQUEST_HEADERS,STR("x-fedops-flower-lease"),&value,&len)||
    !hex(value,len))return deny();
 copy(slot->lease,value,len);
 uint64_t now,expires;
 if(!read_header(REQUEST_HEADERS,STR("x-fedops-flower-lease-expiry"),&value,&len)||
    !parse_ms(value,len,&expires)||!clock_ms(&now)||expires<=now||expires-now>60000){
  release(slot);
  return deny();
 }
 slot->id=id;
 slot->expires_ms=expires;
 slot->revalidated=false;
 trace(id,STR("authorized"));
 proxy_remove_header_map_value(REQUEST_HEADERS,STR("authorization"));
 proxy_remove_header_map_value(REQUEST_HEADERS,STR("x-fedops-gateway-secret"));
 proxy_remove_header_map_value(REQUEST_HEADERS,STR("x-fedops-flower-lease"));
 proxy_remove_header_map_value(REQUEST_HEADERS,STR("x-fedops-flower-lease-expiry"));
 proxy_remove_header_map_value(REQUEST_HEADERS,STR("x-fedops-authorized-route-revision"));
 return 0;
}
static void write_u32(char *out,uint32_t x){
 for(unsigned i=0;i<4;i++)out[i]=(char)(x>>(8*i));
}
static void check(Stream *s,uint32_t root,uint64_t now){
 s->check_started_ms=now;
 char request_id[32];
 size_t request_len=decimal(request_id,s->id);
 request_id[request_len++]='-';
 request_len+=decimal(request_id+request_len,now);
 const char *keys[]={":method",":path",":authority","x-fedops-flower-authority","x-fedops-gateway-secret","x-fedops-flower-lease","x-fedops-flower-check-id"};
 const char *values[]={"POST",revalidate_path,authority,flower_host,identity,s->lease,request_id};
 const size_t lengths[]={4,sizeof(revalidate_path)-1,authority_len,flower_host_len,sizeof(identity),sizeof(s->lease),request_len};
 const size_t count=sizeof(keys)/sizeof(keys[0]);
 char headers[1024];
 size_t off=4+8*count;
 write_u32(headers,count);
 for(size_t i=0;i<count;i++){
  size_t key_len=0;
  while(keys[i][key_len])key_len++;
  write_u32(headers+4+i*8,key_len);
  write_u32(headers+8+i*8,lengths[i]);
  copy(headers+off,keys[i],key_len);off+=key_len;headers[off++]=0;
  copy(headers+off,values[i],lengths[i]);off+=lengths[i];headers[off++]=0;
 }
 if(!s->revalidated)trace_check(s,STR("revalidation_started"));
 if(proxy_http_call(STR("flower_authorization"),headers,off,NULL,0,NULL,0,CALLOUT_MS,&s->token)!=0){
  trace_check(s,STR("revalidation_dispatch_failed"));
  reset(s,root);
  return;
 }
 s->call_deadline_ms=now+CALLOUT_MS;
 s->pending=true;
}
EXPORT void proxy_on_tick(uint32_t root){
 uint64_t now;
 bool valid_clock=clock_ms(&now);
 for(size_t i=0;i<MAX_STREAMS;i++){
  Stream *s=&streams[i];
  if(!s->id)continue;
  if(!valid_clock||now>=s->expires_ms||(s->pending&&now>=s->call_deadline_ms)){
   if(!valid_clock)trace(s->id,STR("clock_unavailable"));
   else if(now>=s->expires_ms)trace(s->id,STR("lease_expired"));
   else trace_check(s,STR("revalidation_timeout"));
   reset(s,root);
  }
  else if(!s->pending)check(s,root,now);
 }
}
EXPORT void proxy_on_http_call_response(uint32_t root,uint32_t token,uint32_t count,uint32_t body,uint32_t trailers){
 (void)count;(void)body;(void)trailers;
 for(size_t i=0;i<MAX_STREAMS;i++){
  Stream *s=&streams[i];
  if(!s->id||!s->pending||s->token!=token)continue;
  uint64_t now;
  if(!clock_ms(&now)||now>=s->expires_ms||now>=s->call_deadline_ms){
   trace_check(s,STR("revalidation_response_after_deadline"));
   reset(s,root);
   return;
  }
  const char *status=NULL;
  size_t len=0;
  if(!read_header(CALLOUT_HEADERS,STR(":status"),&status,&len)||!equal(status,len,STR("204"))){
   if(len==3 && status && status[0]>='1' && status[0]<='5'
      && status[1]>='0' && status[1]<='9' && status[2]>='0' && status[2]<='9'){
    char failure[]="revalidation_denied_HTTP_000";
    copy(failure+sizeof(failure)-4,status,3);
    trace_check(s,failure,sizeof(failure)-1);
   }else trace_check(s,STR("revalidation_response_missing"));
   reset(s,root);
  }else{
   const char *deadline=NULL;
   size_t deadline_len=0;
   if(read_header(CALLOUT_HEADERS,STR("x-fedops-flower-lease-expiry"),&deadline,&deadline_len)){
    uint64_t renewed;
    if(!parse_ms(deadline,deadline_len,&renewed)||renewed<=now||renewed-now>10000){
     trace_check(s,STR("invalid_renewed_lease"));
     reset(s,root);
     return;
    }
    if(renewed>s->expires_ms)trace_check(s,STR("lease_renewed"));
    s->expires_ms=renewed;
   }
   if(!s->revalidated)trace_check(s,STR("revalidated_HTTP_204"));
   s->revalidated=true;
   s->pending=false;
  }
  return;
 }
}
EXPORT void proxy_on_delete(uint32_t id){
 for(size_t i=0;i<MAX_STREAMS;i++)if(streams[i].id==id)release(&streams[i]);
}
