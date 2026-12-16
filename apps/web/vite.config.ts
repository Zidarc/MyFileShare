import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import { VitePWA } from 'vite-plugin-pwa';

export default defineConfig({
  plugins: [
    react(),
    tailwindcss(),
    VitePWA({
      // Hand-written worker (src/sw.ts) because only our own code can catch the Android share POST.
      strategies: 'injectManifest',
      srcDir: 'src',
      filename: 'sw.ts',
      injectManifest: { globPatterns: ['**/*.{js,css,html,png,webmanifest}'] },
      registerType: 'autoUpdate',
      manifest: {
        name: 'MyFileShare',
        short_name: 'MyFileShare',
        description: 'Send files, photos and text between your phone and laptop.',
        start_url: '/',
        display: 'standalone',
        background_color: '#0f172a',
        theme_color: '#0f172a',
        icons: [
          { src: 'icon-192.png', sizes: '192x192', type: 'image/png' },
          { src: 'icon-512.png', sizes: '512x512', type: 'image/png' },
          { src: 'icon-512.png', sizes: '512x512', type: 'image/png', purpose: 'maskable' },
        ],
      },
    }),
  ],
  // `npm run dev:hub` runs the Worker on 8787; Vite forwards the WebSocket to it.
  server: { proxy: { '/ws': { target: 'ws://localhost:8787', ws: true } } },
});
