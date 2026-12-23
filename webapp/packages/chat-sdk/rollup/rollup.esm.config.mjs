import basicConfig from './rollup.config.mjs'
import excludeDependenciesFromBundle from "rollup-plugin-exclude-dependencies-from-bundle"

// ESM 产物面向下游打包器（supersonic-fe 走 umi alias 直引 chat-sdk/src 源码，并不消费本文件；
// 外部使用方也是先经打包器再压缩），因此这里不做 terser 压缩/改名：
// 保留 buildTrendChartData 等函数名，便于 `grep` 核对产物是否包含最新源码（issue #46）。
// 需要压缩产物时用 build-umd（rollup.umd.config.mjs 仍走 terser）。
const config = {
  ...basicConfig,
  output: [
    {
      file: 'dist/index.es.js',
      format: 'es',
    },
  ],
  plugins: [
    ...basicConfig.plugins,
    excludeDependenciesFromBundle(),
  ],
}

export default config
