import {defineConfig,devices} from '@playwright/test'

export default defineConfig({
  testDir:'./tests/e2e',
  fullyParallel:true,
  retries:process.env.CI?1:0,
  workers:process.env.CI?2:undefined,
  reporter:process.env.CI?'github':'list',
  use:{
    baseURL:'http://127.0.0.1:5174',
    trace:'retain-on-failure',
    screenshot:'only-on-failure',
  },
  projects:[
    {name:'chromium',use:{...devices['Desktop Chrome']}},
    {name:'iphone-webkit',use:{...devices['iPhone 13']}},
  ],
  webServer:{
    command:'pnpm exec vite --host 127.0.0.1 --port 5174 --strictPort',
    url:'http://127.0.0.1:5174/tests/e2e/fixtures/memory.html',
    reuseExistingServer:!process.env.CI,
    timeout:120_000,
  },
})
