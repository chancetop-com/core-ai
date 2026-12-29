import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

const API_TARGET = 'http://localhost:8080'
const ROUTE_ONLY_PRELOADS = [
  'react-markdown',
  'recharts',
  '@codemirror',
  'microsoft.cognitiveservices.speech',
]

export default defineConfig({
  plugins: [react(), tailwindcss()],
  build: {
    outDir: 'build/dist',
    modulePreload: {
      resolveDependencies(_filename, deps, context) {
        // Vite would preload the scripts of a lazy page from the server, although the page may run from the CDN.
        // Its imports load them from there anyway, so every script would be downloaded twice.
        if (context.hostType !== 'html') return []
        return deps.filter(dep => !ROUTE_ONLY_PRELOADS.some(chunk => dep.includes(chunk)))
      },
    },
    rolldownOptions: {
      output: {
        // The server never redirects scripts to the CDN. It used to, and browsers remember those permanent
        // redirects for a year, so scripts must not move back to assets/.
        entryFileNames: 'assets/js/[name]-[hash].js',
        chunkFileNames: 'assets/js/[name]-[hash].js',
      },
    },
  },
  server: {
    port: 3000,
    proxy: {
      '/api': {
        target: API_TARGET,
        secure: false,
        configure: (proxy) => {
          proxy.on('proxyReq', (proxyReq) => {
            proxyReq.setHeader('X-Forwarded-Proto', 'https');
          });
          // SSE passthrough: preserve Content-Type and prevent buffering
          proxy.on('proxyRes', (proxyRes, _req, res) => {
            const ct = proxyRes.headers['content-type'];
            if (ct && ct.startsWith('text/event-stream')) {
              // Explicitly re-set header – http-proxy may strip it before pipe
              res.setHeader('Content-Type', ct);
              res.setHeader('Cache-Control', 'no-cache');
              res.setHeader('Connection', 'keep-alive');
              res.flushHeaders();
            }
          });
        },
      },
      '/.well-known': {
        target: API_TARGET,
        secure: false,
        configure: (proxy) => {
          proxy.on('proxyReq', (proxyReq) => {
            proxyReq.setHeader('X-Forwarded-Proto', 'https');
          });
        },
      }
    },
  },
})
