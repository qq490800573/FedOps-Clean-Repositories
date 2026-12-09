import React from 'react';
import { Routes, Route, Navigate, useLocation } from 'react-router-dom';
import LoginPage from './pages/LoginPage';
import RegisterPage from './pages/RegisterPage';
import TaskPage from './pages/TaskPage';
import CreatePage from './pages/CreatePage';
import TaskDetailPage from './pages/TaskDetailPage';
import ProtectedRoute from './components/route/ProtectedRoute';
import PublicTasksPage from './pages/PublicTasksPage';
import PublicTaskDetailPage from './pages/PublicTaskDetailPage';
import SharedTaskDetailPage from './pages/SharedTaskDetailPage';

const contentContext = `?fedops_origin=${encodeURIComponent(window.location.origin)}`;
const PUBLIC_BLOG_URL = `https://gachon-cclab.github.io/fedops-docs-1.3/blog/${contentContext}`;
const PUBLIC_NEWS_URL = `https://gachon-cclab.github.io/fedops-docs-1.3/news/${contentContext}`;

const RedirectToExternal = ({ url }) => {
  React.useEffect(() => {
    window.location.href = url;
  }, [url]);

  return null; // 리다이렉트 처리 후 컴포넌트 자체는 렌더링되지 않음
};

// Console은 /fedops → /fedops/console 로 옮겨졌다. 인그레스 전환 전후로 옛 주소가 이 앱에
// 도달해도 같은 화면으로 보낸다(전환 후에는 홈페이지 nginx가 먼저 302로 보낸다).
const LegacyConsoleRedirect = () => {
  const { pathname, search, hash } = useLocation();
  if (pathname === '/fedops/console' || pathname.startsWith('/fedops/console/')) return null;
  const target = pathname.replace(/^\/fedops/, '/fedops/console');
  return <Navigate to={`${target}${search}${hash}`} replace />;
};

const App = () => {
  return (
    <Routes>
      {/* '/' 경로에 접근 시 연구실 홈페이지로 리다이렉트 */}
      <Route path="/" element={<RedirectToExternal url="https://sites.google.com/view/keylee" />} />

      {/* 내부 라우트 설정 */}
      {/* 홈페이지·Docs·Blog·News는 fedops-web-1.3(/fedops)이 담당한다. 이 앱은 Console만 제공한다. */}
      <Route path="/fedops/console" element={<Navigate to="/fedops/console/task" replace />} />
      <Route path="/fedops/console/login" element={<LoginPage />} />
      <Route path="/fedops/console/register" element={<RegisterPage />} />
      <Route path="/fedops/console/registry" element={<PublicTasksPage />} />
      <Route path="/fedops/console/registry/:handle/:slug" element={<PublicTaskDetailPage />} />
      {/* Backward-compatible routes for previously shared Public Tasks URLs. */}
      <Route path="/fedops/console/tasks" element={<PublicTasksPage />} />
      <Route path="/fedops/console/tasks/:handle/:slug" element={<PublicTaskDetailPage />} />
      {/* 이전 Blog·News 주소는 공개 Blog·News(fedops-publications)로 보낸다. 홈페이지의 /fedops/blog 를
          거치지 않는다 — 인그레스를 롤백해 /fedops/* 가 이 앱으로 오면 서로 되돌려 보내는 루프가 된다. */}
      <Route path="/fedops/console/blog/*" element={<RedirectToExternal url={PUBLIC_BLOG_URL} />} />
      <Route path="/fedops/console/blogwrite" element={<RedirectToExternal url={PUBLIC_BLOG_URL} />} />
      <Route path="/fedops/console/news/*" element={<RedirectToExternal url={PUBLIC_NEWS_URL} />} />
      <Route path="/fedops/console/newswrite" element={<RedirectToExternal url={PUBLIC_NEWS_URL} />} />
      <Route
        path="/fedops/console/shared/:title"
        element={<ProtectedRoute component={SharedTaskDetailPage} />}
      />
      <Route path="/fedops/console/task" element={<TaskPage />} />
      <Route
        path="/fedops/console/task/create"
        element={<ProtectedRoute component={CreatePage} />}
      />
      <Route
        path="/fedops/console/task/:title/*"
        element={<ProtectedRoute component={TaskDetailPage} />}
      />
      {/* Home owns /fedops; only legacy Console links belong here. */}
      <Route path="/fedops/login" element={<LegacyConsoleRedirect />} />
      <Route path="/fedops/register" element={<LegacyConsoleRedirect />} />
      <Route path="/fedops/task/*" element={<LegacyConsoleRedirect />} />
      <Route path="/fedops/tasks/*" element={<LegacyConsoleRedirect />} />
      <Route path="/fedops/registry/*" element={<LegacyConsoleRedirect />} />
      <Route path="/fedops/shared/*" element={<LegacyConsoleRedirect />} />
    </Routes>
  );
};

export default App;
