# Agent 빌드 버전과 Serving

## 사용 방법

1. Agent Builder에서 모델을 선택·검증하고 Build한다. 새 빌드는 `r1`, `r2`처럼 별도로 저장된다.
2. Agents 상단의 **Build version**에서 실행할 버전과 생성 시각을 확인한다.
3. 버전을 바꾸려면 Serving API를 먼저 끈다. 버전 선택 후 Test를 수행하고 API를 다시 켠다.
4. 버전 변경 시 Serving Data Source와 직접 Tool 호출 허용 설정은 초기화된다. 필요한 로컬 데이터와 권한을 다시 등록한다. API 토큰도 새로 발급된다.

새 빌드는 기존 선택을 자동으로 바꾸지 않는다. 이전 버전으로 돌아갈 때도 같은 절차를 따른다. 선택한 빌드에는 Base LLM 선택, Tool 모델 버전, 코드, Harness가 함께 묶인다. 개별 파일을 서로 다른 빌드에서 혼합하지 않는다.

## 보관과 실행

- 계정별 `.local-data/agents/builds/<agentId>/rN/components/`에 Task 실행 코드·설정과 선택한 Initial/Global Model을 복사한다. Federated Task LLM에도 동일하게 적용한다.
- 복사는 임시 디렉터리에서 검증 후 원자적으로 완료한다. 실패하면 새 빌드가 등록되지 않는다.
- Serving의 Tool 추론과 `data-source` 샘플 변환 모두 같은 빌드의 코드와 `uv.lock`을 사용한다. 최초 실행 시 빌드별 Python 환경 준비 시간이 필요할 수 있다.
- Workspace를 수정하거나 새 Global Model을 받아도 보관된 빌드는 바뀌지 않는다. 추적된 코드·모델의 해시가 달라지면 실행을 차단한다. 실행 중 새로 생긴 캐시 파일은 Workspace 변경으로 오인하지 않는다.
- 코드/설정 형식(`.py`, `.pyi`, `.toml`, `.lock`, `.json`, `.yaml`, `.yml`, requirements, `.python-version`)을 보관한다. 프로젝트의 데이터·출력 폴더, `.venv`, 관리 캐시, `.env` 등 숨김 파일은 제외한다. 커스텀 비코드 리소스에 의존하는 Task는 이 패키징 범위와 실제 실행을 확인해야 한다.
- 연결된 Task Data는 기존 로컬 데이터 폴더에서 읽으며 빌드에 복사하거나 업로드하지 않는다. 데이터 내용 자체는 빌드 버전으로 고정되지 않는다.
- Hugging Face 모델은 기존 버전별 모델 캐시 경로를 사용한다. 이번 변경의 실행 스냅샷 대상은 Workspace에서 가져오는 Task 모델이다.

## 기존 빌드

`Legacy · Workspace linked`는 실행 스냅샷 도입 전 빌드다. 과거 코드가 남아 있다는 보장이 없으므로 현재 Workspace로 과거 빌드를 자동 재구성하지 않는다. 기존 무결성 검사를 유지하며, 충돌 시 Builder에서 구성요소를 다시 선택하고 새 빌드를 만든 후 그 버전을 선택한다.

## 원인과 검증 범위

기존 구현은 빌드에 JSON 참조만 저장하고 요청 시 원본 Workspace 전체 fingerprint를 비교했다. 데이터 어댑터가 요청 중 프로젝트에 캐시 파일을 생성하면 사용자의 직접 편집 없이도 `changed after selection`이 발생할 수 있었다. 이 경로는 재현 테스트로 확인했다. 사용자 TAVR 컴퓨터에서 실제 어떤 파일이 변경됐는지는 해당 기기의 파일/로그 없이는 특정하지 않는다.

회귀 테스트는 Workspace 편집·삭제, 어댑터 캐시 생성, 직접 입력/로컬 데이터 `/chat`, 선택 모델 보존, 스냅샷 손상 차단, 버전 전환 차단·선택 유지·롤백을 다룬다. HTTP 통합 테스트는 실제 uv/Tool 프로세스를 실행하며 외부 LLM 응답만 테스트 대역으로 처리한다.
