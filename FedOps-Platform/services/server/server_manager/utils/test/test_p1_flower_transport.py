"""Isolated real Flower/PyTorch transport, NOT deployed FedOps UI E2E.

Requires an existing environment with torch/flwr. No business APIs or storage.
Two descriptor shapes use identical implementation; no task model is modified.
"""
import importlib.util
import multiprocessing as mp
import os
import queue
import socket
import time
import unittest


def server_worker(address, width, results):
    import numpy as np
    import flwr as fl
    import torch
    torch.set_num_threads(1)
    from flwr.common import ndarrays_to_parameters,parameters_to_ndarrays
    records=[];central_evaluations=[]
    def evaluate(server_round,parameters,config):
        weights=torch.tensor(parameters[0]);x=torch.ones((3,width));y=x.sum(dim=1,keepdim=True)*0.5
        loss=float(torch.nn.functional.mse_loss(x@weights.T,y))
        central_evaluations.append((server_round,loss))
        return loss,{}
    class CheckedFedAvg(fl.server.strategy.FedAvg):
        def aggregate_fit(self, server_round, fit_results, failures):
            if failures or len(fit_results)!=2:
                raise AssertionError('Both actual client FitRes are required')
            actual,metrics=super().aggregate_fit(server_round,fit_results,failures)
            arrays=parameters_to_ndarrays(actual)
            count=sum(res.num_examples for _,res in fit_results)
            for index,value in enumerate(arrays):
                expected=sum(parameters_to_ndarrays(res.parameters)[index]*res.num_examples for _,res in fit_results)/count
                np.testing.assert_allclose(value,expected,rtol=1e-6,atol=1e-6)
            records.append((server_round,[v.tolist() for v in arrays],count))
            return actual,metrics
    strategy=CheckedFedAvg(fraction_fit=1.0,fraction_evaluate=1.0,min_fit_clients=2,min_evaluate_clients=2,
        min_available_clients=2,evaluate_fn=evaluate,initial_parameters=ndarrays_to_parameters([np.zeros((1,width),dtype=np.float32)]))
    history=fl.server.start_server(server_address=address,strategy=strategy,
        config=fl.server.ServerConfig(num_rounds=2,round_timeout=30))
    results.put(('server',records,history.losses_distributed,central_evaluations))


def client_worker(address,width,client_index,results):
    os.environ['CUDA_VISIBLE_DEVICES']=''
    import numpy as np
    import torch
    import flwr as fl
    torch.set_num_threads(1)
    class Client(fl.client.NumPyClient):
        def __init__(self):
            self.model=torch.nn.Linear(width,1,bias=False)
            self.x=torch.arange(1,(client_index+2)*width+1,dtype=torch.float32).reshape(-1,width)/width
            self.y=self.x.sum(dim=1,keepdim=True)*0.5
            self.optimizer=torch.optim.SGD(self.model.parameters(),lr=0.01)
            self.fits=0;self.evaluations=0
        def get_parameters(self,config):return [self.model.weight.detach().numpy().copy()]
        def set_parameters(self,parameters):
            with torch.no_grad():self.model.weight.copy_(torch.from_numpy(parameters[0]))
        def fit(self,parameters,config):
            self.set_parameters(parameters);self.optimizer.zero_grad()
            loss=torch.nn.functional.mse_loss(self.model(self.x),self.y)
            loss.backward();self.optimizer.step();self.fits+=1
            results.put(('fit',client_index,self.fits,parameters[0].tolist()))
            return self.get_parameters({}),len(self.x),{'loss':float(loss.detach())}
        def evaluate(self,parameters,config):
            self.set_parameters(parameters);self.evaluations+=1
            loss=float(torch.nn.functional.mse_loss(self.model(self.x),self.y).detach())
            results.put(('evaluate',client_index,self.evaluations,loss))
            return loss,len(self.x),{}
    fl.client.start_client(server_address=address,client=Client().to_client(),max_retries=20,max_wait_time=75)
    results.put(('client-exit',client_index))


@unittest.skipUnless(importlib.util.find_spec('torch') and importlib.util.find_spec('flwr'),
                     'isolated transport requires an existing torch/flwr environment')
class RealFlowerTransportTests(unittest.TestCase):
    def test_two_descriptors_real_pytorch_fedavg_and_next_round(self):
        import numpy as np
        context=mp.get_context('spawn')
        for width in (2,5):
            with self.subTest(descriptor_width=width):
                listener=socket.socket();listener.bind(('127.0.0.1',0));port=listener.getsockname()[1];listener.close()
                address='127.0.0.1:'+str(port);results=context.Queue()
                processes=[context.Process(target=server_worker,args=(address,width,results))]
                processes.extend(context.Process(target=client_worker,args=(address,width,index,results)) for index in (0,1))
                messages=[];deadline=time.monotonic()+100
                try:
                    for process in processes:process.start()
                    while time.monotonic()<deadline and (any(p.is_alive() for p in processes) or len(messages)<11):
                        try:messages.append(results.get(timeout=.5))
                        except queue.Empty:
                            if all(not p.is_alive() for p in processes):break
                    for process in processes:process.join(timeout=2)
                    self.assertTrue(all(p.exitcode==0 for p in processes),[p.exitcode for p in processes])
                    server=[m for m in messages if m[0]=='server'];self.assertEqual(len(server),1)
                    self.assertEqual([entry[0] for entry in server[0][3]],[0,1,2])
                    records=server[0][1];self.assertEqual([r[0] for r in records],[1,2]);self.assertEqual(len(server[0][2]),2)
                    fits=[m for m in messages if m[0]=='fit'];self.assertEqual(len(fits),4)
                    self.assertEqual(len([m for m in messages if m[0]=='evaluate']),4)
                    self.assertEqual(len([m for m in messages if m[0]=='client-exit']),2)
                    first=np.array(records[0][1][0]);self.assertTrue(np.any(first!=0))
                    for message in fits:
                        if message[2]==2:np.testing.assert_allclose(np.array(message[3]),first)
                    self.assertFalse(np.array_equal(first,np.array(records[1][1][0])))
                finally:
                    for process in processes:
                        if process.is_alive():process.terminate();process.join(timeout=5)
                    results.close()

if __name__=='__main__':unittest.main(verbosity=2)
