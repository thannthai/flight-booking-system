import { fileURLToPath } from 'node:url'
import react from '@vitejs/plugin-react'
import { defineConfig, loadEnv } from 'vite'
import { apiProxyDestination } from './lib/deployment.mjs'

const root = fileURLToPath(new URL('.', import.meta.url))

export default defineConfig(({ command, mode }) => {
  const config = {
    plugins: [react()],
    resolve: { alias: { '@': root } },
  }

  if (command === 'serve') {
    const { BACKEND_API_URL } = loadEnv(mode, root, 'BACKEND_API_URL')
    const target = new URL(apiProxyDestination(BACKEND_API_URL)).origin
    config.server = {
      port: 3000,
      strictPort: true,
      proxy: {
        '^/api/v1(?:/|\\?|$)': {
          target,
          changeOrigin: true,
          configure(proxy) {
            proxy.on('proxyReq', (outgoing, incoming) => {
              outgoing.setHeader('X-Forwarded-For', incoming.socket.remoteAddress)
              outgoing.removeHeader('X-Client-IP')
              outgoing.removeHeader('X-Proxy-Secret')
            })
          },
        },
      },
    }
  }

  return config
})
