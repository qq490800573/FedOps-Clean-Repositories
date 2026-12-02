# 운영 배포 (ccl.gachon.ac.kr)

홈페이지는 `/fedops/`, FedOps-Web(Console)은 `/fedops/console/` 아래에서 서빙한다.
도메인 루트(`/`)와 이전 루트 경로(`/blog` 등)는 홈페이지 nginx가 `/fedops/...`로, 이전 Console 주소(`/fedops/task`, `/fedops/registry/...`, `/fedops/login` …)는 `/fedops/console/...`로 **302** 리다이렉트한다(`nginx.conf`). API `/fedops/api`와 `/socket.io`는 그대로다.

라우팅은 `ingress-nginx` 네임스페이스의 `https-ingress`(ingress class `nginx`, LB `192.168.10.13`, controller v1.10.0)가 담당한다. 서버 작업 사본은 `/home/ccl/kubernetes/yamls/fedops/fedops-web-home/`.
FedOps2(`fedops2-dev`, class `nginx-fedops2`)와는 컨트롤러가 분리돼 있어 이 작업의 영향을 받지 않는다.

| 파일 | 상태 |
| --- | --- |
| `fedops-web-home.yaml` | **목표**: `fedops` ns Deployment(Harbor 이미지, SHA 고정, Console 링크 `/fedops/console/task`)·ClusterIP Service·`ingress-nginx` ns ExternalName |
| `https-ingress.yaml` | **목표**: `/`·`/fedops` → 홈페이지, `/fedops/console`·`/socket.io`·`/ws` → Console 프론트엔드, `/fedops/api`·`/backend` → 백엔드 |
| `fedops-web-home.rollback.yaml` | 한 단계 전: 이미지 `588119e…`(루트 `/` 기준), Console 링크 `/fedops/task` (2026-09-28 live) |
| `https-ingress.rollback.yaml` | 한 단계 전: `/` → 홈페이지, `/fedops` → Console (2026-09-28 live, generation 36) |
| `https-ingress.pre-split.yaml` | 최초 상태: `/` → Console (2026-09-27 live, generation 35) |

`deployments/` 변경은 이미지 빌드를 일으키지 않는다(`harbor.yml`의 `paths-ignore`). 롤백 기준 커밋은 태그 `pre-fedops-base-path`(이 저장소), `pre-console-base-path`(FedOps-Web).

## /fedops 기준 경로 전환 (2026-09)

순서가 중요하다. Console을 먼저 새 경로로 올리고(옛 주소는 앱 안 `LegacyConsoleRedirect`가 받는다), 그다음 홈페이지 이미지와 인그레스를 연달아 바꾼다. 이 순서면 어느 시점에도 Console이 끊기지 않는다.

0. **준비** — `/fedops` 기준 첫 이미지는 `80409e0…`(#6 머지 커밋, 2026-09-28). 현재 `fedops-web-home.yaml`은 `2b67e35…`(#8 둥근 아이콘, 2026-09-29). 서버 사본 갱신 후 확인

   ```bash
   kubectl diff -f fedops-web-home.yaml
   kubectl diff -f https-ingress.yaml      # /fedops 의 backend만 home 으로 바뀌어야 한다
   ```

1. **백업**

   ```bash
   T=$(date +%Y%m%d-%H%M%S); B=/home/ccl/kubernetes/backups
   kubectl get ingress https-ingress -n ingress-nginx -o yaml > $B/https-ingress.$T.yaml
   kubectl get deploy fedops-web-home fedops-web-frontend -n fedops -o yaml > $B/fedops-web-deploys.$T.yaml
   ```

2. **Console** — FedOps-Web의 Console 경로 PR을 `main`에 머지한 **직후** probe 경로를 바꾼다. patch가 곧 재시작이며, 파드가 `main`을 새로 클론한다(수 분). 새 파드가 Ready가 될 때까지 기존 파드가 서비스한다(`maxUnavailable: 0`)

   ```bash
   kubectl patch deploy fedops-web-frontend -n fedops --type=json -p='[
     {"op":"replace","path":"/spec/template/spec/containers/0/startupProbe/httpGet/path","value":"/fedops/console/"},
     {"op":"replace","path":"/spec/template/spec/containers/0/readinessProbe/httpGet/path","value":"/fedops/console/"}]'
   kubectl rollout status deploy/fedops-web-frontend -n fedops --timeout=15m
   ```

   확인: `https://ccl.gachon.ac.kr/fedops/console/task` 화면, `/fedops/task` → `/fedops/console/task`(앱 안 리다이렉트)

3. **홈페이지 이미지 → 인그레스** (연달아 실행)

   ```bash
   kubectl apply -f fedops-web-home.yaml
   kubectl rollout status deploy/fedops-web-home -n fedops
   kubectl apply -f https-ingress.yaml
   ```

4. **확인**

   | 요청 | 기대 |
   | --- | --- |
   | `/` | 302 → `/fedops/` → 홈페이지 |
   | `/fedops/` | 홈페이지, Go to Console → `/fedops/console/task` |
   | `/fedops/task`, `/fedops/registry/<h>/<s>?tab=files`, `/fedops/login`, `/fedops/register` | 302 → `/fedops/console/...` (쿼리 유지) |
   | `/fedops/console/login` | 로그인 후 원래 화면으로 복귀 |
   | `/fedops/api/health`, `/socket.io/?EIO=4&transport=polling` | 200 |
   | `/blog` | → `/fedops/blog` → fedops-publications |
   | Task 상세 모니터링 | 실시간 갱신 |

## 새 버전 배포

`main` push → Actions가 `ccl.gachon.ac.kr:40014/fedops1/fedops-web:<sha>`를 올린다. `fedops-web-home.yaml`의 `image` 태그를 그 SHA로 바꿔 커밋하고 apply한다.

```bash
kubectl apply -f deployments/fedops-web-home.yaml
kubectl get deploy fedops-web-home -n fedops -o jsonpath='{.spec.template.spec.containers[0].image}'
```

## 롤백

리다이렉트가 모두 302라 브라우저 캐시에 남지 않는다. 위에서부터 필요한 만큼만 되돌린다.

| 단계 | 명령 | 결과 |
| --- | --- | --- |
| R1 인그레스 | `kubectl apply -f https-ingress.rollback.yaml` | `/fedops/*` → Console. 새 Console도 옛 주소를 `LegacyConsoleRedirect`로 받으므로 동작한다(수 초) |
| R2 홈페이지 | `kubectl apply -f fedops-web-home.rollback.yaml` | 홈페이지가 루트(`/`)로, Console 링크 `/fedops/task` |
| R3 Console | FedOps-Web `main`에서 경로 PR을 revert(또는 태그 `pre-console-base-path`로 되돌림) → probe를 `/fedops/`로 patch(재시작) | Console이 `/fedops/*` 로 복귀. R1·R2만으로도 서비스는 동작하므로 필요할 때만 |
| 최초 상태 | `kubectl apply -f https-ingress.pre-split.yaml` 후 `kubectl delete -f fedops-web-home.rollback.yaml` | 홈페이지 분리 이전 |

R3 probe 되돌리기:

```bash
kubectl patch deploy fedops-web-frontend -n fedops --type=json -p='[
  {"op":"replace","path":"/spec/template/spec/containers/0/startupProbe/httpGet/path","value":"/fedops/"},
  {"op":"replace","path":"/spec/template/spec/containers/0/readinessProbe/httpGet/path","value":"/fedops/"}]'
```
