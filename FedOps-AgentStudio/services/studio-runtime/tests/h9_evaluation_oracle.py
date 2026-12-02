"""Read-only actual Source evaluation, synthetic tensors; no business operation."""
import ast,json,math
from pathlib import Path
from collections.abc import Iterable
import torch
from torch import nn
from studio_runtime.evaluation_contract import derive_evaluation_contract,PATH
root=Path('/source');contract=derive_evaluation_contract(root,[1])
node=next(n for n in ast.parse((root/PATH).read_text()).body if isinstance(n,ast.FunctionDef) and n.name=='evaluate_model')
namespace={'torch':torch,'nn':nn,'Iterable':Iterable,'math':math,'emit_evaluation_metrics':lambda **kw:None}
exec(compile(ast.Module(body=[node],type_ignores=[]),str(root/PATH),'exec'),namespace)
predictions=torch.tensor([[9.],[12.],[20.]],dtype=torch.float32);targets=torch.tensor([[2.],[10.],[1.]],dtype=torch.float32)
loss,primary,extra=namespace['evaluate_model'](nn.Identity(),[(predictions[:2],targets[:2]),(predictions[2:],targets[2:])],device=torch.device('cpu'))
result={'contract':contract,'prediction':predictions.tolist(),'target':targets.tolist(),'expected':{'mse':loss,'accuracy':primary,**extra},'oracle':'actual Source evaluate_model AST; CPU PyTorch; synthetic tensor-only data; no business training'}
Path('/output/evaluation-oracle.json').write_text(json.dumps(result,indent=2));print(json.dumps(result,indent=2))
