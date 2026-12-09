// src/pages/MainPage.tsx
import React from 'react';
import Header from '@components/page_components/Header';
import Hero from '@components/page_components/Hero';
import WhyFedOps from '@components/page_components/home/WhyFedOps';
import Architecture from '@components/page_components/home/Architecture';
import ProductShowcase from '@components/page_components/home/ProductShowcase';
import Lifecycle from '@components/page_components/home/Lifecycle';
import StartingPoints from '@components/page_components/home/StartingPoints';
import FlowerEcosystem from '@components/page_components/home/FlowerEcosystem';
import NewsTeaser from '@components/page_components/home/NewsTeaser';
import Community from '@components/page_components/home/Community';
import Footer from '@components/page_components/Footer';
import { SiteShell, SkipLink } from '@components/page_components/SitePrimitives';
import usePageMetadata from '@hooks/usePageMetadata';

const MainPage: React.FC = () => {
  usePageMetadata('FedOps 1.3 — Federated AI AgentOps');
  return (
    <SiteShell>
      <SkipLink href="#main">Skip to content</SkipLink>
      <Header />
      <main id="main">
        <Hero />
        <WhyFedOps />
        <Architecture />
        <ProductShowcase />
        <Lifecycle />
        <StartingPoints />
        <FlowerEcosystem />
        <NewsTeaser />
        <Community />
      </main>
      <Footer />
    </SiteShell>
  );
};

export default MainPage;
