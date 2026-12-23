/**
 * supersonic ChatBI E2E 截图验收（issue #39，Playwright 可执行走查）。
 *
 * 运行方式：scripts/e2e/run-e2e.js（推荐，自动装依赖/浏览器并透传退出码）
 *   npm run e2e            （scripts/e2e 目录内）
 *   node scripts/e2e/run-e2e.js（仓库根目录）
 *   或直接走查：cd scripts/e2e && npm install && node e2e.ts
 *
 * 配置：仓库根目录 .env.e2e（模板见 .env.e2e.example）。字段：
 *   E2E_BASE_URL         目标实例地址（如 http://localhost:9080）
 *   E2E_ADMIN_USER       登录用户名（admin）
 *   E2E_ADMIN_PASSWORD   登录密码（123456）
 *   E2E_AGENT_ID         助理 id（默认 5 = winbuddy 助理）
 *   E2E_LLM_BASE_URL / E2E_LLM_API_KEY / E2E_LLM_MODEL  实例侧 LLM 网关配置（起实例时使用）
 *   E2E_CHROME_PATH      可选，Chrome/Chromium 可执行文件路径；未设置时用 playwright 默认浏览器
 *   E2E_Q1_USER / E2E_Q1_MIN_COUNT  Q1 断言口径（默认 233151 / 410，数据增长只会更大）
 *
 * 走查内容：登录 → 断言跳转 → 聊天页新对话 →
 *   Q1「哪位用户的消息最多？」→ 等答案卡 → 截图 → 断言用户 233151 与计数 ≥410 →
 *   Q2「最近7天每天有多少会话？」→ 断言按天聚合多行且每行计数>0 → 折线图截图 → 输出 PASS/FAIL 摘要。
 */
import { chromium } from "playwright";
import type { Browser, BrowserContext, Page, Response } from "playwright";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join, resolve } from "node:path";

const REQUIRED_FIELDS = [
  "E2E_BASE_URL",
  "E2E_ADMIN_USER",
  "E2E_ADMIN_PASSWORD",
  "E2E_LLM_BASE_URL",
  "E2E_LLM_API_KEY",
  "E2E_LLM_MODEL",
  "E2E_AGENT_ID",
];

const scriptDir = dirname(fileURLToPath(import.meta.url));
const screenshotsDir = resolve(scriptDir, "screenshots");

interface EnvConfig {
  E2E_BASE_URL: string;
  E2E_ADMIN_USER: string;
  E2E_ADMIN_PASSWORD: string;
  E2E_LLM_BASE_URL?: string;
  E2E_LLM_API_KEY?: string;
  E2E_LLM_MODEL?: string;
  E2E_AGENT_ID: string;
  E2E_CHROME_PATH?: string;
  E2E_Q1_USER?: string;
  E2E_Q1_MIN_COUNT?: string;
}

function loadEnvFile(): EnvConfig {
  const envFilePath = process.env.E2E_ENV_FILE || resolve(scriptDir, "../../.env.e2e");
  if (!existsSync(envFilePath)) {
    console.error(`[FAIL] 未找到配置文件 ${envFilePath}（请从 .env.e2e.example 复制创建）`);
    process.exit(1);
  }
  const parsed: Record<string, string> = {};
  for (const line of readFileSync(envFilePath, "utf-8").split(/\r?\n/)) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith("#")) continue;
    const eq = trimmed.indexOf("=");
    if (eq <= 0) continue;
    const key = trimmed.slice(0, eq).trim();
    let value = trimmed.slice(eq + 1).trim();
    if ((value.startsWith('"') && value.endsWith('"')) || (value.startsWith("'") && value.endsWith("'"))) {
      value = value.slice(1, -1);
    }
    parsed[key] = value;
  }
  const missing = REQUIRED_FIELDS.filter((key) => !parsed[key]);
  if (missing.length > 0) {
    console.error(`[FAIL] ${envFilePath} 缺少必填字段: ${missing.join(", ")}`);
    process.exit(1);
  }
  return parsed as unknown as EnvConfig;
}

const env = loadEnvFile();
const BASE_URL = env.E2E_BASE_URL.replace(/\/+$/, "");
const AGENT_ID = env.E2E_AGENT_ID || "5";
const Q1_EXPECT_USER = env.E2E_Q1_USER || "233151";
const Q1_MIN_COUNT = Number(env.E2E_Q1_MIN_COUNT || "410");

interface StepResult {
  name: string;
  passed: boolean;
  detail: string;
  screenshot?: string;
}

const results: StepResult[] = [];

function record(name: string, passed: boolean, detail: string, screenshot?: string) {
  results.push({ name, passed, detail, screenshot });
  console.log(`[${passed ? "PASS" : "FAIL"}] ${name}${detail ? " — " + detail : ""}`);
}

async function screenshot(page: Page, filename: string): Promise<string> {
  const path = join(screenshotsDir, filename);
  await page.screenshot({ path, fullPage: false });
  return path;
}

async function launchBrowser(): Promise<{ browser: Browser; usedChromePath: boolean }> {
  const chromePath = env.E2E_CHROME_PATH && env.E2E_CHROME_PATH.trim();
  if (chromePath) {
    if (!existsSync(chromePath)) {
      console.warn(`[WARN] E2E_CHROME_PATH 指定的浏览器不存在（${chromePath}），回退 playwright 默认浏览器`);
    } else {
      return {
        browser: await chromium.launch({ executablePath: chromePath, headless: true }),
        usedChromePath: true,
      };
    }
  } else {
    console.log("[INFO] 未设置 E2E_CHROME_PATH，使用 playwright 默认浏览器；若首次运行报缺浏览器，请执行: npx playwright install chromium");
  }
  return { browser: await chromium.launch({ headless: true }), usedChromePath: false };
}

/** 等待聊天输入框就绪（AntD AutoComplete），返回输入框选择器。 */
async function waitChatInput(page: Page): Promise<string> {
  const selector = ".ant-select-selection-search-input";
  await page.waitForSelector(selector, { timeout: 90_000 });
  return selector;
}

/** 点击「新对话」创建全新空会话。 */
async function startNewConversation(page: Page): Promise<void> {
  const newChatButton = page.locator("text=新对话").first();
  await newChatButton.waitFor({ state: "visible", timeout: 30_000 });
  await newChatButton.click();
  await page.waitForTimeout(1500);
}

/** 捕获 /api/chat/query/parse 响应里的 JSON（兼容有无 {code,data} 包裹）。 */
function unwrap(body: any): any {
  return body && typeof body === "object" && "queryState" in body || body?.selectedParses
    ? body
    : body?.data ?? {};
}

/** 发送问题并等待 parse（网络层），返回候选数。 */
async function askQuestion(page: Page, question: string, inputSelector: string): Promise<number> {
  const parsePromise: Promise<number> = page
    .waitForResponse((resp: Response) => resp.url().includes("/api/chat/query/parse"), {
      timeout: 180_000,
    })
    .then(async (resp: Response) => {
      const body: any = await resp.json().catch(() => ({}));
      const payload = unwrap(body);
      return Array.isArray(payload.selectedParses) ? payload.selectedParses.length : 0;
    });

  await page.fill(inputSelector, question);
  await page.keyboard.press("Enter");
  return await parsePromise;
}

/** 等待 execute 响应（权威结果数据），再等答案卡 DOM 渲染后返回结果 JSON。 */
async function waitAnswer(page: Page): Promise<any> {
  const executeResp = await page.waitForResponse(
    (resp: Response) =>
      resp.url().includes("/api/chat/query/execute") && resp.request().method() === "POST",
    { timeout: 180_000 },
  );
  const body: any = await executeResp.json().catch(() => ({}));
  // DOM：等「数据查询」步骤条或候选卡出现，保证截图里有答案卡
  await page
    .waitForSelector("text=/数据查询|候选/", { timeout: 60_000 })
    .catch(async () => {
      await page.waitForSelector("text=意图解析", { timeout: 10_000 }).catch(() => undefined);
    });
  await page.waitForTimeout(2000);
  return unwrap(body);
}

function numericValues(row: Record<string, unknown>): number[] {
  return Object.values(row)
    .map((value) =>
      typeof value === "number" ? value : Number(String(value ?? "").replace(/[,_%]/g, "")),
    )
    .filter((value) => Number.isFinite(value));
}

async function main() {
  mkdirSync(screenshotsDir, { recursive: true });
  const { browser, usedChromePath } = await launchBrowser();
  record(
    "浏览器启动",
    true,
    usedChromePath ? `E2E_CHROME_PATH=${env.E2E_CHROME_PATH}` : "playwright 默认 chromium",
  );

  const context: BrowserContext = await browser.newContext({
    viewport: { width: 1440, height: 900 },
  });
  const page: Page = await context.newPage();

  try {
    // —— 登录 ——
    await page.goto(`${BASE_URL}/`, { waitUntil: "domcontentloaded", timeout: 60_000 });
    const userInput = page.locator('input[placeholder^="用户名"]');
    await userInput.waitFor({ state: "visible", timeout: 30_000 });
    // Playwright fill 会派发 input 事件，AntD 受控组件无需原生 setter
    await userInput.fill(env.E2E_ADMIN_USER);
    await page.fill('input[type="password"]', env.E2E_ADMIN_PASSWORD);
    // AntD 按钮两字文案可能渲染为「登 录」（中间带空格），用正则兼容两种形态
    await page.locator("button", { hasText: /登\s*录/ }).first().click();
    // 登录成功后前端 history.push('/') → 重定向到 /webapp/model…；等登录框消失即视为跳转完成
    await page
      .waitForFunction(() => !document.querySelector('input[placeholder^="用户名"]'), undefined, {
        timeout: 30_000,
      })
      .catch(() => undefined);
    await page.waitForTimeout(3000);
    const loggedIn = await page.evaluate(
      () => !document.querySelector('input[placeholder^="用户名"]'),
    );
    record("登录 admin 并跳转", Boolean(loggedIn), `当前 URL: ${page.url()}`);
    await screenshot(page, "01-after-login.png");

    // —— 进入聊天页 ——
    await page.goto(`${BASE_URL}/webapp/chat/?agentId=${AGENT_ID}`, {
      waitUntil: "domcontentloaded",
      timeout: 60_000,
    });
    const inputSelector = await waitChatInput(page);
    await startNewConversation(page);
    record("进入聊天页并新建对话", true, `agentId=${AGENT_ID}`);
    await screenshot(page, "02-empty-chat.png");

    // —— Q1：哪位用户的消息最多？ ——
    const q1Candidates = await askQuestion(page, "哪位用户的消息最多？", inputSelector);
    const q1 = await waitAnswer(page);
    const q1Shot = await screenshot(page, "03-q1-answer.png");
    const q1State = q1?.queryState ?? "UNKNOWN";
    const q1Rows: Record<string, unknown>[] = Array.isArray(q1?.queryResults) ? q1.queryResults : [];
    const q1BodyText = await page.evaluate(() => document.body.innerText);
    const q1HasUser =
      q1Rows.some((row) => JSON.stringify(row).includes(Q1_EXPECT_USER)) ||
      q1BodyText.includes(Q1_EXPECT_USER);
    const q1Count = q1Rows
      .flatMap((row) => numericValues(row))
      .filter((value) => value !== Number(Q1_EXPECT_USER))
      .sort((a, b) => b - a)[0];
    record(
      "Q1 答案卡出现",
      q1State === "SUCCESS" || q1BodyText.includes("数据查询"),
      `queryState=${q1State}, 候选数=${q1Candidates}, 截图=${q1Shot}`,
      q1Shot,
    );
    record("Q1 用户断言", q1HasUser, `期望用户 ${Q1_EXPECT_USER} 出现在答案中`);
    record(
      "Q1 计数断言",
      Number.isFinite(q1Count) && q1Count >= Q1_MIN_COUNT,
      `计数=${q1Count}，要求 ≥${Q1_MIN_COUNT}`,
    );

    // —— Q2：最近7天每天有多少会话？ ——
    const q2Candidates = await askQuestion(page, "最近7天每天有多少会话？", inputSelector);
    const q2 = await waitAnswer(page);
    const q2State = q2?.queryState ?? "UNKNOWN";
    const q2Rows: Record<string, unknown>[] = Array.isArray(q2?.queryResults) ? q2.queryResults : [];
    const q2Shot = await screenshot(page, "04-q2-answer.png");
    record(
      "Q2 答案卡出现",
      q2State === "SUCCESS",
      `queryState=${q2State}, 候选数=${q2Candidates}, 截图=${q2Shot}`,
      q2Shot,
    );
    record("Q2 按天聚合断言", q2Rows.length >= 2, `聚合行数=${q2Rows.length}（要求 ≥2 行）`);
    const q2RowsOk = q2Rows.every((row) => {
      const hasDate = /20\d\d-\d\d-\d\d/.test(JSON.stringify(row));
      const positive = numericValues(row).some((value) => value > 0 && value < 100000);
      return hasDate && positive;
    });
    record("Q2 行数据断言", q2RowsOk, "每行应含日期与 >0 的计数");
    if (q2Rows.length > 0) {
      writeFileSync(join(screenshotsDir, "04-q2-rows.json"), JSON.stringify(q2Rows, null, 2));
    }

    // —— 折线图截图 ——
    await page.waitForTimeout(2500);
    const chartShot = await screenshot(page, "05-q2-linechart.png");
    const chartVisible =
      (await page.locator("canvas").count()) > 0 ||
      (await page.evaluate(() => document.body.innerText)).includes("折线图");
    record("Q2 折线图渲染", chartVisible, `截图=${chartShot}`, chartShot);

    // —— 全页收尾截图 ——
    const finalShot = await screenshot(page, "06-final-state.png");
    record("收尾截图", true, finalShot, finalShot);
  } catch (error) {
    const detail = error instanceof Error ? error.message : String(error);
    let shotPath: string | undefined;
    try {
      shotPath = await screenshot(page, "99-error-state.png");
    } catch {
      // 截图失败时忽略
    }
    record("走查过程异常", false, detail + (shotPath ? `（现场截图=${shotPath}）` : ""), shotPath);
  } finally {
    await browser.close();
  }

  // —— PASS/FAIL 摘要 ——
  const failed = results.filter((result) => !result.passed);
  console.log("\n========== E2E 验收摘要 ==========");
  for (const result of results) {
    console.log(
      `[${result.passed ? "PASS" : "FAIL"}] ${result.name}${result.detail ? " — " + result.detail : ""}`,
    );
  }
  console.log("==================================");
  console.log(`总计 ${results.length} 项，通过 ${results.length - failed.length} 项，失败 ${failed.length} 项`);
  console.log(`截图目录: ${screenshotsDir}`);
  process.exit(failed.length > 0 ? 1 : 0);
}

await main();
