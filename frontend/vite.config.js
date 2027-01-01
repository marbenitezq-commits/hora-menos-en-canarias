import { defineConfig } from 'vite';

const proxy = {
  '/api': {
    target: process.env.BACKEND_URL ?? 'http://127.0.0.1:8080',
    // The local backend only needs to receive the proxied request. Removing
    // the browser Origin avoids a CORS rejection when Vite runs on 5174.
    configure(proxyServer) {
      proxyServer.on('proxyReq', (proxyReq) => proxyReq.removeHeader('origin'));
    },
  },
};

export default defineConfig({
  server: { proxy },
  preview: { proxy },
});
