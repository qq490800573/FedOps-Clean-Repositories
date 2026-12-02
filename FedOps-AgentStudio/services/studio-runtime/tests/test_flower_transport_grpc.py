"""Real gRPC protocol check; never joins or trains a Flower client."""
import ast
from concurrent.futures import ThreadPoolExecutor
import importlib.util
import json
from pathlib import Path
import socket
import subprocess
import sys
import unittest

@unittest.skipUnless(importlib.util.find_spec('grpc'),'existing grpcio environment required')
class RealGrpcPreflightTests(unittest.TestCase):
    def test_two_grpc_servers_and_a_tcp_listener_do_not_create_clients(self):
        import grpc
        path=Path(__file__).resolve().parents[1]/'src/studio_runtime/flower_transport.py'
        tree=ast.parse(path.read_text())
        program=next(n.value.value for n in tree.body if isinstance(n,ast.Assign) and any(isinstance(x,ast.Name) and x.id=='GRPC_PROBE_PROGRAM' for x in n.targets))
        joins=[];servers=[]
        def join(request,context):
            joins.append(True);context.abort(grpc.StatusCode.INTERNAL,'Probe must never Join')
        try:
            for _ in range(2):
                server=grpc.server(ThreadPoolExecutor(max_workers=2))
                server.add_generic_rpc_handlers((grpc.method_handlers_generic_handler('flwr.proto.FlowerService',{'Join':grpc.stream_stream_rpc_method_handler(join)}),))
                port=server.add_insecure_port('127.0.0.1:0');server.start();servers.append(server)
                probe=subprocess.run([sys.executable,'-B','-c',program,'127.0.0.1:'+str(port),'1'],capture_output=True,text=True,timeout=4)
                self.assertEqual(json.loads(probe.stdout)['state'],'grpc-ready')
            with socket.socket() as listener:
                listener.bind(('127.0.0.1',0));listener.listen()
                probe=subprocess.run([sys.executable,'-B','-c',program,'127.0.0.1:'+str(listener.getsockname()[1]),'1'],capture_output=True,text=True,timeout=4)
                self.assertEqual(json.loads(probe.stdout)['state'],'transport-unreachable')
            self.assertEqual(joins,[])
        finally:
            for server in servers:server.stop(0).wait()
