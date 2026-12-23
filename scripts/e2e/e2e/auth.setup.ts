/**
 * 登录态准备（setup 项目）：走真实登录表单，把 localStorage 中的 token 存为 storageState，
 * 供 chromium 项目的用例复用，避免每条用例重复登录。
 */
import { test as setup } from "@playwright/test";
import { login, screenshot } from "./support/chatbi";
import { STORAGE_STATE_PATH } from "./support/env";

setup("登录 admin 并保存登录态", async ({ page }, testInfo) => {
  await login(page);
  await screenshot(testInfo, page, "01-after-login.png");
  await page.context().storageState({ path: STORAGE_STATE_PATH });
});
