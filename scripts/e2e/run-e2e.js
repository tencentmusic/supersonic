/**
 * supersonic ChatBI E2E 前置检查 + 一键执行（issue #39，Node 跨平台实现，无 .sh 依赖）。
 *
 * 运行方式（任选其一）：
 *   npm run e2e                （scripts/e2e 目录内，等同 node run-e2e.js）
 *   node scripts/e2e/run-e2e.js（仓库根目录）
 *
 * 步骤：读取 .env.e2e（手工解析 KEY=VALUE）→ 前置检查（字段齐全、E2E_BASE_URL 用 Node fetch 探活）
 *       → 需要时 npm install（playwright）与 npx playwright install chromium
 *       → 调用 Playwright 走查脚本 e2e.ts → 透传退出码。
 */
import { existsSync, readFileSync } from "node:fs";
import { spawnSync } from "node:child_process";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const scriptDir = dirname(fileURLToPath(import.meta.url));
const envFilePath = process.env.E2E_ENV_FILE || resolve(scriptDir, "../../.env.e2e");

const REQUIRED_FIELDS = [
  "E2E_BASE_URL",
  "E2E_ADMIN_USER",
  "E2E_ADMIN_PASSWORD",
  "E2E_LLM_BASE_URL",
  "E2E_LLM_API_KEY",
  "E2E_LLM_MODEL",
  "E2E_AGENT_ID",
];

function fail(message) {
  console.error(`[FAIL] ${message}`);
  process.exit(1);
}

function parseEnvFile(path) {
  if (!existsSync(path)) {
    fail(`未找到 ${path}（请从仓库根目录 .env.e2e.example 复制创建并填入真实值）`);
  }
  const parsed = {};
  for (const line of readFileSync(path, "utf-8").split(/\r?\n/)) {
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
  return parsed;
}

const env = parseEnvFile(envFilePath);

// 1) 字段齐全性
const missing = REQUIRED_FIELDS.filter((key) => !env[key]);
if (missing.length > 0) {
  fail(`${envFilePath} 缺少必填字段: ${missing.join(", ")}`);
}
console.log(`[OK] .env.e2e 存在且字段齐全: ${envFilePath}`);

// 2) 实例探活（Node fetch，替代 curl）
const baseUrl = env.E2E_BASE_URL.replace(/\/+$/, "");
async function probe() {
  try {
    const resp = await fetch(`${baseUrl}/`, { redirect: "manual", signal: AbortSignal.timeout(8000) });
    return resp.status;
  } catch {
    return 0;
  }
}
const httpCode = await probe();
if (![200, 301, 302, 303, 307, 308].includes(httpCode)) {
  fail(`实例不可达: ${baseUrl} (HTTP ${httpCode || "none"}），请确认 supersonic 已启动`);
}
console.log(`[OK] 实例可达: ${baseUrl} (HTTP ${httpCode})`);

// 3) Node 版本检查（e2e.ts 依赖 Node 原生 TS 类型剥离，需 ≥22.18）
const nodeMajor = Number(process.versions.node.split(".")[0]);
const nodeMinor = Number(process.versions.node.split(".")[1]);
if (nodeMajor < 22 || (nodeMajor === 22 && nodeMinor < 18)) {
  fail(`Node >= 22.18 required (当前 ${process.versions.node}），e2e.ts 依赖原生 TypeScript 类型剥离`);
}

// 4) 依赖与浏览器就绪
function run(cmd, args, opts = {}) {
  const result = spawnSync(cmd, args, { stdio: "inherit", shell: process.platform === "win32", cwd: scriptDir, ...opts });
  if (result.status !== 0) {
    fail(`${cmd} ${args.join(" ")} 失败（exit=${result.status}）`);
  }
}

// npm 优先，无 npm 时回退 npmm 镜像命令（任务口径 npm/npmm）
function resolveNpmCommand() {
  for (const cmd of ["npm", "npmm"]) {
    const check = spawnSync(cmd, ["--version"], { stdio: "ignore", shell: process.platform === "win32" });
    if (check.status === 0) return cmd;
  }
  return "npm";
}

const npmCmd = resolveNpmCommand();
if (!existsSync(join(scriptDir, "node_modules", "playwright"))) {
  console.log(`[..] ${npmCmd} install（安装 playwright 依赖）`);
  run(npmCmd, ["install", "--no-fund", "--no-audit"]);
}

const chromePath = (env.E2E_CHROME_PATH || "").trim();
if (chromePath && existsSync(chromePath.startsWith("~") ? join(process.env.HOME || process.env.USERPROFILE || "", chromePath.slice(1)) : chromePath)) {
  console.log(`[OK] 使用 E2E_CHROME_PATH 指定浏览器: ${chromePath}（跳过 chromium 下载）`);
} else {
  console.log("[..] 确认 playwright chromium 就绪（npx playwright install chromium，已安装则秒过）");
  run("npx", ["playwright", "install", "chromium"]);
}

// 5) 执行 Playwright 走查脚本，退出码透传
console.log("[..] 运行 Playwright 走查: node e2e.ts");
const walkthrough = spawnSync("node", ["e2e.ts"], {
  stdio: "inherit",
  shell: process.platform === "win32",
  cwd: scriptDir,
});
const exitCode = walkthrough.status === null ? 1 : walkthrough.status;
if (exitCode === 0) {
  console.log("[OK] E2E 全部通过");
} else {
  console.error(`[FAIL] E2E 存在失败项（exit=${exitCode}）`);
}
process.exit(exitCode);
