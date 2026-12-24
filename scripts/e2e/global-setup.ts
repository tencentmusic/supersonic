/**
 * 全局前置：探测 E2E_BASE_URL 指向的实例可达。
 * playwright.config.ts 不含 webServer 块，实例由外部提前启动；不可达时在这里直接给出明确错误，而不是等 page.goto 超时。
 */
import { env } from "./e2e/support/env";

const REACHABLE_STATUS = new Set([200, 301, 302, 303, 307, 308]);

export default async function globalSetup(): Promise<void> {
  let status = 0;
  try {
    const response = await fetch(`${env.baseUrl}/`, { redirect: "manual", signal: AbortSignal.timeout(8_000) });
    status = response.status;
  } catch {
    status = 0;
  }
  if (!REACHABLE_STATUS.has(status)) {
    throw new Error(
      `[E2E] 实例不可达：${env.baseUrl}（HTTP ${status || "none"}），请先启动 supersonic 再运行 E2E`,
    );
  }
}
