# 운영 배포 (ccl.gachon.ac.kr/tutorial/)

운영 `ccl.gachon.ac.kr` 는 이 레포의 Helm 차트로 설치된 곳이 아니다. 연구실 클러스터(CCL-D-Server)에
매니페스트를 `kubectl apply` 로 올린다. 규칙은 연구실 문서 `docs/conventions/kubernetes-conventions.md` 를 따른다.
(차트의 `tutorial.enabled` 는 이 레포의 Helm 으로 새로 설치하는 환경용이다.)

`tutorial-data.yaml` 하나에 네 리소스가 있다. **모두 새로 만드는 것이고 기존 리소스는 바꾸지 않는다.**

| 리소스 | 내용 |
|---|---|
| `fedops/Deployment fedops-tutorial` | 이미지 `docker.io/gachonccl/fedops-tutorial@sha256:492ff6f5…`(공개, digest 고정), 비루트·읽기 전용 루트, `/data`·`/tmp` emptyDir, replicas 1·Recreate |
| `fedops/Service fedops-tutorial-service` | ClusterIP 80 → 8020 |
| `ingress-nginx/Service headless-to-fedops-tutorial-service` | ExternalName → 위 Service (기존 `headless-to-*` 와 같은 방식) |
| `ingress-nginx/Ingress fedops-tutorial-ingress` | `ccl.gachon.ac.kr` `/tutorial` Prefix 전용, class `nginx`, TLS `letsencrypt-prod` 재사용 |

공유 `https-ingress` 는 바꾸지 않는다. `/tutorial` 은 그 `/` 보다 긴 경로라 ingress-nginx 가 이 Ingress 를 고른다
(`fedops-artifact-upload-ingress` 등이 이미 같은 방식). cert-manager 주석은 달지 않는다 — 인증서는 `https-ingress` 가 관리한다.

## 적용

서버 작업 사본: `/home/ccl/kubernetes/yamls/fedops/fedops-tutorial/tutorial-data.yaml`

```bash
kubectl apply --dry-run=server -f tutorial-data.yaml   # 경고 없는지
kubectl diff -f tutorial-data.yaml                      # 네 리소스 모두 새로 생김(+)만 나와야 한다
kubectl apply -f tutorial-data.yaml
kubectl rollout status deploy/fedops-tutorial -n fedops --timeout=180s
kubectl get deploy fedops-tutorial -n fedops -o jsonpath='{.spec.template.spec.containers[0].image}'
```

## 확인

| 요청 | 기대 |
|---|---|
| `https://ccl.gachon.ac.kr/tutorial/healthz` | `{"ok":true}` |
| `https://ccl.gachon.ac.kr/tutorial` | 302 → `/tutorial/` |
| `https://ccl.gachon.ac.kr/tutorial/` | 영어 페이지 "FedOps Tutorial Data" |
| `POST /tutorial/api/codes` → 같은 코드로 `POST …/dataset` 4번 | 200·200·200·409, 파일 이름 `dataset_<코드>_<1|2|3>.csv` |
| `https://ccl.gachon.ac.kr/fedops/`, `/fedops/console/`, `/fedops/api/health` | 이전과 같음 |

## 되돌리기

```bash
kubectl delete -f tutorial-data.yaml
```

새 리소스만 지우므로 다른 서비스에 영향이 없다. `/tutorial/` 은 다시 홈페이지의 기본 리다이렉트(`/fedops/tutorial/`)로 돌아간다.

## 이미지 갱신

`services/tutorial-data` 가 main 에 머지되면 Actions 가 `gachonccl/fedops-tutorial` 을 새 digest 로 게시한다.
GitHub Release 의 `images.yaml` 또는 Actions 의 `digest-tutorial` 아티팩트에서 digest 를 확인해 위 `image:` 의 digest 만 바꾸고 다시 적용한다.
Recreate 라 바꾸는 동안 수 초 끊기고, 진행 중인 코드는 사라진다(새 코드 발급으로 대응).
