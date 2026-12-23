/**
 * .env.e2e 加载与校验：playwright.config.ts、global-setup 与各用例共用同一份配置。
 *
 * 文件定位：默认仓库根目录 .env.e2e（本目录 scripts/e2e 的上两级），可用环境变量 E2E_ENV_FILE 指定其它路径。
 * 优先级：进程环境变量 > .env.e2e（dotenv 不覆盖已存在的变量），便于 CI 用 secrets 覆盖。
 *
 * 字段说明（模板见仓库根目录 .env.e2e.example）：
 *   E2E_BASE_URL         必填。目标 supersonic 实例地址（如 http://localhost:9080），实例须已启动（配置不含 webServer）
 *   E2E_ADMIN_USER       必填。登录用户名（admin），auth.setup.ts 用它走真实登录表单
 *   E2E_ADMIN_PASSWORD   必填。登录密码
 *   E2E_AGENT_ID         必填。走查目标助理 id（5 = winbuddy 助理）
 *   E2E_LLM_BASE_URL     必填。以下三项为实例侧 LLM 网关配置（起实例 / 绑 chat model 时使用），E2E 不直连，
 *   E2E_LLM_API_KEY          但与集成测试共用本文件，缺失即视为配置不完整
 *   E2E_LLM_MODEL
 *   E2E_CHROME_PATH      可选。Chrome/Chromium 可执行文件路径；留空时用 playwright 自带 chromium（npx playwright install chromium）
 *   E2E_Q1_USER          可选。Q1「哪位用户的消息最多？」期望命中的用户 id（默认 233151）
 *   E2E_Q1_MIN_COUNT     可选。Q1 期望的最小消息数（默认 410，数据只增不减）
 */
import { existsSync } from "node:fs";
import { resolve } from "node:path";
import dotenv from "dotenv";

/** scripts/e2e 目录（本文件位于 scripts/e2e/e2e/support/）。 */
export const PROJECT_DIR = resolve(__dirname, "..", "..");

const ENV_FILE = process.env.E2E_ENV_FILE || resolve(PROJECT_DIR, "..", "..", ".env.e2e");

if (!existsSync(ENV_FILE)) {
  throw new Error(`[E2E] 未找到配置文件 ${ENV_FILE}（请从 .env.e2e.example 复制创建并填入真实值）`);
}

dotenv.config({ path: ENV_FILE, quiet: true });

function requireEnv(key: string): string {
  const value = process.env[key]?.trim();
  if (!value) {
    throw new Error(`[E2E] ${ENV_FILE} 缺少必填字段 ${key}`);
  }
  return value;
}

function optionalEnv(key: string): string | undefined {
  return process.env[key]?.trim() || undefined;
}

// 实例侧 LLM 配置：E2E 不直连，但要求配置完整（与集成测试共用 .env.e2e）
for (const key of ["E2E_LLM_BASE_URL", "E2E_LLM_API_KEY", "E2E_LLM_MODEL"]) {
  requireEnv(key);
}

const q1MinCount = Number(optionalEnv("E2E_Q1_MIN_COUNT") ?? 410);
if (!Number.isFinite(q1MinCount)) {
  throw new Error(`[E2E] E2E_Q1_MIN_COUNT 必须是数字，当前值：${process.env.E2E_Q1_MIN_COUNT}`);
}

export const env = {
  /** 实例地址，去掉末尾斜杠。 */
  baseUrl: requireEnv("E2E_BASE_URL").replace(/\/+$/, ""),
  adminUser: requireEnv("E2E_ADMIN_USER"),
  adminPassword: requireEnv("E2E_ADMIN_PASSWORD"),
  agentId: requireEnv("E2E_AGENT_ID"),
  chromePath: optionalEnv("E2E_CHROME_PATH"),
  /** Q1 期望命中的用户 id。 */
  q1User: optionalEnv("E2E_Q1_USER") ?? "233151",
  /** Q1 期望的最小消息数。 */
  q1MinCount,
};

/** 登录态文件：setup 项目写入，chromium 项目读取。含 token，已 gitignore。 */
export const STORAGE_STATE_PATH = resolve(PROJECT_DIR, "e2e", ".auth", "state.json");
