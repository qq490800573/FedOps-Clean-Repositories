# 통합 소스 출처

2026-09-30 기준, 원본 Git 이력을 중첩하지 않고 추적된 파일을 가져옴. 기존 원본 저장소는 수정하지 않음.

| 통합 경로 | 원본 | 기준 커밋 |
|---|---|---|
| `services/web` | https://github.com/minsoojo/fedops-web-onprem | `1613311e8bb2b094769aaa29494bc2525403e983` |
| `services/server` | https://github.com/minsoojo/fedops-server-onprem | `c39aa34c460d46055035d055766d002504eb7818` |
| `services/registry` | https://github.com/minsoojo/fedops-registry-onprem | `548c5fbb4e0af0883d5b76fbefc2b5caecd9c63f` |
| `services/mail-auth` | https://github.com/minsoojo/fedops-gateway-onprem | `964ede9d32ffe10ae2e35ad7551d9b4d96ccb8f4` |
| `services/web-home` | 사용자 지정 `fedops-web-1.3` 로컬 저장소 | `a2d02432f1b35859b90be636285f420263c4a11a` |
| `services/tutorial-data` | 이 저장소에서 새로 작성 (2026-10-15). `data/dataset.csv` 만 https://github.com/gachon-CCLab/FedOps-hands-on-guide 에서 복사 | `069f3ca94e7d46bc053360e190c47404424ea6ff` (데이터 원본) |
| `charts`, `profiles`, `sites`, 기존 `scripts/tests` | https://github.com/z8086486/FedOps-Helm | `d1118f813e95bf2304cac277e9cba9a1406609c0` |

기존 배포 이미지와 최신 소스 커밋은 항상 같지 않음. 이번 Platform 이미지는 위 소스에 통합 변경을 적용한 새 커밋으로 빌드함.
`charts/fedops/files/manager-network`의 기존 네트워크·로컬 저장소 호환 패치를 유지하며, Manager에 읽기 전용으로 마운트함. 이미지 내 원본과 구분해서 관리함.
각 서비스의 README·라이선스·테스트를 함께 보존함. 서비스 내부 과거 배포 문서는 원본 참고용이며, 현재 설치 방법은 루트 README와 게시된 차트 버전을 기준으로 함.
