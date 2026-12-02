# tutorial-data — FedOps 튜토리얼 데이터 배포 API

FedOps 튜토리얼에서 참여자 3명(Task Owner 포함)이 **서로의 데이터를 모르는 채로** 각자 자기 몫의
`dataset.csv` 를 받게 하는 작은 API. 데이터는 Breast Cancer Wisconsin(569행, `target` 0=benign·1=malignant)이다.

- 코드를 발급받고, 그 코드로 처음 요청하면 데이터를 **새로 무작위 3분할**해 하나를 준다.
- 같은 코드의 2·3번째 요청에는 남은 몫을 차례로 주고, 4번째는 거절(409)한다.
- 분할 결과는 **첫 요청 후 24시간**만 보관하고 지운다. 발급만 한 코드는 발급 후 24시간.
- 응답에는 받은 사람 자신의 몫과 그 행 수만 담는다. 다른 몫의 크기·클래스 비율은 내보내지 않는다.
- 파일을 잃어버리면 같은 몫을 다시 받을 방법은 없다. 새 코드로 셋이 다시 받는다.

| 이미지 | Helm 역할 | 포트 | 경로 |
|---|---|---|---|
| `gachonccl/fedops-tutorial` | `tutorial` (기본 꺼짐, `tutorial.enabled=true`) | 8020 | `/tutorial/` (웹 페이지), `/tutorial/api/` |

**배포 방식은 두 가지다.**

- **운영 `ccl.gachon.ac.kr`**: Helm 설치가 아니다. [`deployments/`](deployments/README.md) 의 매니페스트를 `kubectl apply` 로 올린다.
- **이 레포의 Helm 차트로 새로 설치하는 환경**: `tutorial.enabled=true` 로 켠다.

## 웹 페이지

`https://ccl.gachon.ac.kr/tutorial/` (로컬 `http://localhost:8020/tutorial/`). 외부 리소스 없는 영어 HTML 한 장(`app/static/index.html`).
FedOps 브랜드 테마(레포 `theme/README.md`: Primary `#006CEF`, 캔버스 `#FAFAFB`, 모서리 4)를 따르고, 상단·파비콘에 Console 과 같은 FedOps 아이콘(`app/static/fedops_icon.png`)을 쓴다.
API 오류 메시지(`detail`)는 이 페이지에 그대로 보이므로 영어다.

- **코드 발급**: 진행자가 누르면 코드가 크게 뜨고, 코드·링크 복사 버튼이 있다. 링크는 `/tutorial/?code=XXXX-XXXX` 형태로, 열면 코드가 채워진다(여는 것만으로는 몫이 소모되지 않는다).
- **내 데이터 받기**: 코드를 넣고 누르면 POST 로 받아 `dataset_<코드>_<몇 번째>.csv`(예: `dataset_K7QF-3MZD_2.csv`)로 저장한다. Studio 에 넣을 때 `dataset.csv` 로 이름을 바꾼다. 요청 중에는 버튼을 잠가서 연타로 몫 두 개를 쓰지 않게 한다.

## API

```bash
# 코드 발급
curl -X POST https://ccl.gachon.ac.kr/tutorial/api/codes
# {"code":"K7QF-3MZD","expires_at":"2026-10-16T07:00:00+00:00"}

# 내 몫 받기 (요청한 순서대로 1·2·3번째 몫)
curl -X POST -OJ -D - https://ccl.gachon.ac.kr/tutorial/api/codes/K7QF-3MZD/dataset
# -OJ: 서버가 정한 이름 dataset_K7QF-3MZD_<1|2|3>.csv 로 저장
# 헤더: X-Rows(내 몫 행 수), X-Remaining(남은 몫 수), X-Expires-At

# 남은 몫 수
curl https://ccl.gachon.ac.kr/tutorial/api/codes/K7QF-3MZD
```

| 상태 | 뜻 |
|---|---|
| 404 | 없는 코드이거나 보관 기한이 지났다 |
| 409 | 이 코드의 3몫을 모두 나눠 줬다 |

코드는 대소문자·하이픈을 가리지 않는다. 데이터 받기는 POST 다(부를 때마다 몫이 소모되므로 링크 미리보기 등이 몫을 먹지 않게).

## 분할

`app/split.py`. 클래스마다 행을 `Dir(α·1₃)` 비율로 세 몫에 나누고(α 는 코드마다 0.5~5 로그균등), 전체의 70~100% 만 쓴다.
몫마다 50행 이상·클래스당 10행 이상이 될 때까지 다시 뽑는다(Readiness 클래스당 3행 + Task 의 test/validation 0.2 분할 여유).

## 개발

```bash
python3.12 -m venv .venv && .venv/bin/pip install -r requirements.lock -r requirements-test.txt
.venv/bin/python -m unittest discover -s tests -v
.venv/bin/python -m app.main          # http://localhost:8020/tutorial/docs
```

환경변수: `DATASET_PATH`, `LABEL_COLUMN`(target), `DB_PATH`(이미지 기본 `/data/codes.db`), `CODE_TTL_HOURS`(24),
`PURGE_INTERVAL_SECONDS`(600), `PORT`(8020).

저장소는 SQLite 하나(행 번호만 저장, 코드당 수 KB)라 Deployment 는 replicas 1 이다. 클러스터에서는 emptyDir 을 쓰므로
파드가 재시작되면 진행 중인 코드는 사라진다(새 코드 발급으로 대응).

`data/dataset.csv` 의 출처는 `SOURCE_PROVENANCE.json`. 설계 배경은 연구실 문서 `docs/concepts/tutorial-data-dealer.md`.
