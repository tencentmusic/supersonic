# ChatBI E2E 验收规范（@playwright/test 标准形态，issue #39）

> 主路径：`scripts/e2e` 内 `npx playwright test`（或 `npm run test:e2e`）：登录 → 新对话 → Q1 → Q2 → 折线图，断言与截图全自动，任一失败退出码非 0。
> 本文档同时保留人工浏览器走查清单，作为自动化不可用时的兜底（例如只剩无头浏览器受限的环境）。

## 1. 目录与运行（scripts/e2e）

```
scripts/e2e/
├── package.json          # @playwright/test + dotenv + typescript；scripts: test:e2e / test:e2e:ui / test:e2e:debug / test:e2e:report
├── playwright.config.ts  # testDir ./e2e；use.baseURL 读 .env.e2e；chromium 单浏览器；trace on-first-retry；无 webServer
├── global-setup.ts       # 探测 E2E_BASE_URL 可达，不可达直接报错
├── tsconfig.json
└── e2e/
    ├── auth.setup.ts     # setup 项目：登录 admin，登录态存 e2e/.auth/state.json（gitignore）
    ├── chatbi.spec.ts    # chromium 项目：新对话 → Q1 → Q2（serial，共用一个页面）
    └── support/
        ├── env.ts        # .env.e2e 加载与必填校验（config / global-setup / 用例共用）
        └── chatbi.ts     # 页面动作：login / openChatPage / startNewConversation / askQuestion / waitForAnswerCard / screenshot
```

首次使用：

```bash
cd scripts/e2e
npm install
npx playwright install chromium      # 仅当未设置 E2E_CHROME_PATH 时需要
npm run test:e2e                     # 等同 npx playwright test
```

| 命令 | 用途 |
| --- | --- |
| `npm run test:e2e` | 无头跑全部用例；list + HTML 报告（`playwright-report/`，失败时自动打开） |
| `npm run test:e2e:ui` | Playwright UI 模式：逐条运行、看每步定位与截图 |
| `npm run test:e2e:debug` | Playwright Inspector，默认有头，可断点单步 |
| `npm run test:e2e:report` | 重新打开上一次的 HTML 报告 |
| `npx playwright test --project=chromium` | 跳过 setup 项目复用已有登录态（`e2e/.auth/state.json`） |
| `npm run typecheck` | `tsc --noEmit` |

产物：`test-results/<项目>/<用例>/` 下的关键状态截图（`01-after-login.png`、`02-empty-chat.png`、`03-q1-answer.png`、`04-q2-answer.png`）、结果行 `q1-rows.json` / `q2-rows.json`，失败用例自动附 screenshot / trace；`test-results/`、`playwright-report/`、`e2e/.auth/` 均不入库。

## 2. 前置条件

| 检查项 | 自动化行为 | 人工走查口径 |
| --- | --- | --- |
| `.env.e2e` 存在且字段齐全 | `e2e/support/env.ts` 在加载配置时校验 7 个必填字段，缺一即报错 | 对照 `.env.e2e.example` 核对 |
| 实例可达 | `global-setup.ts` fetch 探活 `E2E_BASE_URL`（200/3xx 视为可达） | 浏览器打开 `E2E_BASE_URL` 能出登录页 |
| LLM 网关 | 读 `.env.e2e`（`E2E_LLM_*`，实例侧配置，E2E 不直连） | 实例 chat model 已绑定 magpie 网关（agentId=5 可答问题） |
| 浏览器 | `E2E_CHROME_PATH` 指定或 playwright 自带 chromium | 用本机 Chrome |

`.env.e2e` 字段说明（模板 `.env.e2e.example`；进程环境变量优先于文件，`E2E_ENV_FILE` 可指定其它路径）：

- `E2E_BASE_URL`：目标 supersonic 实例地址（如 `http://localhost:9080`），实例须已启动（配置不含 webServer）。
- `E2E_ADMIN_USER` / `E2E_ADMIN_PASSWORD`：登录账号（admin/123456），`auth.setup.ts` 走真实登录表单。
- `E2E_AGENT_ID`：走查目标助理 id（默认 5 = winbuddy 助理）。
- `E2E_LLM_BASE_URL` / `E2E_LLM_API_KEY` / `E2E_LLM_MODEL`：实例侧 LLM 配置（magpie 网关），起实例/绑模型时使用；E2E 不直连，但与集成测试共用本文件，缺失视为配置不完整。
- `E2E_CHROME_PATH`：可选，Chrome/Chromium 可执行文件路径，作为 `launchOptions.executablePath`；留空用 playwright 自带 chromium。
- `E2E_Q1_USER` / `E2E_Q1_MIN_COUNT`：Q1 断言口径（默认 233151 / ≥410，数据增长只会更大）。

## 3. 用例与断言（e2e/chatbi.spec.ts）

1. **登录**（`auth.setup.ts`，setup 项目）：打开 `E2E_BASE_URL`，填用户名/密码，点「登录」；断言登录框消失且 URL 离开登录页。截图 `01-after-login.png`，登录态写入 `storageState` 供后续复用。
2. **新对话**：打开 `/webapp/chat/?agentId=<E2E_AGENT_ID>`，等输入框（`#chatInput`）就绪，断言 URL 带 agentId，点「新对话」，断言出现助理欢迎语（空会话）。截图 `02-empty-chat.png`。
3. **Q1「哪位用户的消息最多？」**：发送后等待 `/api/chat/query/parse` 与 `/api/chat/query/execute`。断言：候选数 = 1（单候选直接执行）；`queryState=SUCCESS`；结果行 > 0 且命中用户 `E2E_Q1_USER`；该用户计数 ≥ `E2E_Q1_MIN_COUNT`；DOM 渲染出该用户。结果行落盘 `q1-rows.json`，截图 `03-q1-answer.png`。
   已知非确定性：LLM 偶发把本问解析成明细模式（queryType=DETAIL，结果只有用户列、没有计数），此时断言失败并在消息里给出结果列与 queryType；配置 `retries: 1`（CI 为 2）重试一次并记 trace，重试才通过的标为 flaky。
4. **Q2「最近7天每天有多少会话？」**：断言：`queryState=SUCCESS`；按天聚合生效（结果 ≥2 行，每行含 `20xx-xx-xx` 日期且计数 >0，不再是原始时间戳明细）；折线图渲染（`canvas` 可见、图表类型显示「折线图」）；图表形态为「日期在 X 轴、单指标单系列、无图例」——从 React Fiber 里的 useRef 读 ECharts `getOption()`（`readEChartsOption`），断言 `series` 恰 1 条、`xAxis[0].data` ≥2 个且全是日期、无图例（#36 回归：修复前日期被透视成系列、图例=日期、X 轴坍缩单点）。行数据附加为 `q2-rows.json`，图表形态附加为 `q2-chart-option.json`，截图 `04-q2-answer.png`。
5. **执行方式**：三条用例 `serial`，共用同一页面；任一环失败后续跳过。整次运行退出码非 0 即不通过。

## 4. 多候选卡片验收（人工补充项）

Q1/Q2 为单候选直执行（用例已断言候选数 = 1）；多候选卡片渲染路径（#27 修复）的验收口径：

- 用模糊探针（如「消息统计」）触发多候选时，页面应渲染候选卡片（不再静默）；
- 卡片显示候选的数据集/指标/维度；点选候选后执行出答案卡；
- 若 Q1/Q2 偶发返回多候选，自动化会以「候选数 = 1」断言失败并附截图，按本节人工核对候选卡后重跑。

## 5. 验收判定

- **自动化**：`npm run test:e2e` 退出码 0（setup 1 条 + chromium 3 条全部通过），`test-results/` 下 4 张关键截图齐全、`q2-rows.json` 行数 ≥2 → 通过。
- **人工兜底**：按第 3 节逐项核对，截图命名与用例一致，多候选按第 4 节补充。
- 已知非验收项（记录即可）：表头列名带下划线原样显示；意图解析「下钻维度」重复截断（#30 已修重复，文案展示另有小瑕疵）。
