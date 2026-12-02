// src/pages/ErrorPage.tsx
import React from 'react';
import { Box, Typography, Button } from '@mui/material';
import { isRouteErrorResponse, useNavigate, useRouteError } from 'react-router-dom';
import Header from '@components/page_components/Header';
import Footer from '@components/page_components/Footer';
import NotFoundPage from '@pages/NotFoundPage';

// 라우터 경계에서 잡히는 모든 예외의 방문자용 화면.
// 매칭 실패(404)는 NotFoundPage로 위임하고, 그 외는 일반 오류로 표시한다.
export default function ErrorPage() {
  const error = useRouteError();
  const navigate = useNavigate();

  if (isRouteErrorResponse(error) && error.status === 404) {
    return <NotFoundPage />;
  }

  return (
    <>
      <Header />
      <Box sx={{ flexGrow: 1, minHeight: '60vh', display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
        <Box sx={{ textAlign: 'center', p: 4 }}>
          <Typography variant="h5" gutterBottom>
            Something went wrong
          </Typography>
          <Typography color="text.secondary" sx={{ mb: 3 }}>
            This page could not be displayed. Please try again in a moment.
          </Typography>
          <Button variant="contained" onClick={() => navigate('/')}>
            Go to home
          </Button>
        </Box>
      </Box>
      <Footer />
    </>
  );
}
