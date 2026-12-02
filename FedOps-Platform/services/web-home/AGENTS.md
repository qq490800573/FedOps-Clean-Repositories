# FedOps-Scafolding — 에이전트 작업 규칙

이 파일은 Codex(`AGENTS.md`)와 Claude Code(`CLAUDE.md`가 이 파일을 import)가 공유하는 프로젝트 지침이다. 사람용 설명은 `README.md`, 이식 경계는 `docs/MIGRATION.md`, 테마 상세는 `docs/THEME.md`. `docs/NEW-PROJECT.md`는 복사 전 템플릿의 참고 체크리스트다.

## 프로젝트가 무엇인가

FedOps 1.3 홈페이지를 정적 스캐폴딩 위에 이식한 프로젝트. React 18 + MUI 6 + react-router 7 + webpack 5 + TypeScript. 백엔드 호출·인증·에디터는 없다. 테마(색·타이포)는 FedOps2-Console(Mantis 템플릿)과 같은 체계를 쓰며, 홈페이지도 MUI 컴포넌트와 `styled`/`sx`로 표현한다.

## 실행·검증 명령

```bash
npm ci                 # 최초 1회
npm run dev            # http://localhost:4316  (HMR)
npm run build          # dist/ 생성 — 작업 마무리 전 반드시 통과
npx tsc --noEmit       # 타입 검사 — 0 오류 유지
npm run format         # Prettier 전체 포맷 (format:check는 검사만)
```

`/theme` — 적용된 팔레트·타이포·Button/Alert/Chip 프리뷰. `/template` — 일반 MUI 컴포넌트 프리뷰. 테마나 공용 컴포넌트를 건드렸으면 이 두 페이지로 확인한다.

## 구조

```
client.tsx                       라우트 테이블 (createBrowserRouter). 페이지 추가 시 여기 등록
src/layouts/App.tsx              ThemeProvider + GlobalStyles + CssBaseline + <Outlet/>. 순서 고정
src/pages/*Page.tsx              페이지 1개 = 파일 1개. Header/Footer를 페이지가 직접 렌더
src/components/page_components/  Header, Hero, Footer와 home/ 섹션
src/theme/                       테마. 색은 theme.tsx의 BRAND_SEEDS에서만
src/components/page_components/SitePrimitives.tsx  홈페이지 공통 MUI styled 컴포넌트
src/assets/media/homepage/       홈페이지 이미지; 기존 템플릿 미디어와 분리
```

Blog·News Markdown은 별도 `fedops-publications` 저장소에서 관리한다. 이 저장소에는 공개 페이지 링크와 기존 URL redirect만 둔다.

경로 alias: `@src`, `@pages`, `@components`, `@layouts`, `@theme`, `@assets`, `@hooks`(현재 빈 폴더). 상대경로 대신 alias를 쓴다.

## 테마 규칙 (가장 중요)

작업 전에 `docs/THEME.md`를 읽는다. 요약:

1. **색은 테마 토큰만.** `sx={{ color: 'primary.main', bgcolor: 'primary.lighter', borderColor: 'divider' }}`, `<Typography color="text.secondary">`, `<Button color="secondary">`. 컴포넌트 안의 hex·`'white'`·`'black'`·`rgb()` 하드코딩 금지.
2. **색을 바꾸는 곳은 `src/theme/theme.tsx`의 `BRAND_SEEDS` 하나.** 시드 = `main`이고 나머지 단계(`lighter light dark darker 100~900 contrastText`)는 자동 생성된다. `palette.ts`·`themeOption.ts`·`colorUtils.ts`는 구조 파일이라 색 변경 목적으로 수정하지 않는다.
3. **글자는 `<Typography variant="…">`.** 기본 스케일은 `typography.ts`를 사용하고, 페이지 고유의 반응형 강조 크기만 `sx` 또는 공통 `styled` 컴포넌트에서 조절한다.
4. **`App.tsx`의 `<GlobalStyles/>` → `<CssBaseline/>` 순서를 바꾸지 않는다.** 뒤집히면 reset이 테마의 raw 요소 스타일을 전부 덮는다.
5. 여러 페이지에 공통인 MUI 외형은 `theme.tsx`의 `components` 오버라이드나 `SitePrimitives.tsx`로, 특정 섹션의 레이아웃은 그 컴포넌트의 `sx`로 관리한다.
6. 페이지에 `<ThemeProvider>`·`<CssBaseline>`을 다시 감싸지 않는다.
7. 다크 모드는 지원하지 않는다(팔레트가 `light`만 있음). 요청받지 않았으면 만들지 않는다.

이전 홈페이지 CSS 호환 계층은 제거했다. 새 섹션도 MUI 컴포넌트와 테마 토큰을 사용한다.

## 페이지 추가 절차

1. `src/pages/XxxPage.tsx` — 새 페이지가 공통 홈페이지 스타일을 쓸 때는 `MainPage.tsx`처럼 `SiteShell`과 Header/Footer를 둔다:
   ```tsx
   <SiteShell>
     <Header />
     <main id="main">…</main>
     <Footer />
   </SiteShell>
   ```
   MUI 전용 개발 프리뷰(`/theme`, `/template`)는 기존 구조를 유지한다.
2. `client.tsx` children에 `{ path: 'xxx', element: <XxxPage /> }` 추가. `*`(NotFound)보다 앞에.
3. 상단 메뉴가 필요하면 `Header.tsx`의 `items` 목록에 추가.
4. `npx tsc --noEmit` → `npm run dev`로 렌더 확인 → 콘솔 에러 0.

## 하지 말 것

- 백엔드 호출·`localStorage` 인증·Quill 같은 에디터를 **요청 없이** 다시 들이지 않는다. 백엔드가 필요해지면: 주소는 `REACT_APP_` 접두 환경변수로(webpack DefinePlugin이 이 접두만 번들에 주입), `.env.example`에 변수명과 설명을 남기고 `.env`는 커밋하지 않는다.
- `package.json`에 의존성을 추가할 때는 실제 import가 생기는 것만. 미사용 패키지를 남기지 않는다.
- `webpack.config.ts`·`tsconfig.json`의 alias·로더를 임의로 바꾸지 않는다. `url-loader`는 `file-loader`를 런타임 fallback으로 요구하므로 `file-loader`를 지우지 않는다.
- 대규모 리팩터(폴더 구조 변경, 상태관리 도입, CSS 엔진 교체)는 요청 범위와 기존 사용자 지시를 확인하고 진행한다.

## 코드 스타일

- 함수형 컴포넌트, `const XxxPage: React.FC = () => …`, default export.
- 주석은 한국어 OK. 파일 첫 줄에 `// src/pages/XxxPage.tsx` 경로 주석(기존 관례).
- 포맷은 **Prettier**가 정한다(`.prettierrc`: 작은따옴표·세미콜론·120자·es5 trailing comma). 변경 후 `npm run format`을 실행한다. 린터(ESLint)는 없다.
- import 순서는 React → MUI → 프로젝트(alias) 관례를 따른다(Prettier는 순서를 바꾸지 않는다).
- 텍스트 i18n 키 추출은 하지 않는다(다국어 계획 없음).

## 작업 마무리 체크리스트

- [ ] `npm run format:check` 통과 (실패하면 `npm run format`)
- [ ] `npx tsc --noEmit` 0 오류
- [ ] `npm run build` 성공 (`dist/`는 커밋하지 않음)
- [ ] `npm run dev`로 바꾼 페이지 렌더 확인, 브라우저 콘솔 에러 0
- [ ] 테마·공용 컴포넌트를 건드렸으면 `/theme`·`/template` 확인
- [ ] `grep -rnE "#[0-9a-fA-F]{3,6}\b|'white'|'black'" src --include=*.tsx`로 새로 들어간 하드코딩 색이 없는지
- [ ] 무엇을 확인했고 무엇을 확인하지 못했는지 결과 보고에 명시
