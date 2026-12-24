import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

const SERVER = 'http://localhost:8080'

export default defineConfig({
  plugins: [react()],
  build: {
    rollupOptions: {
      output: {
        // Files of their own, so that browsers keep them when an update changes only our code.
        manualChunks(id) {
          if (/node_modules\/(react|react-dom|react-router|react-router-dom|scheduler)\//.test(id)) return 'react'
          if (id.includes('node_modules/@noble/')) return 'crypto'
        },
      },
    },
  },
  server: {
    proxy: {
      // The short form would change the Host header, and the server refuses requests whose Origin differs from it.
      '/api': { target: SERVER },
      '/ws': { target: SERVER, ws: true },
    },
  },
})
