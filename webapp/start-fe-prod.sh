#!/bin/sh
# 前端生产构建（assembly/bin/supersonic-build.sh 以 `sh ./start-fe-prod.sh` 调用）。
#
# 实现已抽到 scripts/build-webapp.mjs，与 start-fe-prod.bat 共用同一份逻辑（issue #49）：
#   固定 pnpm 版本（package.json 的 packageManager）+ 整个工作区 --frozen-lockfile 安装
#   → supersonic-chat-sdk build → supersonic-fe build:os-local → verify-bundle 构建后校验 → 打包
# 步骤细节与构建链说明见 scripts/build-webapp.mjs 头注释和 README_CN.md。
exec node "$(dirname "$0")/scripts/build-webapp.mjs" prod "$@"
