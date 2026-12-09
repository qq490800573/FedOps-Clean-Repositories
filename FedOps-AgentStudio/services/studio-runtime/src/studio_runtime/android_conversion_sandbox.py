"""Linux worker-only resource/network boundary; never changes the API process."""
import ctypes
import errno
import os
import platform
import resource


def restrict_worker():
    if platform.system()!='Linux' or platform.machine()!='x86_64':
        raise RuntimeError('RUNTIME_CAPABILITY_MISMATCH')
    resource.setrlimit(resource.RLIMIT_CPU,(600,600))
    resource.setrlimit(resource.RLIMIT_AS,(8*1024**3,8*1024**3))
    resource.setrlimit(resource.RLIMIT_FSIZE,(1024**3,1024**3))
    resource.setrlimit(resource.RLIMIT_NOFILE,(256,256))
    os.umask(0o077)
    # Native seccomp BPF: enforce architecture, reject all socket creation/connect.
    # No optional dependency, no credentials or Task code are loaded here.
    class Filter(ctypes.Structure):
        _fields_=[('code',ctypes.c_ushort),('jt',ctypes.c_ubyte),('jf',ctypes.c_ubyte),('k',ctypes.c_uint)]
    class Program(ctypes.Structure):
        _fields_=[('len',ctypes.c_ushort),('filter',ctypes.POINTER(Filter))]
    rows=[(0x20,0,0,4),(0x15,1,0,0xc000003e),(0x06,0,0,0x80000000),(0x20,0,0,0)]
    for syscall in [41,42,43,44,45,46,47,49,50,53,288,299,307]:
        rows.extend([(0x15,0,1,syscall),(0x06,0,0,0x00050000|errno.EACCES)])
    rows.append((0x06,0,0,0x7fff0000))
    filters=(Filter*len(rows))(*(Filter(*x) for x in rows));program=Program(len(rows),filters)
    libc=ctypes.CDLL(None,use_errno=True)
    if libc.prctl(38,1,0,0,0)!=0 or libc.prctl(22,2,ctypes.byref(program),0,0)!=0:
        raise RuntimeError('RUNTIME_CAPABILITY_MISMATCH')
    return {'network':'seccomp-deny-sockets','cpuSeconds':600,'addressSpaceBytes':8*1024**3,'fileBytes':1024**3,'sourceExecution':'declarative-allowlist-only'}
