// src/pages/PublicationRedirectPage.tsx
import React, { useEffect } from 'react';
import { Container, Typography } from '@mui/material';
import { useLocation } from 'react-router-dom';

import { contentLink } from '@src/config/links';
import Header from '@components/page_components/Header';
import Footer from '@components/page_components/Footer';

const PublicationRedirectPage: React.FC<{ section: 'blog' | 'news' }> = ({ section }) => {
  const { pathname, search, hash } = useLocation();
  const relative = pathname.slice(`/${section}`.length).replace(/^\//, '');
  const destination = contentLink(`${section}/${relative}`, search, hash);

  useEffect(() => {
    window.location.replace(destination);
  }, [destination]);

  return (
    <>
      <Header />
      <Container component="main" maxWidth="xl" sx={{ flexGrow: 1, py: 4, bgcolor: 'secondary.lighter' }}>
        <Typography component="h1" variant="h3" gutterBottom>
          Opening FedOps {section === 'blog' ? 'Blog' : 'News'}
        </Typography>
        <Typography component="p" variant="body1" color="text.secondary">
          If the redirect does not open, <a href={destination}>visit the {section}</a>.
        </Typography>
      </Container>
      <Footer />
    </>
  );
};

export default PublicationRedirectPage;
