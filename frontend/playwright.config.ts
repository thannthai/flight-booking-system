import { defineConfig } from '@playwright/test'
export default defineConfig({
  testDir: './e2e', fullyParallel: false, workers: 1, timeout: 45000,
  use: { baseURL: 'http://127.0.0.1:3100', trace: 'retain-on-failure', screenshot: 'only-on-failure',
    launchOptions: { executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH } },
  webServer: { command: 'pnpm exec vite preview --host 127.0.0.1 --port 3100 --strictPort', env: { BACKEND_API_URL: 'http://127.0.0.1:1/api/v1' },
    url: 'http://127.0.0.1:3100', reuseExistingServer: false, timeout: 30000 },
})
