#!/bin/sh
# 前端开发服务器（supersonic-fe，端口 9000）——与 start-fe-dev.sh 等价，保留文件名兼容旧用法（issue #49）。
exec node "$(dirname "$0")/scripts/build-webapp.mjs" dev "$@"
