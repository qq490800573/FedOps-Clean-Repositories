import { fileURLToPath } from 'node:url';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
const root = fileURLToPath(new URL('../../apps/studio-web/', import.meta.url));
export default {
  root,
  resolve: { alias: { '@': fileURLToPath(new URL('../../apps/studio-web/src/', import.meta.url)) } },
  cacheDir: fileURLToPath(new URL('../../node_modules/.vite/portable-tests/', import.meta.url)),
  build: { outDir: fileURLToPath(new URL('../../apps/studio-web/dist/', import.meta.url)) },
  plugins: [react(), tailwindcss()],
};
