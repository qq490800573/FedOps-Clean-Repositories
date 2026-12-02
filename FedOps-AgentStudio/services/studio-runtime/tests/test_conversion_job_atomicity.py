import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from studio_runtime.jobs import WorkspaceRunManager

class OperationAtomicityTests(unittest.TestCase):
    def test_project_job_creation_is_atomic(self):
        manager=WorkspaceRunManager();finish=threading.Event()
        def start(_):
            try:
                return manager.start_operation(kind='fixture',local_project_id='p',namespace='a',command='fixture',operation=lambda run:finish.wait(5))
            except RuntimeError: return None
        try:
            with ThreadPoolExecutor(max_workers=12) as pool: results=list(pool.map(start,range(12)))
            self.assertEqual(sum(r is not None for r in results),1)
        finally: finish.set()
    def test_accounts_have_separate_active_jobs(self):
        manager=WorkspaceRunManager();finish=threading.Event()
        try:
            runs=[manager.start_operation(kind='fixture',local_project_id='p',namespace=ns,command='fixture',operation=lambda run:finish.wait(5)) for ns in ('a','b')]
            self.assertNotEqual(runs[0]['runId'],runs[1]['runId'])
        finally: finish.set()
    def test_recording_completed_history_does_not_block_active_job(self):
        manager=WorkspaceRunManager();finish=threading.Event()
        try:
            manager.start_operation(kind='fixture',local_project_id='p',namespace='a',command='fixture',operation=lambda run:finish.wait(5))
            completed=manager.record_completed(kind='history',local_project_id='p',namespace='a',command='history',output='history')
            self.assertEqual(completed['status'],'succeeded')
        finally: finish.set()

if __name__=='__main__': unittest.main()
