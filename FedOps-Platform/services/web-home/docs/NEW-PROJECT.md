# 이 스캐폴딩으로 새 프로젝트 시작하기

> 이 폴더는 이미 FedOps 1.3 홈페이지 프로젝트로 인스턴스화되었다. 아래는 복사한 템플릿의 원래 체크리스트다. 현재 코드와의 차이는 `MIGRATION.md`와 루트 `README.md`를 기준으로 확인한다.

> 작성 2026-09-21. 이 문서는 두 가지를 담는다 — (1) **새 프로젝트를 시작할 때 손대야 할 곳 체크리스트**, (2) 공용 템플릿으로 다듬으려면 고칠 것들의 **백로그**(우선순위·근거 포함). 2번은 아직 실행하지 않은 상태이며, 실행할 때 이 문서를 갱신한다.

## 0. 현재 상태 한 줄 요약

- **프로젝트 중립인 것**: `src/theme/` 전체(시드 → Ant Design 10단계 생성, 매핑, 타이포, reset 순서), `/theme` 프리뷰 페이지, `AGENTS.md`·`docs/THEME.md`의 규칙.
- **FedOps 홈페이지에 묶여 있는 것**: Header/Hero/Footer의 문구·로고·링크, `index.html` 제목, 패키지/웹팩 이름, 에셋, Docker/nginx 포트, `webpack.prod.ts`의 `publicPath`.
- **복제하면 같이 복제되는 문제**: 빌드 스크립트 오타, IE 10 타깃, 중복 플러그인, 의존성 위치, Docker 헬스체크 포트 불일치 (§2-B).

---

## 1. 새 프로젝트 시작 체크리스트

폴더를 복사한 뒤 위에서부터 순서대로.

### 1-1. 이름·식별자

| 위치 | 현재 값 | 바꿀 것 |
|---|---|---|
| 폴더명 | `FedOps2-Web-Frontend-Scafolding` | 프로젝트명 (`Scafolding`은 `Scaffolding`의 오타 — 공용 저장소로 만들 때 교정) |
| `package.json` `name` | `fedops2-web-frontend-scafolding` | 프로젝트명(소문자·하이픈) |
| `index.html:6` `<title>` | `FedOps — Federated Learning …` | 사이트 제목 |
| `webpack.config.ts:25` `name` | `fedpos-web2` | 프로젝트명 |
| `webpack.prod.ts:7` `name`, `output.publicPath` | `fedops-web2-prod`, `/fedops-web/` | 프로젝트명, 배포 경로(루트면 `/`) |

### 1-2. 브랜드 콘텐츠

| 파일 | 손댈 것 |
|---|---|
| `src/components/page_components/Header.tsx` | 로고 이미지, "FedOps" 텍스트, 메뉴 링크(DOCUMENT/NEWS/BLOG), Github/Slack/"FedOps Console" 버튼(현재 href 없음) |
| `src/components/page_components/Hero.tsx` | FedOps 마케팅 카피 전체, svg 4장(`medical-assistance`·`tavr`·`mindcare`·`llm`), `FedOps_Logo_White.png`·`FedOps_Overview.png`. 새 프로젝트에선 통째로 교체하거나 삭제 |
| `src/components/page_components/Footer.tsx` | "Gachon University / Department of Computer Engineering / © Cognitive Computing Lab" |
| `src/assets/media/` | FedOps 로고·slack 로고·svg 4장 — 안 쓰는 것 삭제 |
| `src/pages/{Document,NewsMain,BlogMain}Page.tsx` | 플레이스홀더. 필요한 라우트로 바꾸고 `client.tsx`·`Header.tsx` 링크 동기화 |
| `src/pages/NotFoundPage.tsx` | "Browse docs" 버튼이 `/document`로 감 — 라우트 바꾸면 같이 |

### 1-3. 테마

- `src/theme/theme.tsx`의 `BRAND_SEEDS` — `primary` 필수, 나머지 선택. 상세는 `docs/THEME.md`.
- 웹폰트를 쓸 거면 `src/theme/fonts/fonts.css`에 `@font-face` 추가 + `Typography('…')` 문자열 변경. 현재 Public Sans는 선언만 있고 로드하지 않는다.
- `src/theme/*.ts` 상단 주석의 "FedOps2-Console에서 차용" 문구는 출처 기록이니 지워도 되고 남겨도 된다.

### 1-4. 실행·배포 설정

| 파일 | 현재 | 확인할 것 |
|---|---|---|
| `webpack.config.ts:130` devServer `port` | 8006 | 다른 프로젝트와 충돌하지 않는 포트 |
| `.claude/launch.json` | 8006 | 위와 동일하게 |
| `nginx.conf:3` `listen` | 8010 | 배포 포트. `Dockerfile` `EXPOSE`와 **`HEALTHCHECK` 포트**(§2-B 참고, 현재 불일치)를 같이 맞춤 |
| `.env.example` | 변수 없음 | 백엔드가 생기면 `REACT_APP_` 접두로 추가 |
| `README.md`, `AGENTS.md` | FedOps 언급 | 프로젝트 설명으로 교체. `AGENTS.md`의 규칙 부분은 그대로 재사용 가능 |

### 1-5. 시작 직후 할 일

```bash
npm ci
npx tsc --noEmit          # 0 오류
npm run dev               # /theme 에서 팔레트 확인
git init && git add -A && git commit -m "init from scaffolding"
```

---

## 2. 공용 템플릿으로 다듬기 — 백로그

우선순위: **A 필수 → B 강력 권장 → C 구조 → D 선택.** 예상 작업량은 A+B(Docker/deps/중복)만 반나절, A~C 전부 1~2일. **B의 Vite 전환 여부를 먼저 정해야 B·C의 작업량이 정해진다.**

### A. 브랜드 분리 (필수)

§1-1·1-2의 항목을 매번 손으로 고치지 않도록 **`src/site.config.ts` 하나로 모은다**:

```ts
export const site = {
  name: 'My Site',
  logo: logoSvg,
  nav: [{ label: 'Docs', to: '/document' }, { label: 'Blog', to: '/blog' }],
  links: { github: 'https://…', slack: 'https://…' },
  footer: { org: '…', dept: '…', since: 2026 },
};
```

Header/Footer/`index.html`(HtmlWebpackPlugin `title` 옵션)이 이걸 읽게 하면 새 프로젝트는 **이 파일 + `BRAND_SEEDS` + 에셋 교체**로 끝난다. Hero는 삭제하거나 카피 없는 샘플 섹션으로.

### B. 빌드 설정 정리 (강력 권장)

| # | 문제 | 현재 위치 | 손질 |
|---|---|---|---|
| B1 | `npm run build`가 **development 번들**을 만든다 | `package.json` `build: cross-env MODE_ENV=production webpack` — `NODE_ENV` 오타. `webpack.prod.ts`는 어떤 스크립트도 참조하지 않고, DefinePlugin(`REACT_APP_*` 주입)도 없음 | 설정 파일 1개로 통합해 `--mode production`으로 분기하거나, `build`가 `webpack.prod.ts`를 쓰게 하고 거기에 dotenv+DefinePlugin 추가 |
| B2 | 브라우저 타깃이 dev/prod 다르고 dev는 **IE 10** | `webpack.config.ts:54` `targets: { browsers: ['IE 10'] }`, `webpack.prod.ts:38` `['>0.2%', 'not dead', …]`. 불필요한 트랜스파일로 dev 번들 4.1 MB | `package.json` `browserslist` 한 곳으로 통일, IE 제거 |
| B3 | HMR/Refresh 플러그인 **중복 등록** | `webpack.config.ts:115-116`과 `:138-139` | 한 번만 |
| B4 | 빌드 도구가 `dependencies`에 | `typescript`, `css-loader`, `style-loader`, `dotenv`, `cross-env`, `fork-ts-checker-webpack-plugin`, `@types/react`, `@types/react-dom` | 전부 `devDependencies`로 |
| B5 | 죽은 alias | `@typings`(사용 0), `@hooks`(`src/hooks` 없음) — `tsconfig.json`·`webpack.config.ts` | 삭제, 필요할 때 추가 |
| B6 | tsconfig 구식 옵션 | `jsx: "react"`(파일마다 `import React` 강제), `moduleResolution: "Node"`(react-router 7 타입을 못 찾아 `skipLibCheck`로 가려 둠) | `"jsx": "react-jsx"`, `"moduleResolution": "bundler"`. 바꾸면 `import React` 없는 파일도 됨 |
| B7 | Docker 헬스체크가 **항상 실패** | `Dockerfile:34-35` `wget http://127.0.0.1/`(80포트) vs `nginx.conf:3` `listen 8010` | 포트 일치 |
| B8 | `url-loader`+`file-loader` 조합은 webpack 5에서 구식 | `webpack.config.ts` svg 룰 | `type: 'asset'`(webpack 내장)으로 바꾸고 두 로더 제거 — 단 `@svgr/webpack`과 함께 쓰는 형태는 유지 |

**Vite 전환 판단**: 위 B1~B8은 webpack 5 + babel + ts-node 설정 약 160줄을 손보는 일이고, Vite면 `vite.config.ts` 15줄 + `@vitejs/plugin-react` + `vite-plugin-svgr`로 대체된다. 공용 템플릿이 목적이면 전환이 합리적. FedOps2-Console과 빌드 관례를 맞추는 게 중요하면 webpack 유지. 전환 시 `process.env.REACT_APP_*` → `import.meta.env.VITE_*`로 바뀌므로 `AGENTS.md`·`.env.example`도 같이.

### C. 파일 구조 (구조)

| # | 현재 | 권장 | 이유 |
|---|---|---|---|
| C1 | 루트 `client.tsx` | `src/main.tsx` + 라우트는 `src/routes.tsx` | 엔트리를 `src/` 안으로. 라우트 테이블이 커지면 분리 |
| C2 | 루트 `typings/svg.d.ts` | `src/types/assets.d.ts` | 루트 정리, `@typings` alias 제거와 세트 |
| C3 | Header/Footer를 **페이지마다** 렌더 | `App.tsx` 레이아웃에 넣고 `<Outlet/>`. 헤더 없는 페이지가 필요하면 두 번째 레이아웃 라우트 | 페이지 파일이 콘텐츠만 갖게 됨 |
| C4 | `/theme`, `/template`가 일반 라우트 | `src/pages/dev/`로 모으고 `process.env.NODE_ENV !== 'production'`일 때만 등록 | 운영 번들에서 제외 |
| C5 | 테마 커스텀 키 때문에 `as any` 캐스트 | `src/theme/augmentation.d.ts`에서 `PaletteColor`에 `lighter/darker/100…900` 확장 (Console의 `themeAugmentation.d.ts` 참고) | `theme.palette.primary.lighter`가 타입 통과, 캐스트 제거 |
| C6 | 하드코딩 색 잔재 | `Header.tsx` `'white'`/`'black'`, `Hero.tsx` `#5787D8` | 토큰으로 — `AGENTS.md` 규칙과 코드가 어긋난 상태 |
| C7 | 공용 컴포넌트 자리 없음 | `src/components/common/` | 페이지 조각(`page_components`)과 재사용 컴포넌트 구분 |
| C8 | `TemplatePage`가 MUI 6에서 deprecated인 `Grid item xs` API 사용 | `Grid2` 또는 `Box` grid | 경고 제거 |

### D. 품질 게이트 (선택)

- ESLint + Prettier: 원본엔 설치만 되고 설정이 없어서 이번에 제거했다. 공용 템플릿이면 **설정과 함께** 다시 넣는다(`eslint.config.js`, `.prettierrc`, `npm run lint`).
- 테스트: 정적 사이트엔 과할 수 있음. 넣는다면 vitest + testing-library.
- CI: `tsc --noEmit` + `build` + `lint`를 PR마다.

---

## 3. 이 문서를 갱신할 때

- 백로그 항목을 실행하면 해당 행에 `[완료 YYYY-MM-DD]`를 붙이고, §1 체크리스트에서 더 이상 손댈 필요 없어진 항목을 지운다.
- Vite로 전환했으면 §2-B 전체를 "완료(Vite 전환으로 해소)"로 접고 `AGENTS.md`의 실행 명령·env 규칙을 갱신한다.
