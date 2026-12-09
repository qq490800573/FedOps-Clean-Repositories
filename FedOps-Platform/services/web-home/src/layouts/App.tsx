// app.tsx
import React from 'react';
import { Box } from '@mui/material';
import { Outlet } from 'react-router-dom'; // ✅ 자식 라우트가 여기로 렌더링
import CssBaseline from '@mui/material/CssBaseline';
import { ThemeProvider } from '@mui/material/styles';
import Theme from '@theme/theme';
import { GlobalStyles } from '@theme/GlobalStyle';

// (선택) 레이아웃 공통 컴포넌트가 있다면 여기서 import
// import Header from '@components/page_components/Header';
// import Footer from '@components/page_components/Footer';

// ⚠️ 주의: 여기서는 'react-router-dom'의 BrowserRouter/Routes/Route를 절대 import하지 않습니다.
// 전역 스타일(테마·CssBaseline·reset)은 이 레이아웃에서 1회만 적용한다.

const Root: React.FC = () => {
  return (
    <ThemeProvider theme={Theme}>
      {/* 순서 중요: Meyer reset(GlobalStyles)을 먼저 깔고, 그 위에 CssBaseline의 테마 오버라이드(h1~h6 리듬, ul 불릿, body line-height)가 이기도록 한다. */}
      <GlobalStyles />
      <CssBaseline />
      <Box sx={{ minHeight: '100vh', display: 'flex', flexDirection: 'column' }}>
        {/* <Header /> */}
        <Box sx={{ flex: 1, display: 'flex', flexDirection: 'column' }}>
          <Outlet />
        </Box>
        {/* <Footer /> */}
      </Box>
    </ThemeProvider>
  );
};

export default Root;
