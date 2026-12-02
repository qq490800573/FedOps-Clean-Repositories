# F서버 연동 개발 브랜치: 다른 기기에서 로컬 컨테이너 실행

대상 브랜치: `feat/server-profiles`. Main에 병합하거나 운영 이미지를 게시하는 절차가 아니다.
서버 선택/추가와 서버별 계정 격리를 개발 중인 브랜치이며 전체 FL E2E 완료를 의미하지 않는다.

## 1. 준비

- Git, Docker Engine/Desktop, Docker Compose v2 이상. Docker 엔진을 실행한다.
- Git 저장소를 읽을 수 있는 기존 인증. 토큰을 URL이나 파일에 넣지 않는다.
- F 진입점 `http://192.9.201.220/fedops/`에 접근 가능한 LAN/VPN 경로.
  Docker는 VPN이나 SSH 터널을 자동으로 만들지 않는다. 호스트와 컨테이너 모두 접근 가능해야 한다.
- 첫 빌드는 Node/Python 이미지와 패키지를 다운로드하고 llama.cpp Python 런타임을
  컴파일하므로 시간이 걸린다. 호스트 Node/Python 설치는 필요 없다.
- CPU 기반 컨테이너 실행이다. Mac Metal/GPU 전달을 구성하지 않는다.

## 2. 브랜치 가져오기

```bash
git clone --branch feat/server-profiles --single-branch https://github.com/gachon-CCLab/FedOps-AgentStudio.git FedOps-AgentStudio-f-dev
cd FedOps-AgentStudio-f-dev
git branch --show-current
git rev-parse --short HEAD
docker version
docker compose version
```

기존 작업 디렉터리에서 강제로 브랜치를
바꾸거나 reset하지 말고 새 폴더를 사용한다. 아래 명령은 모두 저장소 루트에서 실행한다.

## 3. 로컬 이미지 빌드 및 실행

컨테이너 실행 전에 호스트의 폴더 열기 도우미를 시작한다. Docker 안에
`xdg-open`을 설치하는 방식이 아니라, Mac의 Finder 또는 Windows의 Explorer에
폴더 열기를 전달한다. Python 3.11 이상을 사용한다.

macOS/Linux (저장소 루트):

```bash
export STUDIO_F_WORKSPACE_DIR="${STUDIO_F_WORKSPACE_DIR:-$HOME/fedops-workspace-f-dev}"
mkdir -p "$STUDIO_F_WORKSPACE_DIR"
PYTHONPATH=services/studio-runtime/src python3 -m studio_runtime.folder_bridge \
  --workspace "$STUDIO_F_WORKSPACE_DIR" \
  --token-file "$PWD/.runtime/f-folder-opener-token" \
  --host 0.0.0.0 --port 5603 --daemon \
  --pid-file "$PWD/.runtime/f-folder-opener.pid" \
  --log-file "$PWD/.runtime/f-folder-opener.log"
```

Windows PowerShell:

```powershell
$env:STUDIO_F_WORKSPACE_DIR = "$env:USERPROFILE/fedops-workspace-f-dev"
$env:PYTHONPATH = "services/studio-runtime/src"
python -m studio_runtime.folder_bridge --workspace $env:STUDIO_F_WORKSPACE_DIR --token-file "$PWD/.runtime/f-folder-opener-token" --host 0.0.0.0 --port 5603 --daemon --pid-file "$PWD/.runtime/f-folder-opener.pid" --log-file "$PWD/.runtime/f-folder-opener.log"
```

도우미는 지정된 Workspace 내부 폴더만 열며 인증 토큰을 사용한다. 토큰 내용은
공유하지 않는다. 생성된 토큰 파일을 컨테이너에 읽기 전용으로 연결하므로 도우미를
먼저 시작해야 한다. 신뢰할 수 없는 네트워크에서는 호스트 방화벽으로 도우미 포트의
외부 접근을 차단한다. 호스트 재부팅 후 도우미를 다시 실행한다.
Workspace를 바꿀 때는 도우미도 같은 경로로 재시작해야 한다.

```bash
docker compose -f compose.f-onprem.dev.yml config --quiet
docker compose -f compose.f-onprem.dev.yml build --pull
docker compose -f compose.f-onprem.dev.yml up -d --no-build
docker compose -f compose.f-onprem.dev.yml ps
docker compose -f compose.f-onprem.dev.yml logs --tail=80 studio-api
```

- 로컬 이미지: `fedops-agent-studio-f-dev:local` (레지스트리에 push하지 않음)
- 웹: `http://127.0.0.1:24379`
- Agent Serving: `127.0.0.1:24500–24599`
- 호스트 Workspace: `~/fedops-workspace-f-dev`
- uv 캐시: 이 Compose 프로젝트 전용 named volume
- 세션 쿠키: `fedops_studio_f_dev_session`

이 Compose는 단독으로 사용한다. `compose.dev.yml`과 합치지 않는다.
UI/API/Runtime 모두 이미지에 포함되며 소스 bind mount는 하지 않는다.
소스 변경 후에는 다시 build하고 up해야 한다. 포트는 loopback에만 공개한다.
기존 native preview가 24379를 쓰면 먼저 종료하거나 포트를 변경한다.

Linux/macOS에서 경로/포트를 바꾸려면 실행 전 다음과 같이 설정한다.

```bash
export STUDIO_F_WORKSPACE_DIR="$HOME/fedops-workspace-f-dev"
export STUDIO_F_PORT=24379
mkdir -p "$STUDIO_F_WORKSPACE_DIR"
```

Windows PowerShell에서는 HOME 기본값에 의존하지 말고 다음을 설정한다.

```powershell
$env:STUDIO_F_WORKSPACE_DIR = "$env:USERPROFILE/fedops-workspace-f-dev"
$env:STUDIO_F_PORT = "24379"
New-Item -ItemType Directory -Force $env:STUDIO_F_WORKSPACE_DIR
```

각 기기에서 자기 CPU 아키텍처에 맞게 빌드한다. AMD64/ARM64 모두에서 실제 빌드가
검증됐다고 가정하지 않는다. 다른 OS/아키텍처의 Task `.venv`는 복사해 재사용하지 않는다.

## 4. F서버 추가 및 로그인

로그인 화면에서 `Add server`를 선택한다.

- Name: `F-server FedOps`
- Web URL: `http://192.9.201.220/fedops/` (`/fedops` 포함)
- 신뢰할 수 있는 테스트 네트워크에서만 HTTP 허용을 명시적으로 체크한다.

추가한 F서버를 선택하고 **F서버의 FedOps 계정**으로 로그인한다.
SSH/Linux 계정이나 Main 계정이 자동으로 공유되는 것은 아니다.
Main 서버 항목도 표시되므로 로그인 전 선택한 이름과 주소를 확인한다.
서버를 추가하는 것은 연결 성공 검사가 아니며, 기존 Main으로 자동 우회하지 않는다.

기존 `*.fedops.test` hosts 설정은 IP 경로 방식에서는 필요 없다.
HTTP는 암호화되지 않는다. 인터넷에 Studio나 F HTTP 인증 경로를 공개하지 않는다.

## 5. 확인

Studio 자체 상태(외부 F서버 연결 성공을 뜻하지 않음):

```bash
docker compose -f compose.f-onprem.dev.yml exec -T studio-api python -c "import urllib.request; print(urllib.request.urlopen('http://127.0.0.1:24368/api/v1/health', timeout=5).status)"
```

컨테이너에서 F Web 네트워크 접근 확인(인증 정보 전송 없음):

```bash
docker compose -f compose.f-onprem.dev.yml exec -T studio-api python -c "import urllib.request; print(urllib.request.urlopen('http://192.9.201.220/fedops/', timeout=10).status)"
```

실제 기능은 별도로 확인한다: F 로그인 → F Task 목록 → Workspace 열기 → 환경 Sync →
Participation Readiness → FL 참여. Web 200/health 정상만으로 전체 연결 성공을 판정하지 않는다.
FL은 F서버가 알려주는 Manager/집계 서버 주소·포트에 컨테이너가 접근할 수 있어야 한다.

호스트 폴더를 여는 helper는 이 Compose에 포함하지 않는다. 파일 관리자로 호스트 Workspace를
직접 연다. 새 기기에 기존 계정·서버 목록·데이터를 자동 복제하지 않는다. 서버 목록은 Workspace의
`.fedops-studio/servers.json`에 저장된다. 기존 Workspace를 백업·이관할 때는 device-account-key와
서버 메타데이터도 보존해야 하며 실행 중인 Workspace를 두 인스턴스가 공유하면 안 된다.

## 6. 업데이트와 종료

로컬 변경이 없는지 확인한 뒤:

```bash
git status --short
git pull --ff-only
docker compose -f compose.f-onprem.dev.yml build --pull
docker compose -f compose.f-onprem.dev.yml up -d --no-build
```

변경사항이 있거나 pull이 실패하면 강제로 덮어쓰지 않는다.
이미지 갱신은 실행 중인 Agent/FL 프로세스를 중단하므로 먼저 UI에서 종료한다.

```bash
docker compose -f compose.f-onprem.dev.yml down
```

컨테이너만 내리며 Workspace와 캐시는 유지된다. `down -v`는 캐시 볼륨도 삭제하므로
일반 종료에는 사용하지 않는다. Workspace 삭제는 별도의 데이터 삭제 작업이다.

## 검증 기록 (2026-09-21)

- Node 22에서 UI typecheck/production build 통과.
- API/Runtime/launcher pytest: 210 passed, 25 subtests passed. Python compile 검사 통과.
- Docker Compose 설정 검증 및 로컬 Linux ARM64 이미지 빌드 성공.
- 별도 임시 Workspace/24380 포트에서 컨테이너 healthy, Web 정적 UI와 서버 선택 UI 포함,
  서버 추가/조회, HTTP opt-in 거부/허용, 재시작 후 프로필 유지 확인.
- llama_cpp import 성공. 실제 LLM 추론 및 학습 실행 검증은 아님.
- 테스트 시점 호스트에서 F IP 접속은 타임아웃. F 로그인/전체 FL E2E, 다른 기기의
  AMD64/Windows 실행은 이번 검증에 포함되지 않음.
