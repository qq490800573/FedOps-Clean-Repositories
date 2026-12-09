// src/pages/DocumentPage.tsx
import React from 'react';
import { useEffect } from 'react';
import { Container, Typography } from '@mui/material';
import { useLocation } from 'react-router-dom';

import Header from '@components/page_components/Header';
import Footer from '@components/page_components/Footer';
import { contentLink } from '@src/config/links';

const DocumentPage: React.FC = () => {
  const { pathname, hash } = useLocation();
  const relative = pathname.replace(/^\/document\/?/, '');
  const path = relative === 'overview' || relative === 'overview/' ? '' : relative;
  const destination = contentLink(path ? `v1.3/${path.replace(/\/$/, '')}/` : '', '', hash);
  useEffect(() => {
    window.location.replace(destination);
  }, [destination]);
  return (
    <>
      <Header />
      <Container maxWidth="xl" sx={{ flexGrow: 1, py: 4 }}>
        <Typography variant="h3" gutterBottom>
          Opening FedOps 1.3 Docs
        </Typography>
        <Typography color="text.secondary">
          If the redirect does not open, <a href={destination}>visit the documentation</a>.
        </Typography>
      </Container>
      <Footer />
    </>
  );
};

export default DocumentPage;
