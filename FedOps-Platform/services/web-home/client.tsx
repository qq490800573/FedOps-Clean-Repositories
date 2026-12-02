// client.tsx
import React from 'react';
import { createRoot } from 'react-dom/client';
import { createBrowserRouter, Navigate, RouterProvider } from 'react-router-dom';

import AppLayout from './src/layouts/App';
import { BASE_PATH } from '@src/config/links'; // app.tsx의 default export (레이아웃)

import MainPage from '@pages/MainPage';
import DocumentPage from '@pages/DocumentPage';
import PublicationRedirectPage from '@pages/PublicationRedirectPage';
import NotFoundPage from '@pages/NotFoundPage';
import ErrorPage from '@pages/ErrorPage';

const TemplatePage = React.lazy(() => import('@pages/TemplatePage'));
const ThemePreviewPage = React.lazy(() => import('@pages/ThemePreviewPage'));
const deferred = (element: React.ReactNode) => (
  <React.Suspense fallback={<div role="status">Loading…</div>}>{element}</React.Suspense>
);

const router = createBrowserRouter(
  [
    {
      path: '/',
      element: <AppLayout />, // ThemeProvider/GlobalStyles + <Outlet />
      // 렌더 중 예외에서 react-router 기본 개발자용 오류 화면이 방문자에게 노출되지 않도록 대체
      errorElement: <ErrorPage />,
      children: [
        { index: true, element: <MainPage /> },
        { path: 'version-2', element: <Navigate to="/" replace /> },
        { path: 'document/*', element: <DocumentPage /> },
        { path: 'news/*', element: <PublicationRedirectPage section="news" /> },
        { path: 'blog/*', element: <PublicationRedirectPage section="blog" /> },
        { path: 'template', element: deferred(<TemplatePage />) },
        { path: 'theme', element: deferred(<ThemePreviewPage />) },

        // 매칭되지 않은 모든 경로 → 방문자용 404 페이지
        { path: '*', element: <NotFoundPage /> },
      ],
    },
  ],
  { basename: BASE_PATH }
);

const container = document.querySelector('#root') as HTMLElement;
createRoot(container).render(
  <React.StrictMode>
    <RouterProvider router={router} />
  </React.StrictMode>
);
