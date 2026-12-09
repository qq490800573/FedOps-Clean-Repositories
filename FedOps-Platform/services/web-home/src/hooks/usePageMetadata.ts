// src/hooks/usePageMetadata.ts
import { useEffect } from 'react';
import { asset } from '@assets/assets';

export default function usePageMetadata(title: string) {
  useEffect(() => {
    document.title = `${title} | FedOps`;
    const icon = document.querySelector<HTMLLinkElement>('link[rel="icon"]') || document.createElement('link');
    icon.rel = 'icon';
    icon.href = asset('fedops_icon.png');
    document.head.appendChild(icon);
  }, [title]);
}
