import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import tailwind from '@tailwindcss/vite';
import { resolve } from 'node:path';

const upstream = resolve('upstream/MultiRoombaRover/webui/src');
export default defineConfig({
  plugins: [
    {
      // Reeler is not an MRR browser session. Adapt only upstream context imports.
      name: 'mrr-context-bridge',
      enforce: 'pre',
      resolveId(source, importer) {
        if (importer?.startsWith(upstream + '/') &&
            /(?:context\/SessionContext\.jsx|settings\/index\.js)$/.test(source))
          return resolve('src/bridge.jsx');
      },
    },
    react(),
    tailwind(),
  ],
  resolve: { alias: { '@mrr': upstream }, dedupe: ['react', 'react-dom', 're-resizable'] },
  build: {
    target: ['chrome111', 'firefox128', 'safari16.4'],
    outDir: resolve(process.env.REELER_WEB_OUT || '../app/build/generated/reelerWebAssets/web'),
    emptyOutDir: true,
    cssCodeSplit: false,
    rollupOptions: {
      output: {
        inlineDynamicImports: true,
        entryFileNames: 'app.js',
        assetFileNames: asset => asset.name?.endsWith('.css') ? 'style.css' : 'assets/[name]-[hash][extname]',
      },
    },
  },
  server: { proxy: { '/api': 'http://127.0.0.1:8080' } },
});
