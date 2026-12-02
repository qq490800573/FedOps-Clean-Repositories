# FedOps 테마 — 브랜드 색 · 폰트 · 타이포그래피

FedOps Web(Console)과 Home이 쓰는 MUI 테마 값을 한곳에 정리한 문서다.
값은 코드에서 그대로 옮겼고, 기계가 읽을 수 있는 형태는 [`tokens.json`](tokens.json)에 있다.

- 기준 커밋: `7043156` (2026-10-02)
- 정본(값을 바꿀 때 고치는 곳)

| 대상 | 파일 | 방식 |
|---|---|---|
| Home | [`services/web-home/src/theme/theme.tsx`](../services/web-home/src/theme/theme.tsx) | `BRAND_SEEDS` 시드 → Ant Design 알고리즘으로 10단계 팔레트 자동 생성 ([`palette.ts`](../services/web-home/src/theme/palette.ts), [`themeOption.ts`](../services/web-home/src/theme/themeOption.ts)) |
| Console | [`services/web/client/src/theme/fedOpsTheme.js`](../services/web/client/src/theme/fedOpsTheme.js) | `consoleTokens`에 색을 직접 적음. 주석상 "Home 테마에 맞춘다" |

두 테마는 같은 브랜드 시드와 같은 타입 스케일을 공유한다. 단, Console은 팔레트를 생성하지 않고
필요한 값만 손으로 옮겨 적었기 때문에 몇 군데 1단계 차이가 있다(아래 [Home과 Console의 차이](#home과-console의-차이)).

---

## 1. 브랜드 색

| 역할 | 값 | 비고 |
|---|---|---|
| **Primary** | `#006CEF` | 브랜드 메인 블루. `index.html`의 `theme-color`도 이 값 |
| **Secondary** | `#6EC1FD` | 보조 하늘색 |
| Primary dark | `#0054C9` (Home) / `#0053C9` (Console) | hover·링크 강조 |
| Primary light/wash | `#E6F5FF` (Home `lighter`) / `#E6F4FF` (Console) | 선택·강조 배경 |

### Primary 10단계 (Home 생성값)

| lighter | 100 | 200 | light | 400 | **main** | dark | 700 | darker | 900 |
|---|---|---|---|---|---|---|---|---|---|
| `#e6f5ff` | `#a3d9ff` | `#7ac3ff` | `#52abff` | `#288ffc` | **`#006cef`** | `#0054c9` | `#003fa3` | `#002c7d` | `#001b57` |

### Secondary 10단계 (Home 생성값)

| lighter | 100 | 200 | light | 400 | **main** | dark | 700 | darker | 900 |
|---|---|---|---|---|---|---|---|---|---|
| `#f0fbff` | `#f0fbff` | `#e8f8ff` | `#bfe9ff` | `#96d7ff` | **`#6ec1fd`** | `#519ad6` | `#3a77b0` | `#27568a` | `#1b3c63` |

생성 규칙: `@ant-design/colors`의 `generate(seed)`가 10개 색을 만들고, 인덱스 5가 시드(=main)다.
MUI 키 매핑은 `lighter=[0] 100=[1] 200=[2] light=[3] 400=[4] main=[5] dark=[6] 700=[7] darker=[8] 900=[9]`.

---

## 2. 시맨틱 색 (Home)

Error·Warning은 시드를 따로 주지 않아 Ant Design 프리셋을 쓴다. **Info·Success는 브랜드 블루와 어울리도록
시드를 직접 정했다.** Console 테마는 이 색들을 정의하지 않으므로 Console 화면의 error/warning/info/success는 **MUI 기본값**이다.

> **코드 반영 상태**: Info·Success 시드는 `FedOps2-Web-Frontend-Scafolding`의 `/theme` 미리보기 페이지에서
> 비교해 확정했고, Home의 `services/web-home/src/theme/theme.tsx` `BRAND_SEEDS`에 반영했다.
> **Console은 아직 반영하지 않았다**(MUI 기본값 그대로).

| 역할 | main | lighter | light | dark | darker | 시드 |
|---|---|---|---|---|---|---|
| Error | `#f5222d` | `#fff1f0` | `#ff7875` | `#cf1322` | `#820014` | AntD red 프리셋 |
| Warning | `#faad14` | `#fffbe6` | `#ffd666` | `#d48806` | `#874d00` | AntD gold 프리셋 |
| Info | `#5b7fa6` | `#d8e1e6` | `#a6b4bf` | `#405c80` | `#142033` | `#5B7FA6` 슬레이트 블루 |
| Success | `#12b76a` | `#dff7e8` | `#58d190` | `#079156` | `#00452c` | `#12B76A` |

**Info 선택 근거**: 후보 3개를 `/theme`에서 비교했다.

| 후보 | 시드 | 평가 |
|---|---|---|
| 바이올렛 | `#7A5AF8` | 다른 색과 구분은 가장 뚜렷하나 템플릿에서 튄다 → 탈락 |
| 딥 시안 | `#0891B2` | 균형형. 슬레이트가 아쉬우면 이 값으로 바꾼다(대안) |
| **슬레이트 블루** | `#5B7FA6` | **채택.** 가장 차분하다. 대신 info가 중립 회색처럼 읽힐 수 있고 `lighter`(`#d8e1e6`)가 회색에 가깝다 |

기존 AntD cyan(`#13c2c2`)은 Secondary `#6EC1FD`와 같은 청록 계열이라 Info와 보조색이 헷갈려 교체했다.
Success는 기존 AntD green(`#52c41a`)이 블루 옆에서 노란기가 도는 라임 그린으로 튀어서 바꿨다. 처음 후보
`#16A34A`는 `lighter`가 회색기 도는 `#d3e3d6`으로 탁해 Alert 배경에 불리했고, `#12B76A`는 `#dff7e8`로 깨끗하다.
다만 `#12B76A` 위에서는 흰 글자 대비가 낮아 contrastText가 어두운 색으로 선택된다(대비 비율은 계산하지 않았다).

10단계 전체 값은 `tokens.json`의 `home.semantic`에 있다.

---

## 3. 중립색 · 배경 · 텍스트

### 공통으로 쓰는 값

| 용도 | 값 | Home 키 | Console 키 |
|---|---|---|---|
| 페이지 배경 | `#FAFAFB` | `background.default` (grey.A50) | `canvas` |
| 카드·종이 | `#FFFFFF` | `background.paper` (grey.0) | `paper` |
| 본문 텍스트 | `#000000` | `text.primary` (grey.900) | `text` |
| 보조 텍스트 | `#141414` | `text.secondary` (grey.800) | `muted` |
| 구분선·카드 테두리 | `#F0F0F0` | `divider` (grey.200) | `border` |
| 입력창 테두리 | `#D9D9D9` | grey.300 | `inputBorder` |

### Grey 스케일 (Home)

| 0 | 50 | 100 | 200 | 300 | 400 | 500 | 600 | 700 | 800 | 900 |
|---|---|---|---|---|---|---|---|---|---|---|
| `#ffffff` | `#fafafa` | `#f5f5f5` | `#f0f0f0` | `#d9d9d9` | `#bfbfbf` | `#8c8c8c` | `#595959` | `#262626` | `#141414` | `#000000` |

| A50 | A100 | A200 | A400 | A700 | A800 |
|---|---|---|---|---|---|
| `#fafafb` | `#fafafa` | `#bfbfbf` | `#434343` | `#1f1f1f` | `#e6ebf1` |

---

## 4. 폰트

| 대상 | font-family | 실제 로드 여부 |
|---|---|---|
| 본문 (Home·Console) | `Public Sans, sans-serif` | **로드하지 않는다.** 두 앱 모두 Public Sans 웹폰트를 불러오지 않아 시스템 sans-serif로 표시된다(theme.tsx 주석에 명시). macOS에서는 보통 SF/Apple SD Gothic Neo로 보인다 |
| 코드 (Console) | `source-code-pro, Menlo, Monaco, Consolas, 'Courier New', monospace` | 시스템 폰트 ([`index.css`](../services/web/client/src/index.css)) |
| Home 장식용 | `AlfaSlabOne-Regular` | 로컬 TTF로 `@font-face` 선언만 있음 ([`fonts.css`](../services/web-home/src/theme/fonts/fonts.css)) |
| 아이콘 (Home) | Material Icons | Google Fonts 링크 ([`index.html`](../services/web-home/index.html)) |

참고: Console `package.json`에 `@fontsource/roboto`가 의존성으로 남아 있지만, 테마 font-family에는 쓰이지 않는다.

굵기: Light 300 · Regular 400 · Medium 500 · **Bold 600** (MUI 기본 700이 아니라 600을 Bold로 쓴다).

---

## 5. 타입 스케일

Home·Console 동일. 기준 `htmlFontSize: 16`.

| 변형 | 크기 | px | 굵기 | 줄간격 |
|---|---|---|---|---|
| h1 | 2.375rem | 38 | 600 | 1.21 |
| h2 | 1.875rem | 30 | 600 | 1.27 |
| h3 | 1.5rem | 24 | 600 | 1.33 |
| h4 | 1.25rem | 20 | 600 | 1.4 |
| h5 | 1rem | 16 | 600 | 1.5 |
| h6 | 0.875rem | 14 | 400 | 1.57 |
| subtitle1 | 0.875rem | 14 | 600 | 1.57 |
| subtitle2 | 0.75rem | 12 | 500 | 1.66 |
| body1 | 0.875rem | 14 | 400 | 1.57 |
| body2 | 0.75rem | 12 | 400 | 1.66 |
| caption | 0.75rem | 12 | 400 | 1.66 |
| button | 0.875rem | 14 | 500 | — |

본문 기본 크기가 14px(body1)로 작은 편이다. Console의 Markdown 본문(`.fedops-markdown`, Task Card README 등)만
별도로 16px(1rem) · 줄간격 1.75를 쓴다.

---

## 6. 모양 · 컴포넌트 (Console)

| 항목 | 값 |
|---|---|
| 모서리 | `borderRadius: 4` |
| 그림자 | AppBar·Card·Button 모두 그림자 없음(`boxShadow: none`, `disableElevation`) |
| Card | 기본 `variant="outlined"`, 테두리 `#F0F0F0` |
| Button | 최소 높이 38px, 좌우 패딩 16px, 글자 그대로(`textTransform: none`) |
| Input | 흰 배경, 테두리 `#D9D9D9` |
| Tabs | 인디케이터 2px, 탭 최소 높이 44px, 굵기 500 |
| Chip | 굵기 500 |

### CSS 변수 (Console `:root`)

테마 밖(일반 CSS, Markdown 렌더링)에서 브랜드 값을 쓰려고 Console이 선언한 변수다.

```css
--fedops-canvas:      #fafafb;
--fedops-surface:     #ffffff;
--fedops-text:        #000000;
--fedops-muted:       #141414;
--fedops-border:      #f0f0f0;
--fedops-accent:      #006CEF;
--fedops-accent-edge: #0053c9;
--fedops-accent-wash: #e6f4ff;
--fedops-font:        Public Sans, sans-serif;
```

---

## 7. 로고 · 아이콘 자산 (Console)

| 파일 | 용도 |
|---|---|
| [`client/src/img/fedops_icon.png`](../services/web/client/src/img/fedops_icon.png) | 파비콘(`favicon.js`가 런타임에 설정) |
| [`client/src/img/fedops_logo_with_letter.png`](../services/web/client/src/img/fedops_logo_with_letter.png) | 글자 포함 로고 |
| [`client/src/img/FedOps_logo_without_letter.png`](../services/web/client/src/img/FedOps_logo_without_letter.png) | 심볼만 있는 로고 |

---

## Home과 Console의 차이

| 항목 | Home | Console | 영향 |
|---|---|---|---|
| Primary dark | `#0054c9` | `#0053c9` | 육안 구분 불가. Console이 손으로 옮기며 1단계 어긋남 |
| Primary light | `#e6f5ff` (lighter) / `#52abff` (light) | `#e6f4ff` (light) | **Console의 `primary.light`는 연한 배경색**, Home의 `primary.light`는 중간 톤 블루. 같은 `primary.light`를 써도 두 앱에서 결과가 다르다 |
| 시맨틱 색 | AntD 프리셋 (`#f5222d` 등) | MUI 기본 (`#d32f2f` 등) | 에러·경고 색이 앱마다 다르다 |
| 버튼 글자 | `capitalize` | `none` | |
| 컴포넌트 오버라이드 | 본문 태그 여백만 | Card·Button·Tabs 등 다수 | |

## 테마 밖에 하드코딩된 색 (Console)

토큰을 거치지 않고 컴포넌트에 직접 적힌 색이다. 테마를 바꿔도 따라 바뀌지 않는다.

| 색 | 쓰는 곳 | 성격 |
|---|---|---|
| `#78716c`, `#292524`, `#1c1917` | Monitoring(`MetricPanel`, `ServerControl`, `LogStreamer`), `TaskHubContent` | Tailwind stone 계열 회색 |
| `#181818` | `EditorialDetailPage`, `MetricPanel`, `TaskPage` | 진한 텍스트 |
| `#737b86`, `#f4f5f7` | `registry/TaskClientCompatibility` | 비활성 배지 회색 |
| `#2196f3`, `#4caf50`, `#f44336`, `#ff9800` | `RealtimeStatus`, `ConfigDebugPanel`, `MainPage` | MUI v4 시절 기본 색 |
| `#bbf7d0`, `#166534`, `#fef08a`, `#854d0e` 등 | `TaskDevice`, `ServerControl` | 상태 배지(성공·경고)용 Tailwind 색 |
| `#61dafb` | `App.css`, `logo.svg` | CRA 기본 React 로고 잔재 |

브랜드를 바꾸거나 다크 모드를 넣을 때는 이 색들도 토큰으로 옮겨야 한다.
