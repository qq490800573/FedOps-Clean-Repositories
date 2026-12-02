# FedOps Web 1.3

FedOps 1.3 홈페이지를 `fedops-frontend-scafolding` 위로 이식한 프로젝트다. 원본 홈페이지의 화면과 콘텐츠를 유지하면서 scaffolding의 React 18 · MUI 6 · React Router 7 · webpack 5 · TypeScript 구성, 테마, 개발용 프리뷰 라우트를 사용한다. 원본 두 프로젝트와는 별개로 관리한다.

## 실행

```bash
npm ci
npm run dev       # http://localhost:4316/fedops/
npx tsc --noEmit
npm run build     # dist/
npm run format    # Prettier 포맷 (커밋 전)
```

Node 20 이상. 빌드는 production 모드로 실행된다. 사이트는 `/fedops/` 아래에서 서빙한다(webpack `publicPath`, 라우터 `basename`, `src/config/links.ts`의 `BASE_PATH`). 배포 이미지의 nginx는 산출물을 `/usr/share/nginx/html/fedops/`에 두고, 깊은 라우트는 `/fedops/index.html`로 돌려보내며, `/`와 이전 Console 주소는 302로 리다이렉트한다(`nginx.conf`).

## 코드 구조

| 위치 | 역할 |
| --- | --- |
| `client.tsx` | scaffolding의 `createBrowserRouter` 라우트 테이블 |
| `src/layouts/App.tsx` | `ThemeProvider → GlobalStyles → CssBaseline → Outlet` |
| `src/pages/` | Home, 공개 사이트 redirect 및 개발용 프리뷰 |
| `src/components/page_components/` | 공통 Header/Footer, Hero |
| `src/components/page_components/home/` | 홈페이지의 각 섹션과 HTML/SVG 다이어그램 |
| `src/theme/theme.tsx` | MUI 테마의 `BRAND_SEEDS`와 전역 기본 스타일 |
| `src/components/page_components/SitePrimitives.tsx` | 공통 MUI `styled` 레이아웃·타이포 컴포넌트 |
| `src/assets/media/homepage/` | 홈페이지 이미지. 원래 scaffolding 에셋과 분리 |
| `src/config/links.ts` | 공개 Docs, Blog, News와 Console, Registry 주소 |

`/theme`와 `/template`는 scaffolding의 MUI 미리보기로 남겼다. 홈페이지 레이아웃과 다이어그램은 MUI 컴포넌트, `styled`, `sx`로 구성한다. 브랜드 색은 `src/theme/theme.tsx`의 `BRAND_SEEDS`에서 바꾼다. 기존 홈페이지 CSS는 런타임에서 제거했다.

## 라우트와 콘텐츠

- `/fedops/`: FedOps 1.3 홈페이지 (도메인 루트 `/`는 여기로 302)
- `/fedops/blog/*`, `/fedops/news/*`: 독립 공개 사이트로 이동
- `/fedops/document/*`: 공개 FedOps 1.3 Docs로 이동
- `/fedops/task`, `/fedops/registry/*`, `/fedops/login` 등 이전 Console 주소: nginx가 `/fedops/console/...`로 302
- `/fedops/theme`, `/fedops/template`: scaffolding 프리뷰

Blog·News 본문은 [fedops-publications](https://github.com/gachon-CCLab/fedops-publications)에서 Markdown으로 관리하고 GitHub Pages로 배포한다. 이 프로젝트에는 본문이나 발행 로직을 두지 않는다. 공개 주소는 `https://gachon-cclab.github.io/fedops-publications/blog/`와 `https://gachon-cclab.github.io/fedops-publications/news/`다. 이전 내부 URL은 해당 공개 페이지로 이동한다.

Docs는 `https://gachon-cclab.github.io/fedops-docs-1.3/`를 사용한다. Console은 개발 중 기본적으로 `http://127.0.0.1:4314/fedops/task`, production 빌드에서는 현재 접속한 서버의 `/fedops/console/task`로 향한다. 주소는 `런타임 설정 → 빌드 시점 REACT_APP_* → 기본값` 순으로 정한다(`src/config/links.ts`). 로고는 설정과 관계없이 현재 접속한 서버의 `/fedops/`로 이동하며 프로토콜·호스트·포트를 유지한다.

## 배포 이미지

`main` push와 `v*.*.*` 태그마다 `.github/workflows/harbor.yml`이 Docker 이미지를 빌드해 Harbor `fedops1/<이미지>`에 올린다(`main`: `:latest`, `:<sha>` / 태그: `:<태그>`, `:latest`). 클러스터 반영은 이 워크플로 범위 밖이다.

필요한 저장소 설정: 변수 `HARBOR_REGISTRY`, `HARBOR_IMAGE_NAME`, 시크릿 `HARBOR_USERNAME`, `HARBOR_PASSWORD`. Harbor에 `fedops1` 프로젝트가 있어야 한다.

링크 주소는 이미지에 넣지 않고 **컨테이너 환경변수**로 정한다. nginx 기동 시 `docker/runtime-config.sh`가 `/fedops/runtime-config.js`를 생성하고, 페이지는 번들보다 먼저 이 파일을 읽는다. 주소를 바꿀 때는 이미지 재빌드 없이 환경변수만 바꿔 재시작한다.

| 환경변수 | 용도 | 비우면 |
| --- | --- | --- |
| `FEDOPS_CONSOLE_URL` | Go to Console 주소 | 현재 서버의 `/fedops/console/task` |
| `FEDOPS_REGISTRY_URL` | Registry 주소 | 현재 서버의 `/fedops/console/registry` |

```bash
docker run -p 8010:8010 <이미지>   # http://localhost:8010/fedops/ (Console은 같은 주소의 프록시 경로로 제공)
```

`/fedops/runtime-config.js`는 `no-store`로, 나머지 JS·CSS는 파일명 해시와 함께 장기 캐시로 내보낸다.

이식 범위와 남겨둔 템플릿 파일은 [docs/MIGRATION.md](docs/MIGRATION.md)에 기록했다.
