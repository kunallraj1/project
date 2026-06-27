import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

const backend = process.env.ZIPRUN_API ?? 'http://localhost:8081';

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      '/orders': { target: backend, changeOrigin: true },
      '/agents': { target: backend, changeOrigin: true },
      '/suggestions': { target: backend, changeOrigin: true },
      '/admin': { target: backend, changeOrigin: true },
      '/loop': { target: backend, changeOrigin: true },
      '/logs': { target: backend, changeOrigin: true },
    },
  },
});
