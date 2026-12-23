# ChatBI E2E 截图验收规范（Playwright 自动化版，issue #39）

> 主路径：`scripts/e2e/run-e2e.sh`（Playwright 可执行走查，截图/断言全自动；内部委托跨平台实现 `run-e2e.js`，Windows 可直接 `node run-e2e.js`）。
> 本文档同时保留人工浏览器走查清单作为备用（自动化不可用时的兜底，例如仅剩无头浏览器受限的环境）。

## 1. 前置条件（自动化由 run-e2e.sh 自动完成，人工走查时手动核对）

| 检查项 | 自动化行为 | 人工走查口径 |
| --- | --- | --- |
| `.env.e2e` 存在且字段齐全 | 解析 `.env.e2e` 并校验必填字段 | 对照 `.env.e2e.example` 核对 7 个必填字段 |
| 实例可达 | Node fetch 探活 `E2E_BASE_URL` | 浏览器打开 `E2E_BASE_URL` 能出登录页 |
| LLM 网关 | 读 `.env.e2e`（E2E_LLM_*，实例侧配置） | 实例 chat model 已绑定 magpie 网关（agentId=5 可答问题） |
| 浏览器 | `E2E_CHROME_PATH` 指定或自动下载 chromium | 用本机 Chrome |

`.env.e2e` 字段说明（模板 `.env.e2e.example`）：

- `E2E_BASE_URL`：目标 supersonic 实例地址（如 `http://localhost:9080`）。
- `E2E_ADMIN_USER` / `E2E_ADMIN_PASSWORD`：登录账号（admin/123456）。
- `E2E_AGENT_ID`：走查目标助理 id（默认 5 = winbuddy 助理）。
- `E2E_LLM_BASE_URL` / `E2E_LLM_API_KEY` / `E2E_LLM_MODEL`：实例侧 LLM 配置（magpie 网关），起实例/绑模型时使用，脚本不直连。
- `E2E_CHROME_PATH`：可选，Chrome/Chromium 可执行文件路径；未设置时用 playwright 默认浏览器（首次自动下载）。
- `E2E_Q1_USER` / `E2E_Q1_MIN_COUNT`：Q1 断言口径（默认 233151 / ≥410，数据增长只会更大）。

## 2. 走查流程（Playwright 脚本 = e2e.ts 的步骤）

1. **登录**：打开 `E2E_BASE_URL`，`page.fill` 用户名/密码（触发 React onChange，无需原生 setter），点「登录」，断言登录框消失、跳转到管理页。截图 `01-after-login.png`。
2. **进入聊天页**：`/webapp/chat/?agentId=<E2E_AGENT_ID>`，等 AntD 输入框就绪，点「新对话」创建全新空会话（不复用历史对话）。截图 `02-empty-chat.png`。
3. **Q1「哪位用户的消息最多？」**：发送后等待 `/api/chat/query/parse`（候选数）与 `/api/chat/query/execute`（权威结果 JSON），等答案卡 DOM 渲染后截图 `03-q1-answer.png`。断言：`queryState=SUCCESS`；结果含用户 `233151`（DOM 或 JSON）；计数 ≥ `E2E_Q1_MIN_COUNT`（默认 410，随数据增长只增不减）。
4. **Q2「最近7天每天有多少会话？」**：同链路发送，断言：`queryState=SUCCESS`；按天聚合生效（结果 ≥2 行，每行含 `20xx-xx-xx` 日期且计数 >0；不再是原始时间戳明细）。截图 `04-q2-answer.png`，行数据落盘 `04-q2-rows.json`。
5. **折线图**：等 canvas/「折线图」渲染，截图 `05-q2-linechart.png`。
6. **收尾**：整页截图 `06-final-state.png`；异常时自动留 `99-error-state.png` 现场。
7. **摘要**：逐项输出 PASS/FAIL；任一失败进程退出码非 0（可接 CI 门禁）。

## 3. 多候选卡片验收（人工补充项）

Q1/Q2 当前为单候选直执行；多候选卡片渲染路径（#27 修复）的验收口径：

- 用模糊探针（如「消息统计」）触发多候选时，页面应渲染候选卡片（不再静默）；
- 卡片显示候选的数据集/指标/维度；点选候选后执行出答案卡；
- 若三问均为单候选（LLM 配置完备时的常态），在摘要中记「多候选路径未触发」即可，不算失败。

## 4. 验收判定

- **自动化**：`run-e2e.sh` 退出码 0 且 screenshots/ 下 6 张截图齐全 → 通过。
- **人工兜底**：按第 2 节逐项核对，截图命名与脚本一致，多候选按第 3 节补充。
- 已知非验收项（记录即可）：表头列名带下划线原样显示；意图解析「下钻维度」重复截断（#30 已修重复，文案展示另有小瑕疵）。
