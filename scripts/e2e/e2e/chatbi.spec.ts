/**
 * ChatBI 走查用例（issue #39）。顺序执行、共用同一页面：
 *   1. 新对话：进入聊天页并创建空会话
 *   2. Q1「哪位用户的消息最多？」：答案卡 queryState=SUCCESS，结果命中用户 E2E_Q1_USER 且计数 ≥ E2E_Q1_MIN_COUNT
 *   3. Q2「最近7天每天有多少会话？」：queryState=SUCCESS，按天聚合行 ≥2 且每行含日期与正计数，折线图渲染，
 *      且图表形态为「日期在 X 轴、单指标单系列、无图例」（#36 回归：修复前日期被透视成系列、X 轴坍缩单点）
 * 登录态由 auth.setup.ts（setup 项目）写入 storageState，本文件不重复登录。
 */
import { expect, test, type Page } from "@playwright/test";
import {
  askQuestion,
  attachJson,
  attachRows,
  candidateCount,
  chatInput,
  numericValues,
  openChatPage,
  readEChartsOption,
  screenshot,
  startNewConversation,
  trendChartShape,
  visible,
  waitForAnswerCard,
} from "./support/chatbi";
import { env } from "./support/env";

const Q1 = "哪位用户的消息最多？";
const Q2 = "最近7天每天有多少会话？";
const DATE_PATTERN = /20\d\d-\d\d-\d\d/;
// X 轴类目：buildTrendChartData 把 yyyy-MM-dd 格式化成 MM-DD，其它形态原样保留
const X_AXIS_DATE_PATTERN = /^(\d{4}-\d{2}(-\d{2})?|\d{2}-\d{2})$/;

// 走查是顺序流程（新对话 → Q1 → Q2 共用同一页面），任一环失败则后续用例跳过
test.describe.configure({ mode: "serial" });

let page: Page;

test.beforeAll(async ({ browser }) => {
  // 手动创建上下文以跨用例复用页面；playwright 会自动套用 use 里的 storageState / baseURL / viewport
  page = await browser.newPage();
});

test.afterAll(async () => {
  await page.close();
});

/** 用户 id 在页面上可能带千分位（233,151），生成兼容两种形态的文本匹配。 */
function userTextPattern(user: string): RegExp {
  return new RegExp(user.replace(/(\d)(?=(\d{3})+$)/g, "$1,?"));
}

test("新对话：进入聊天页并创建空会话", async () => {
  const testInfo = test.info();
  await openChatPage(page);
  await expect(page).toHaveURL(new RegExp(`agentId=${env.agentId}`));
  await startNewConversation(page);
  await screenshot(testInfo, page, "02-empty-chat.png");
});

test("Q1 哪位用户的消息最多？：答案卡 SUCCESS，命中用户且计数达阈值", async () => {
  const testInfo = test.info();
  const { parse, execute } = await askQuestion(page, chatInput(page), Q1);

  // 单候选时前端直接执行；多候选只渲染候选卡、不自动执行，属于人工走查项（见 e2e-spec.md 第 4 节）
  expect(candidateCount(parse), `候选数（多候选不会自动执行）；parse.state=${parse.state}`).toBe(1);
  expect(execute.queryState, execute.errorMsg ?? execute.msg).toBe("SUCCESS");

  const rows = execute.queryResults ?? [];
  expect(rows.length, "结果行数").toBeGreaterThan(0);
  await attachRows(testInfo, "q1-rows.json", rows);
  const hasUser = rows.some((row) =>
    Object.values(row).some((value) => String(value).trim() === env.q1User),
  );
  expect(hasUser, `结果应命中用户 ${env.q1User}`).toBe(true);
  const count = Math.max(
    ...rows.flatMap(numericValues).filter((value) => value !== Number(env.q1User)),
  );
  // 若 LLM 把问题解析成明细模式（queryType=DETAIL），结果只有用户列、没有计数，此处会失败并给出列名
  expect(
    count,
    `用户 ${env.q1User} 的消息数（结果列：${Object.keys(rows[0] ?? {}).join(", ")}；queryType=${execute.chatContext?.queryType}）`,
  ).toBeGreaterThanOrEqual(env.q1MinCount);

  await waitForAnswerCard(page);
  // 答案卡在 DOM 中渲染出该用户，保证截图里是结果而不是 loading
  await expect(visible(page.getByText(userTextPattern(env.q1User))).first()).toBeVisible({ timeout: 60_000 });
  await screenshot(testInfo, page, "03-q1-answer.png");
});

test("Q2 最近7天每天有多少会话？：按天聚合多行、每行含日期与正计数、折线图日期在 X 轴且单系列", async () => {
  const testInfo = test.info();
  const { parse, execute } = await askQuestion(page, chatInput(page), Q2);
  expect(candidateCount(parse), `候选数（多候选不会自动执行）；parse.state=${parse.state}`).toBe(1);
  expect(execute.queryState, execute.errorMsg ?? execute.msg).toBe("SUCCESS");

  const rows = execute.queryResults ?? [];
  expect(rows.length, "按天聚合行数").toBeGreaterThanOrEqual(2);
  for (const row of rows) {
    const text = JSON.stringify(row);
    expect(text, "每行应含 yyyy-MM-dd 日期").toMatch(DATE_PATTERN);
    // 上限排除 20261217 这类日期形态的数值，只认合理范围内的计数
    expect(numericValues(row).some((value) => value > 0 && value < 100000), `每行应含正计数：${text}`).toBe(true);
  }
  await attachRows(testInfo, "q2-rows.json", rows);

  await waitForAnswerCard(page);
  // 图表：MetricTrend 默认折线图（ECharts canvas），图表类型下拉显示「折线图」
  await expect(visible(page.locator("canvas")).first()).toBeVisible({ timeout: 60_000 });
  await expect(visible(page.getByText("折线图")).first()).toBeVisible();
  // 只等 ECharts 入场动画结束，让截图完整；不是正确性等待
  await page.waitForTimeout(1500);

  // 图表形态（#36 回归）：日期是 X 轴类目、指标只有一条系列、没有图例。
  // 修复前的形态是 series=各日期、图例=日期、X 轴只剩一个点
  const shape = trendChartShape(await readEChartsOption(page));
  await attachJson(testInfo, "q2-chart-option.json", shape);
  expect(shape.seriesCount, `系列数（应为单指标单系列）：${JSON.stringify(shape.seriesNames)}`).toBe(1);
  expect(shape.xAxisData.length, "X 轴类目数（应为按天聚合的多个日期）").toBeGreaterThanOrEqual(2);
  for (const value of shape.xAxisData) {
    expect(String(value), `X 轴类目应为日期：${JSON.stringify(shape.xAxisData)}`).toMatch(X_AXIS_DATE_PATTERN);
  }
  const legendShown = Array.isArray(shape.legend)
    ? shape.legend.some((item: { show?: boolean }) => item?.show !== false)
    : false;
  expect(legendShown, `不应有图例（图例=日期即旧的透视 bug）：${JSON.stringify(shape.legend)}`).toBe(false);

  await screenshot(testInfo, page, "04-q2-answer.png");
});
