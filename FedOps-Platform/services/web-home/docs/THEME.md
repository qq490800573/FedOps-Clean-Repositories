# 테마 사용 가이드

이 프로젝트의 색·글꼴·전역 스타일은 전부 `src/theme/`에서 정해지고, `src/layouts/App.tsx`가 한 번 감싸서 모든 페이지에 적용한다. **컴포넌트에서 색을 직접 쓰지 말고 테마 토큰을 쓰는 것**이 이 문서의 핵심 규칙이다.

## 1. 구조

```
src/layouts/App.tsx          ← <ThemeProvider theme={Theme}> + <GlobalStyles/> + <CssBaseline/>
└─ src/theme/theme.tsx       ← createTheme() 조립. ★ BRAND_SEEDS (색을 바꾸는 유일한 곳)
   ├─ palette.ts             ← 시드 → Ant Design 10단계 배열 생성 (@ant-design/colors.generate)
   │  └─ themeOption.ts      ← 10단계 배열 → MUI 팔레트 키(lighter/light/main/dark/darker…) 매핑
   │     └─ colorUtils.ts    ← 채널 확장(*Channel), contrastText 자동 판정, withAlpha
   ├─ typography.ts          ← h1~h6 / body / caption 스케일
   ├─ GlobalStyle.tsx        ← Meyer reset
   └─ fonts/                 ← @font-face 선언
```

`palette.ts`·`themeOption.ts`·`colorUtils.ts`는 **구조 파일**이다. 색을 바꾸려고 이 파일들을 열 일은 없다.

## 2. 색 바꾸기 — `BRAND_SEEDS`

[`src/theme/theme.tsx`](../src/theme/theme.tsx) 상단:

```ts
const BRAND_SEEDS = {
  primary: '#006CEF',     // FedOps 홈페이지 기본색
  secondary: '#6EC1FD',   // FedOps 홈페이지 보조색
  // error: '#e11d48',     // 선택 — 생략하면 Ant Design 프리셋(red   #f5222d)
  // warning: '#f59e0b',   //                                  (gold  #faad14)
  // info: '#0ea5e9',      //                                  (cyan  #13c2c2)
  // success: '#16a34a',   //                                  (green #52c41a)
};
```

시드 하나를 주면 Ant Design 팔레트 알고리즘이 10단계를 만들고, **시드가 곧 `main`**이 된다. 나머지 단계는 자동:

| 팔레트 키 | 인덱스 | 용도 | 누가 쓰나 |
|---|---|---|---|
| `lighter` | 0 | 옅은 틴트 배경(카드·뱃지·선택 행) | 앱 코드(`sx`) |
| `100`, `200` | 1, 2 | 배경 hover / 테두리 | 앱 코드 |
| `light` | 3 | Alert `standard`/`outlined` 배경·테두리 | **MUI** |
| `400` | 4 | 요소 hover | 앱 코드 |
| **`main`** | **5** | 기본 색 (버튼·링크·포커스 링·탭…) | **MUI** |
| `dark` | 6 | `contained` 버튼 hover, ButtonGroup 구분선 | **MUI** |
| `700` | 7 | 글자 hover | 앱 코드 |
| `darker` | 8 | 틴트 배경 위 진한 글자 | 앱 코드 |
| `900` | 9 | 글자 active | 앱 코드 |
| `contrastText` | — | `main` 배경 위 글자색. 흰 글자 대비가 3:1 미만이면 자동으로 `grey[900]` | **MUI** |
| `*Channel` | — | 각 키의 `"r g b"` 문자열 (알파 조합용) | 앱 코드 |

- **secondary를 생략하면** 그레이 스케일(`light #d9d9d9 / main #8c8c8c / dark #262626`)로 매핑된다. 회색 보조색이면 생략, 유채색이면 시드를 준다.
- `text.*`, `divider`, `background.*`는 시드가 아니라 **그레이 스케일**에서 온다(`text.primary = grey[700] #262626`, `background.default = grey.A50 #fafafb`). 바꾸려면 `palette.ts`의 `buildGrey()` — 이건 구조 변경이니 팀과 상의.
- 다크 모드는 없다. 팔레트가 `light`만 생성한다.

바꾼 뒤 확인: `npm run dev` → **http://localhost:4316/theme** (6색 × 6단계 스와치 + Button/Alert/Chip). "MUI 자동생성과 나란히 비교" 스위치는 참고용이며 실제 테마엔 영향이 없다. 홈페이지의 MUI `styled`/`sx`도 이 팔레트를 참조한다.

## 3. 컴포넌트에서 색 쓰기

**규칙: hex·`'white'`·`'black'` 하드코딩 금지. 테마 토큰만.**

```tsx
// sx — 문자열 경로
<Box sx={{ bgcolor: 'primary.lighter', color: 'primary.darker' }} />
<Box sx={{ bgcolor: 'background.paper', borderColor: 'divider' }} />
<Typography color="text.secondary" />
<Button color="secondary" variant="outlined" />

// 계산이 필요할 때 — useTheme
const theme = useTheme();
theme.palette.primary.main            // '#1677ff'
theme.palette.primary.lighter         // 커스텀 키도 그대로
`rgb(${theme.palette.primary.mainChannel} / 0.4)`   // 알파 조합
```

`lighter`/`darker`/숫자 키는 MUI 표준 타입에 없어서 `theme.palette.primary.lighter`가 TS 오류를 낼 수 있다. 그때는 `sx`의 문자열 경로(`'primary.lighter'`)를 쓰거나 `(theme.palette.primary as any).lighter`.

## 4. 글꼴·타이포

[`src/theme/typography.ts`](../src/theme/typography.ts)의 스케일(FedOps2-Console과 동일):

| variant | 크기 | 굵기 |
|---|---|---|
| h1 | 2.375rem | 600 |
| h2 | 1.875rem | 600 |
| h3 | 1.5rem | 600 |
| h4 | 1.25rem | 600 |
| h5 | 1rem | 600 |
| h6 | 0.875rem | 400 |
| subtitle1 / subtitle2 | 0.875 / 0.75rem | 600 / 500 |
| body1 / body2 | 0.875 / 0.75rem | 400 |
| caption | 0.75rem | 400 |
| button | — | `textTransform: capitalize` |

- 글자는 `<Typography variant="h3">`처럼 variant로. `fontSize`/`fontWeight`를 `sx`에 직접 쓰지 않는다.
- 폰트 패밀리는 `theme.tsx`의 `Typography('Public Sans, sans-serif')` 인자. 지금은 Public Sans를 **로드하지 않아** 시스템 sans-serif로 떨어진다. 웹폰트를 쓰려면 `fonts/fonts.css`에 `@font-face`(또는 `<link>`)를 추가하고 이 문자열을 맞춘다.

## 5. 전역 스타일 두 겹과 순서

`App.tsx`:

```tsx
<ThemeProvider theme={Theme}>
  <GlobalStyles />   {/* Meyer reset — 먼저 */}
  <CssBaseline />    {/* MUI 기본 + theme.tsx의 MuiCssBaseline 오버라이드 — 나중 */}
```

**이 순서를 바꾸지 말 것.** 둘 다 요소 선택자(같은 특이도)라 나중에 삽입된 쪽이 이긴다. 순서가 뒤집히면 reset이 `h1` 크기·여백, `ul` 불릿, `body` line-height를 전부 지워버린다(원본 프로젝트에 실제로 있던 버그).

raw HTML 요소(`h1`~`h6`, `p`, `ul/ol/li`, `blockquote`)의 기본 스타일은 `theme.tsx`의 `components.MuiCssBaseline.styleOverrides`에서 정한다. `<Typography>`는 클래스 선택자라 여기 영향을 받지 않는다.

## 6. MUI 컴포넌트 외형 바꾸기 (오버라이드)

`theme.tsx`의 `components`에 추가한다:

```ts
components: {
  MuiCssBaseline: { ... },
  MuiButton: {
    defaultProps: { disableElevation: true },
    styleOverrides: {
      root: { borderRadius: 8 },
      containedPrimary: ({ theme }) => ({
        '&:hover': { backgroundColor: theme.palette.primary.dark },
      }),
    },
  },
},
```

FedOps2-Console(`src/themes/overrides/`)에 Mantis 템플릿의 오버라이드 24개(Button·Chip·Tabs·Table·OutlinedInput…)가 있다. Console과 같은 룩이 필요하면 거기서 가져오되, Console은 CSS 변수 테마(`theme.vars.palette…`)라 `theme.palette…`로 바꿔 붙여야 한다.

## 7. 페이지에서의 레이아웃 관례

페이지가 Header/Footer를 직접 렌더한다(`App.tsx`에는 없음):

```tsx
<>
  <Header />
  <Container maxWidth="xl" sx={{ flexGrow: 1, py: 4 }}>   {/* flexGrow:1 → Footer 하단 고정 */}
    ...
  </Container>
  <Footer />
</>
```

## 8. FedOps2-Console과의 관계

팔레트 구조·타이포는 FedOps2-Console(Mantis 템플릿 = MUI + Ant Design 색 체계)에서 가져왔다. 차이:

| | Console | 이 프로젝트 |
|---|---|---|
| 색 정의 | Ant Design 10단계 배열 하드코딩 | 시드 → `generate()` |
| 시맨틱 4색 매핑 | 불규칙(error `main=[4]`, dark `[7]`) | 6색 모두 `main=[5], dark=[6]`로 통일 |
| 테마 엔진 | `CssVarsProvider` + CSS 변수 | `createTheme` + `ThemeProvider` |
| 컴포넌트 오버라이드 | 24개 | 없음(MUI 기본 룩) |
| 브레이크포인트 | sm 768 / md 1024 / lg 1266 / xl 1440 | MUI 기본 600 / 900 / 1200 / 1536 |

기본 시드(`#1677ff`)의 primary 값은 Console과 동일하다.

## 9. 자주 하는 실수

- `sx={{ color: '#1677ff' }}` — 시드를 바꾸면 안 따라온다. `'primary.main'`.
- `style={{ backgroundColor: 'white' }}` — `bgcolor: 'background.paper'`.
- `palette.ts`의 배열을 손으로 고침 — 시드만 바꾼다.
- `App.tsx`에서 `<CssBaseline/>`을 `<GlobalStyles/>` 앞으로 옮김 — §5.
- 페이지에 `<ThemeProvider>`를 또 감쌈 — `App.tsx` 한 번이면 된다.
