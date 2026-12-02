# FedOps 1.3 홈페이지 이식 기록

이 프로젝트는 `fedops-frontend-scafolding`의 사본에서 시작했다. `fedops-homepage-1.3-refactored`의 화면·콘텐츠를 가져왔지만 Vite 설정이나 루트 `src/main.tsx`는 가져오지 않았다. 두 원본 폴더는 수정하지 않았다.

| Scaffolding에서 유지한 구조 | 이식한 내용 |
| --- | --- |
| `client.tsx`의 `createBrowserRouter` | 홈·뉴스·블로그·본문·Docs redirect 라우트 등록 |
| `src/layouts/App.tsx`의 MUI Provider 순서 | 홈페이지에서도 같은 테마 사용 |
| `src/pages/*Page.tsx` | 페이지별 Header/Footer와 홈페이지 콘텐츠 |
| `src/components/page_components/` | 공통 Header/Footer를 새 디자인과 링크에 맞게 구현, Hero 교체 |
| `src/theme/`의 palette·typography·colorUtils | `BRAND_SEEDS`를 홈페이지 색으로 설정 |
| webpack 에셋 처리 | 홈페이지 이미지를 `src/assets/media/homepage/`에 분리하고 `require.context`로 매핑 |
| webpack 라우팅과 개발 서버 | 공개 Blog·News로 이동하는 기존 URL redirect와 SPA fallback 유지 |
| `/theme`, `/template` | 기존 MUI 프리뷰 그대로 유지 |

최초 이식 당시 사용한 홈페이지 CSS 호환 계층은 MUI 전환 과정에서 제거했다. 현재 Header/Footer, 홈페이지 섹션과 다이어그램은 MUI 컴포넌트와 `styled`/`sx`로 스타일을 구성한다. Blog·News는 별도 `fedops-publications` 저장소에서 관리한다. 공통 레이아웃·타이포 요소는 `SitePrimitives.tsx`, 색은 `src/theme/theme.tsx`의 팔레트를 따른다. 원래 상태는 별도 로컬 백업 `FedOps-Scafolding-before-mui`에 보관했다.

템플릿 원본의 `webpack.prod.ts`는 참고용으로 유지했다. 실제 `npm run build`는 `NODE_ENV=production`으로 `webpack.config.ts`를 실행한다. Docker/Nginx 설정도 사본에 남겼다.
