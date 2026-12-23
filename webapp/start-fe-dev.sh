#!/bin/sh
# 前端开发服务器（supersonic-fe，端口 9000）。
#
# 实现已抽到 scripts/build-webapp.mjs，与 start-fe-dev.bat / start-fe-pnpm-workspace-dev.* 共用（issue #49）：
#   固定 pnpm 版本 + 整个工作区 --frozen-lockfile 安装 → supersonic-fe start（max dev）。
# 开发时 umi 经 alias 直接编译 chat-sdk 源码，不再需要 pnpm link 或 watch chat-sdk dist。
exec node "$(dirname "$0")/scripts/build-webapp.mjs" dev "$@"
