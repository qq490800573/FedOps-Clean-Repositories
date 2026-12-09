import React from 'react';
import type { AnchorHTMLAttributes, ReactNode } from 'react';
import { Box } from '@mui/material';
import { visuallyHidden } from '@mui/utils';

type Props = AnchorHTMLAttributes<HTMLAnchorElement> & { children: ReactNode; href: string; arrow?: boolean };

export default function ExternalLink({ children, arrow = true, ...props }: Props) {
  return (
    <a {...props} target="_blank" rel="noopener noreferrer">
      {children}
      {arrow && <span aria-hidden="true">↗</span>}
      <Box component="span" sx={visuallyHidden}>
        {' '}
        (opens in a new tab)
      </Box>
    </a>
  );
}
