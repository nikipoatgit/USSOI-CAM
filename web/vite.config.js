import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

const SERVER = 'http://localhost:8080'

export default defineConfig({
  plugins: [react()],
  server: {
    proxy: {
      // The short form would change the Host header, and the server refuses requests whose Origin differs from it.
      '/api': { target: SERVER },
      '/ws': { target: SERVER, ws: true },
    },
  },
})
