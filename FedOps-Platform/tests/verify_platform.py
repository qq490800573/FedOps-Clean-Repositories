"""Platform integration contracts; offline only."""
import unittest
from verify_profiles import render, ROOT

class Platform(unittest.TestCase):
    def test_external_mail_has_no_gateway_redis_or_smtp_secret(self):
        docs = render('kakaocloud-multi-node', ['smtp.host='])
        deployments = [d for d in docs if d['kind'] == 'Deployment']
        self.assertEqual(len(deployments), 9)
        self.assertNotIn('fedops-gateway', [d['metadata']['name'] for d in deployments])
        self.assertNotIn('fedops-gateway-service', [d['metadata']['name'] for d in docs])
        self.assertNotIn('fedops-smtp', str(docs))
        backend = next(d for d in docs if d['kind']=='ConfigMap' and d['metadata']['name']=='fedops-backend')['data']
        self.assertEqual(backend['EMAIL_VERIFICATION_TRANSPORT'], 'fedops-web')
        self.assertEqual(backend['EMAIL_VERIFICATION_BASE_URL'], 'https://ccl.gachon.ac.kr/fedops/api')

    def test_internal_mail_is_explicit(self):
        docs = render(values=['emailVerification.mode=internal'])
        self.assertIn('fedops-gateway', [d['metadata']['name'] for d in docs if d['kind']=='Deployment'])
        render(values=['emailVerification.mode=internal', 'smtp.host='], success=False)
        render(values=['emailVerification.baseUrl=http://insecure.test'], success=False)

    def test_home_console_api_order(self):
        docs = render('kakaocloud-single-node')
        routes = next(d for d in docs if d['kind']=='VirtualService' and d['metadata']['name']=='fedops-web')['spec']['http']
        names = [r['name'] for r in routes]
        self.assertLess(names.index('backend'), names.index('console'))
        self.assertEqual(names[-1], 'home')
        console = next(r for r in routes if r['name']=='console')
        self.assertIn({'uri': {'prefix': '/fedops/console/'}}, console['match'])
        home = next(d for d in docs if d['kind']=='ConfigMap' and d['metadata']['name']=='fedops-home')['data']
        self.assertTrue(home['FEDOPS_CONSOLE_URL'].endswith(':30080/fedops/console/task'))

    def test_tutorial_api_is_opt_in(self):
        docs = render('kakaocloud-single-node')
        self.assertNotIn('fedops-tutorial', [d['metadata']['name'] for d in docs])
        routes = next(d for d in docs if d['kind']=='VirtualService' and d['metadata']['name']=='fedops-web')['spec']['http']
        self.assertNotIn('tutorial', [r['name'] for r in routes])

    def test_tutorial_api_route_and_storage(self):
        for profile in ['kakaocloud-single-node', 'onpremise-multi-node']:
            with self.subTest(profile=profile):
                docs = render(profile, ['tutorial.enabled=true'])
                routes = next(d for d in docs if d['kind']=='VirtualService' and d['metadata']['name']=='fedops-web')['spec']['http']
                names = [r['name'] for r in routes]
                self.assertEqual(names[-2:], ['tutorial', 'home'])
                tutorial = routes[-2]
                self.assertIn({'uri': {'prefix': '/tutorial/'}}, tutorial['match'])
                self.assertNotIn('rewrite', tutorial)
                self.assertEqual(tutorial['route'][0]['destination']['host'], 'fedops-tutorial-service.test.svc.cluster.local')
                deployment = next(d for d in docs if d['kind']=='Deployment' and d['metadata']['name']=='fedops-tutorial')
                pod = deployment['spec']['template']['spec']
                self.assertEqual(deployment['spec']['replicas'], 1)
                self.assertEqual(pod['volumes'], [{'name': 'codes', 'emptyDir': {'sizeLimit': '256Mi'}}])
                container = pod['containers'][0]
                self.assertEqual(container['image'], 'example.invalid/fedops/tutorial:static-check')
                self.assertEqual(container['volumeMounts'], [{'name': 'codes', 'mountPath': '/data'}])
                self.assertFalse(pod['automountServiceAccountToken'])
                self.assertNotIn('env', container)  # no secrets
                config = next(d for d in docs if d['kind']=='ConfigMap' and d['metadata']['name']=='fedops-tutorial')['data']
                self.assertEqual(config, {'PORT': '8020', 'DB_PATH': '/data/codes.db', 'CODE_TTL_HOURS': '24'})
                self.assertTrue(any(d['kind']=='Service' and d['metadata']['name']=='fedops-tutorial-service' for d in docs))
        render(values=['tutorial.enabled=true', 'tutorial.codeTtlHours=0'], success=False)

    def test_no_auto_deploy_workflow(self):
        workflow = (ROOT/'.github/workflows/platform.yml').read_text()
        for command in ['kubectl ', 'helm upgrade', 'helm install', 'KUBECONFIG']:
            self.assertNotIn(command, workflow)

if __name__ == '__main__': unittest.main(verbosity=2)
