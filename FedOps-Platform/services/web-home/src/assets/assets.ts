// src/assets/assets.ts
// Webpack fingerprints imported media and returns its deployment URL.
type MediaContext = {
  keys(): string[];
  (key: string): string | { default: string };
};

declare const require: {
  context(directory: string, useSubdirectories: boolean, expression: RegExp): MediaContext;
};

const media = require.context('./media/homepage', true, /\.(png|jpe?g|webp)$/i);
const available = new Set(media.keys());

export function asset(path: string): string {
  const key = `./${path}`;
  if (!available.has(key)) throw new Error(`Missing image asset: ${path}`);
  const value = media(key);
  return typeof value === 'string' ? value : value.default;
}
