"""H4 internal network TCP mapping only; no FL controller or model logic."""
import json
import os
import socket
import socketserver
import threading
import time


def read_manifest(path):
    from pathlib import Path
    snapshot=json.loads(Path(path).read_text())
    age=time.time()-snapshot.get('generatedAt',0)
    if not -2 <= age <= 10 or snapshot.get('namespace') != 'fedops-h4-fl' or snapshot.get('error'):
        raise ValueError('Service network manifest unavailable or stale')
    return snapshot


class Forward:
    def __init__(self, port, upstream_host, bind='0.0.0.0'):
        self.upstream=(upstream_host,port)
        owner=self
        class Handler(socketserver.BaseRequestHandler):
            def handle(self):
                try:
                    with socket.create_connection(owner.upstream,timeout=5) as target:
                        target.settimeout(None)
                        def copy(source,destination):
                            try:
                                while True:
                                    data=source.recv(65536)
                                    if not data: break
                                    destination.sendall(data)
                            except OSError: pass
                            finally:
                                try: destination.shutdown(socket.SHUT_WR)
                                except OSError: pass
                        thread=threading.Thread(target=copy,args=(self.request,target),daemon=True)
                        thread.start();copy(target,self.request);thread.join(5)
                except OSError: pass
        class Server(socketserver.ThreadingTCPServer):
            allow_reuse_address=True
            daemon_threads=True
        self.server=Server((bind,port),Handler)
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start()
    def ready(self):
        # Main creates the route before starting Flower. Do not probe the idle
        # application socket: that can kill kubectl port-forward before Start.
        return self.thread.is_alive() and self.server.fileno() >= 0
    def close(self):self.server.shutdown();self.server.server_close();self.thread.join(2)


class Proxy:
    def __init__(self,host,bind='0.0.0.0'):
        self.host=host;self.bind=bind;self.routes={}
    def reconcile(self,snapshot):
        if snapshot.get('namespace') != 'fedops-h4-fl' or snapshot.get('error'):
            raise ValueError('Untrusted Service snapshot')
        host=snapshot.get('upstreamHost') or self.host
        if not host: raise ValueError('WSL upstream address required')
        if host != self.host:
            self.close();self.host=host
        desired={r['serviceName']:r for r in snapshot['routes']}
        for name,(identity,forward) in list(self.routes.items()):
            route=desired.get(name)
            if not route or (route['serviceUid'],route['nodePort']) != identity or not forward.ready():
                forward.close();del self.routes[name]
        acks=[]
        for name,route in desired.items():
            if route['port'] != route['nodePort']:raise ValueError('Conflicting published port')
            if name not in self.routes:
                try:self.routes[name]=((route['serviceUid'],route['nodePort']),Forward(route['port'],self.host,bind=self.bind))
                except OSError:continue
            acks.append({'serviceName':name,'serviceUid':route['serviceUid'],'nodePort':route['nodePort'],
                'listening':self.routes[name][1].ready()})
        return acks
    def close(self):
        for _,forward in self.routes.values():forward.close()
        self.routes.clear()


def main():
    path=os.environ.get('FEDOPS_H4_ROUTE_MANIFEST','').strip()
    if not path: raise ValueError('Optional forwarding disabled: set local FEDOPS_H4_ROUTE_MANIFEST explicitly')
    proxy=Proxy(None)
    try:
        while True:
            try: proxy.reconcile(read_manifest(path))
            except Exception as error:
                # Keep existing sockets during read/control-plane failure; never
                # fabricate a fresh address, readiness or business state.
                print('Service forwarding unavailable: '+type(error).__name__,flush=True)
            time.sleep(2)
    finally: proxy.close()

if __name__=='__main__':main()
