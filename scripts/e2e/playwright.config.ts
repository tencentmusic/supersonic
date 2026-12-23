/**
 * ChatBI E2E 验收（@playwright/test 标准形态，issue #39）。
 *
 * 运行（在 scripts/e2e 目录内）：
 *   npx playwright test              等同 npm run test:e2e
 *   npm run test:e2e:ui              Playwright UI 模式（逐条运行、查看每步）
 *   npm run test:e2e:debug           调试模式（Playwright Inspector，默认有头）
 *   npm run test:e2e:report          打开上一次运行的 HTML 报告
 *
 * 配置来源：仓库根目录 .env.e2e（模板 .env.e2e.example），字段说明见 e2e/support/env.ts。
 * 目标实例须已启动（E2E_BASE_URL，默认 http://localhost:9080），本配置不含 webServer 块；
 * 实例可达性由 global-setup.ts 探测。
 */
import { defineConfig, devices } from "@playwright/test";
import { env, STORAGE_STATE_PATH } from "./e2e/support/env";

export default defineConfig({
  testDir: "./e2e",

  // 走查是顺序流程，不并行
  fullyParallel: false,
  workers: 1,
  // LLM 解析有非确定性（实测约 1/6 概率把 Q1 解析成明细模式而拿不到计数），首次失败重试一次并记录 trace；
  // 重试才通过的用例在报告里标为 flaky，不会被掩盖成通过
  retries: process.env.CI ? 2 : 1,

  // 问题要经 LLM 解析再执行，单条用例放宽到 5 分钟
  timeout: 300_000,
  expect: { timeout: 30_000 },

  // 终端逐条输出 + HTML 报告（playwright-report/，失败时自动打开；CI 下用 PLAYWRIGHT_HTML_OPEN=never 关闭）
  reporter: [["list"], ["html", { open: "on-failure" }]],

  use: {
    baseURL: env.baseUrl,
    browserName: "chromium",
    viewport: { width: 1440, height: 900 },
    actionTimeout: 30_000,
    navigationTimeout: 60_000,
    trace: "on-first-retry",
    screenshot: "only-on-failure",
    launchOptions: {
      // E2E_CHROME_PATH 指定本机 Chrome/Chromium；留空则用 playwright 自带 chromium（npx playwright install chromium）
      executablePath: env.chromePath || undefined,
    },
  },

  projects: [
    // 登录一次，登录态写入 storageState 给下面的项目复用
    { name: "setup", testMatch: /auth\.setup\.ts/ },
    {
      name: "chromium",
      use: {
        ...devices["Desktop Chrome"],
        viewport: { width: 1440, height: 900 },
        storageState: STORAGE_STATE_PATH,
      },
      dependencies: ["setup"],
    },
  ],
});
