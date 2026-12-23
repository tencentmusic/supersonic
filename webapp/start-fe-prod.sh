#!/bin/bash
# 前端生产构建（assembly/bin/supersonic-build.sh 以 `sh ./start-fe-prod.sh` 调用，需保持 sh 兼容）。
#
# 构建链（issue #46，详见 webapp/README_CN.md「构建链路」）：
#   1. webapp 工作区一次安装：pnpm workspace + --frozen-lockfile，pnpm 版本由 PNPM_VERSION 固定
#   2. supersonic-chat-sdk → packages/chat-sdk/dist/index.es.js（ESM 产物，未压缩，可 grep 核对）
#   3. supersonic-fe → packages/supersonic-fe/supersonic-webapp/
#      umi alias 把 supersonic-chat-sdk 直指 packages/chat-sdk/src 源码，bundle 消费的是源码而非 dist
#   4. scripts/verify-bundle.mjs：校验产物含「当前」chat-sdk 源码（build-info.json 逐文件比对 sha256），
#      不一致即构建失败，避免把过期产物打进镜像
#   5. 打包 supersonic-webapp.tar.gz（顶层目录 supersonic-webapp/，供 supersonic-build.sh 解包）
#
# 注意：包名是 supersonic-chat-sdk（不是 chat-sdk），`pnpm --filter chat-sdk ...` 会静默匹配不到任何项目。

PNPM_VERSION=${PNPM_VERSION:-9.15.9}

start=$(date +%s)

node_version=$(node -v)

major_version=$(echo $node_version | cut -d'.' -f1 | tr -d 'v')

if [ $major_version -ge 17 ]; then
  export NODE_OPTIONS=--openssl-legacy-provider
fi

script_dir=$(cd "$(dirname "$0")"; pwd)
cd "$script_dir"

# 固定 pnpm 版本：全局 pnpm 可能是别的大版本（会改写 lockfile / 重新解析依赖），统一走 npx 取固定版本
pnpm() {
  npx -y "pnpm@${PNPM_VERSION}" "$@"
}

rm -f supersonic-webapp.tar.gz

rm -rf ./packages/supersonic-fe/src/.umi ./packages/supersonic-fe/src/.umi-production

pnpm install --frozen-lockfile
if [ $? -ne 0 ]; then
    echo "Failed to install webapp dependencies."
    exit 1
fi

pnpm --filter supersonic-chat-sdk build
if [ $? -ne 0 ]; then
    echo "Failed to build chat sdk."
    exit 1
fi

pnpm --filter supersonic-fe build:os-local
if [ $? -ne 0 ]; then
    echo "Failed to build supersonic-fe."
    exit 1
fi

node scripts/verify-bundle.mjs
if [ $? -ne 0 ]; then
    echo "Failed to verify webapp bundle against chat-sdk sources."
    exit 1
fi

tar -zcvf supersonic-webapp.tar.gz -C ./packages/supersonic-fe ./supersonic-webapp

end=$(date +%s)

take=$(( end - start ))

echo Time taken to execute commands is ${take} seconds.
