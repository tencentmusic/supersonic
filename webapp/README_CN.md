# supersonic webapp 前端工作区

pnpm workspace，两个包：

| 目录 | 包名（`pnpm --filter` 用这个名字） | 产物 |
| --- | --- | --- |
| `packages/chat-sdk` | `supersonic-chat-sdk` | `dist/index.es.js`（ESM，未压缩）+ 各目录 `.d.ts` |
| `packages/supersonic-fe` | `supersonic-fe` | `supersonic-webapp/`（`RUN_TYPE=local`）或 `dist/` |

> 包名是 `supersonic-chat-sdk`，不是 `chat-sdk`。`pnpm --filter chat-sdk build` 会打印
> `No projects matched the filters` 并以 **exit 0** 结束——脚本里用它不会报错，但什么也没构建。

工具链：Node 18.20.7 + pnpm 9.15.9（`package.json` 的 `packageManager` 字段；构建脚本用
`npx -y pnpm@<packageManager>` 固定版本，避免全局 pnpm 大版本不同导致 lockfile 被改写/依赖被重新解析）。

## 脚本：所有入口都是 `scripts/build-webapp.mjs` 的薄封装

| 用途 | macOS / Linux | Windows | 等价于 |
| --- | --- | --- | --- |
| 生产构建（含安装、校验、打包） | `sh ./start-fe-prod.sh` | `start-fe-prod.bat` | `node scripts/build-webapp.mjs prod`（`pnpm build:all`） |
| 开发服务器（端口 9000） | `sh ./start-fe-dev.sh` 或 `sh ./start-fe-pnpm-workspace-dev.sh` | `start-fe-dev.bat` 或 `start-fe-pnpm-workspace-dev.bat` | `node scripts/build-webapp.mjs dev`（`pnpm dev`） |
| 跳过安装的生产构建 | `sh ./start-fe-prod.sh --skip-install` | `start-fe-prod.bat --skip-install` | `pnpm build` |

`.sh` / `.bat` 只做一行转发，流程只维护一份（`scripts/build-webapp.mjs`，issue #49）；旧的
`pnpm i` 两遍 + `pnpm link --global` 流程已废弃——supersonic-fe 经 alias 直接编译 chat-sdk 源码，
开发与构建都不需要 chat-sdk 的 dist，也不需要 link。`--skip-tar` 可跳过打包。

## 构建链路：谁消费什么

```
packages/chat-sdk/src ──(umi alias: supersonic-chat-sdk → ../../chat-sdk/src)──┐
                                                                           ▼
                                                    supersonic-fe（max build）
                                                                           │
                                                           supersonic-webapp/  ← build-info.json 在这里
                                                                           │
                                     docker/Dockerfile.webapp COPY ──► nginx 镜像 supersonicbi/supersonic-webapp
```

1. **supersonic-fe 直接消费 chat-sdk 源码。** `packages/supersonic-fe/config/config.ts` 的
   `alias['supersonic-chat-sdk']` 指向 `packages/chat-sdk/src/`，webpack 编译的是源码；
   `chat-sdk/dist` **不是** supersonic-fe 的输入。chat-sdk 的源码改动只要在本次构建的目录里，就会进 bundle。
2. **`chat-sdk/dist/index.es.js` 是给包外消费/核对用的**（`rollup/rollup.esm.config.mjs`，依赖 external、
   不压缩不改名，所以可以直接 `grep` 函数名）。`dist/` 不入库，每个环境本地构建。
3. **`build-info.json`**（`config/buildInfoPlugin.ts`）随 supersonic-fe 产物输出，记录打进 bundle 的每个
   chat-sdk 源码文件的 sha256，以及构建时的 git commit。部署后访问 `/webapp/build-info.json` 即可知道
   镜像是哪份源码打出来的。
4. **`scripts/verify-bundle.mjs`** 用 `build-info.json` 和当前工作区源码逐文件比对，产物过期就让构建失败。

## 全量重建

```bash
cd webapp
sh ./start-fe-prod.sh        # assembly/bin/supersonic-build.sh 走的就是它；Windows 用 start-fe-prod.bat
```

`prod` 模式等价于：

```bash
npx -y pnpm@9.15.9 install --frozen-lockfile          # 整个工作区装一次（不要用 pnpm link）
npx -y pnpm@9.15.9 --filter supersonic-chat-sdk build  # → packages/chat-sdk/dist/index.es.js
npx -y pnpm@9.15.9 --filter supersonic-fe build:os-local # → packages/supersonic-fe/supersonic-webapp/
node scripts/verify-bundle.mjs                         # 产物必须是当前 chat-sdk 源码打的，否则失败
tar -zcvf supersonic-webapp.tar.gz -C packages/supersonic-fe ./supersonic-webapp   # Windows 10+ 自带 tar.exe
```

Windows 说明：脚本逻辑与 macOS/Linux 完全一致（同一份 Node 实现），差异只在 `.bat` 转发行；
`node.exe` / `tar.exe` 直接执行、`npx` 经 shell 执行以兼容 `.cmd`。Windows 实机验证待主机恢复后补，
当前验证口径为：`.sh` 实机端到端通过 + `.bat` 静态检查（`node scripts/check-bat-scripts.mjs`）。

## 核对产物是否包含某次源码修复

生产 bundle 经过压缩改名，**按标识符 grep（如 `grep buildTrendChartData umi.*.js`）永远是 0 命中**，
不能据此判断产物新旧。用下面三种方法：

```bash
cd webapp
# 1) chat-sdk ESM 产物（未压缩）：可以直接 grep 函数名
grep -n buildTrendChartData packages/chat-sdk/dist/index.es.js

# 2) supersonic-fe 产物：build-info.json 逐文件核对（新鲜度 + 必需模块）
node scripts/verify-bundle.mjs \
  --require-module src/utils/trendChartData.ts \
  --sdk-symbol buildTrendChartData

# 3) 压缩后的 bundle 用「结构特征」而不是标识符：属性名和字符串字面量不会被改名。
#    #36 修复的特征：类目列选取排除时间列（修复前是 showType==="CATEGORY"}) 没有后面的 && 条件）
grep -E 'showType==="CATEGORY"&&[A-Za-z_$][A-Za-z0-9_$]*\.bizName!==' packages/supersonic-fe/supersonic-webapp/umi.*.js
```

`verify-bundle.mjs` 其它选项：`--webapp-dir`、`--sdk-dist`、`--grep <regex>`（`--help` 查看全部）。

## 工具链状态对照表（issue #46 / #49 / #51）

命令都在 `webapp/` 下用 `pnpm --filter supersonic-fe <脚本>` 运行（Node 18.20.7，依赖用 `--frozen-lockfile` 安装）。
`@umijs/fabric@4` 自带 eslint 8.57 / stylelint 15.11 / prettier 2.8.8，各工具版本以它为准对齐。

| 命令 | 修复前 | 现在（确定性结果） | 存量告警 / 待办 |
| --- | --- | --- | --- |
| `lint:js`（eslint 8.57） | 基线崩溃：eslint 7.32 跑 fabric 的 eslint 8 规则（#49） | **0 errors / 250 warnings，exit 0** | `@typescript-eslint/no-unused-vars` 208、`ban-types` 21、`no-unused-expressions` 14、`prefer-const` 3、`react/jsx-key` 2、`no-empty-interface` 1、`self-closing-comp` 1（5 条规则降 warn，见 `.eslintrc.js`） |
| `lint:style`（stylelint 15.11） | 基线崩溃：stylelint 13.13 跑 fabric 的 15 配置，`node.rangeBy is not a function`（#51） | **0 errors / 621 warnings，exit 0** | `rule-empty-line-before` 296、`color-function-notation` 109、`length-zero-no-unit` 84、`alpha-value-notation` 57、`font-family-name-quotes` 14、`no-redundant-longhand-properties` 13、`number-max-precision` 10、`value-keyword-case` 9、其余 ≤6（18 条规则降 warn，见 `.stylelintrc.js`） |
| `lint:prettier`（prettier 2.8.8） | 53 个文件不合规，exit 1（#51） | **全部合规，exit 0** | 53 个文件已全量格式化（`prettier --write --end-of-line auto`）；字体 / 图片等二进制资源已加入 `.prettierignore` |
| `lint`（三条串联） | 第一步 `max g tmp` 即崩（Umi 3 遗留，Generator tmp not found） | **exit 0** | `max g tmp` 已从脚本移除 |
| `tsc`（typescript 5.4.5，经 `typescript5` 别名） | TS 4.9 在 `@ant-design/pro-form` d.ts 的 TS 5 语法上报 20 个语法错误，**跳过全部语义检查**（#51） | **真实语义检查：703 errors，exit 2，清单确定** | 见下「tsc 存量」；不是 0，但从此可见 |
| `build` / `verify:bundle` | chat-sdk 源码修复进不了产物（#46） | `build-info.json` + 逐文件 sha256 校验通过 | — |

### tsc 存量（703，按错误码）

`@antv/xflow` 未安装却被 `SemanticModel/HeadlessFlows`、`SemanticFlows`、`SemanticGraph` 引用（生产 bundle 里也没有 xflow，
这些目录目前是编译不到的死代码或缺失依赖）：`TS2307` 71 + 连带的 `TS7031` 26 / `TS2347` 11 / `TS2304` 7 等。
其余为真实类型债：`TS7006` 隐式 any 参数 214、`TS6133` 未使用变量/导入 164、`TS2322` 60、`TS2345` 42、`TS2339` 39、
`TS2353` 12、`TS18048` 11。这些此前从未被报出（`max build` 走 babel/swc 不做类型检查，tsc 又被语法错误截断）。

- `typescript5` 是 `npm:typescript@5.4.5` 的别名 devDependency：只给 `tsc` 脚本用，不动 `typescript ^4.0.3`
  （它是 `@umijs/max@4.2.5` 等 umi 包的可选 peer，改它会让 lockfile 里整条 umi 快照链换 peer 键）。
- `tsc` 脚本 = `max setup && node node_modules/typescript5/bin/tsc --noEmit`：`src` 里的 `@@/…` 指向 `.umi` 生成目录，
  构建脚本会清掉它，不先 `max setup` 结果会随构建状态漂移（703 ↔ 758）；`tsconfig` 的 `exclude` 同时排除
  `src/.umi` 与 `src/.umi-production`；`skipLibCheck: true` 保持不变。
- 清零不在本单范围：建议按目录逐步处理，或先决定 HeadlessFlows / SemanticFlows / SemanticGraph 的去留。

## 部署 webapp 镜像并验证

```bash
# 在包含目标修复的 checkout 里先完成上面的全量重建，然后在仓库根目录：
docker build -f docker/Dockerfile.webapp -t supersonicbi/supersonic-webapp:<tag> .
cd <部署目录>/docker && docker compose up -d --no-deps supersonic_webapp   # 只替换前端容器
curl -s http://localhost:9080/webapp/build-info.json | head          # 核对 gitCommit 与预期一致
cd scripts/e2e && npx playwright test                                 # 浏览器端到端验收（@playwright/test，见 e2e-spec.md）
```

## issue #46 复盘：为什么 #36 的修复「在线上是死代码」

- 线上 bundle 实际是 09:34 从 `dev@c61358654` 构建的，而 #36 的修复 09:37 才合入 `zt8989/mcp`——
  构建源码本身不含修复，与 `chat-sdk/dist` 新旧无关。
- 当时用来判断「产物陈旧」的依据 `grep buildTrendChartData` 命中 0，是压缩改名造成的假阴性。
- 管道本身确有坑，已在本分支修掉：`pnpm --filter chat-sdk` 静默空匹配；根 `package.json` 残留的
  `link:` 依赖让 `pnpm install --frozen-lockfile` 失败；`start-fe-prod.sh` 依赖 `pnpm link --global`；
  构建结束没有任何产物新鲜度校验；镜像里没有「由哪份源码构建」的记录。
