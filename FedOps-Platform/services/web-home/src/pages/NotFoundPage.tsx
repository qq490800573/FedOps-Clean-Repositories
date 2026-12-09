// src/pages/NotFoundPage.tsx
import React from 'react';
import { Box, Typography, Button } from '@mui/material';
import { useNavigate } from 'react-router-dom';
import Header from '@components/page_components/Header';
import Footer from '@components/page_components/Footer';

export default function NotFoundPage() {
  const navigate = useNavigate();
  return (
    <>
      <Header />
      <Box sx={{ flexGrow: 1, minHeight: '60vh', display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
        <Box sx={{ textAlign: 'center', p: 4 }}>
          <Typography variant="h3" gutterBottom>
            404
          </Typography>
          <Typography variant="h5" gutterBottom>
            Page not found
          </Typography>
          <Typography color="text.secondary" sx={{ mb: 3 }}>
            The page you are looking for does not exist or may have been moved.
          </Typography>
          <Button variant="contained" onClick={() => navigate('/')} sx={{ mr: 1 }}>
            Go to home
          </Button>
          <Button variant="outlined" onClick={() => navigate('/document')}>
            Browse docs
          </Button>
        </Box>
      </Box>
      <Footer />
    </>
  );
}
