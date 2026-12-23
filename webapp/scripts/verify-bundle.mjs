#!/usr/bin/env node
/**
 * 校验 supersonic-fe 产物是否包含「当前工作区」的 chat-sdk 源码（issue #46）。
 *
 * 为什么需要它：生产 bundle 经过压缩改名，按标识符 grep（如 buildTrendChartData）在压缩产物上
 * 必然是 0 命中，不能用来判断产物新旧。supersonic-fe 构建时由 config/buildInfoPlugin.ts 把
 * 打进 bundle 的 chat-sdk 源码模块及文件 sha256 记到 <webapp-dir>/build-info.json；
 * 本脚本逐文件与当前源码比对，任何不一致都判定产物过期并以非 0 退出，让构建直接失败。
 *
 * 用法（在 webapp/ 目录下）：
 *   node scripts/verify-bundle.mjs [选项]
 *     --webapp-dir <dir>     supersonic-fe 产物目录，默认 packages/supersonic-fe/supersonic-webapp
 *     --sdk-dist <file>      chat-sdk ESM 产物，默认 packages/chat-sdk/dist/index.es.js；
 *                            校验存在、非空、且不早于任一 chat-sdk 源码文件
 *     --sdk-symbol <name>    额外要求 --sdk-dist 文本中出现该标识符（ESM 产物未压缩，可 grep）
 *     --require-module <rel> 要求 build-info.json 里出现该 chat-sdk 模块（相对 packages/chat-sdk，
 *                            如 src/utils/trendChartData.ts，可重复），默认要求 src/index.tsx
 *     --grep <regex>         额外要求产物目录下任一 *.js 匹配该正则（可用于压缩后的结构特征断言）
 *
 * 退出码：0 全部通过；1 存在失败项；2 参数/路径错误。
 */
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const webappRoot = resolve(dirname(fileURLToPath(import.meta.url)), '..');
// build-info.json 的模块 key 相对 packages/chat-sdk/（如 src/utils/trendChartData.ts）
const CHAT_SDK_PACKAGE = join(webappRoot, 'packages', 'chat-sdk');
const CHAT_SDK_SRC = join(CHAT_SDK_PACKAGE, 'src');

function parseArgs(argv) {
  const opts = {
    webappDir: join(webappRoot, 'packages', 'supersonic-fe', 'supersonic-webapp'),
    sdkDist: join(webappRoot, 'packages', 'chat-sdk', 'dist', 'index.es.js'),
    sdkSymbol: null,
    requireModules: [],
    grep: null,
  };
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    const next = () => {
      i += 1;
      if (i >= argv.length) {
        console.error(`[FAIL] ${arg} 缺少参数值`);
        process.exit(2);
      }
      return argv[i];
    };
    switch (arg) {
      case '--webapp-dir':
        opts.webappDir = resolve(next());
        break;
      case '--sdk-dist':
        opts.sdkDist = resolve(next());
        break;
      case '--sdk-symbol':
        opts.sdkSymbol = next();
        break;
      case '--require-module':
        opts.requireModules.push(next());
        break;
      case '--grep':
        opts.grep = new RegExp(next());
        break;
      case '-h':
      case '--help':
        console.log(
          readFileSync(fileURLToPath(import.meta.url), 'utf-8')
            .split('\n')
            .filter(l => l.startsWith(' *'))
            .map(l => l.slice(3))
            .join('\n'),
        );
        process.exit(0);
      default:
        console.error(`[FAIL] 未知参数 ${arg}`);
        process.exit(2);
    }
  }
  if (opts.requireModules.length === 0) opts.requireModules.push('src/index.tsx');
  return opts;
}

const results = [];
function record(name, passed, detail) {
  results.push({ name, passed, detail });
  console.log(`[${passed ? 'OK' : 'FAIL'}] ${name}${detail ? ` — ${detail}` : ''}`);
}

function sha256(file) {
  return createHash('sha256').update(readFileSync(file)).digest('hex');
}

function walk(dir, out = []) {
  if (!existsSync(dir)) return out;
  for (const entry of readdirSync(dir)) {
    const full = join(dir, entry);
    if (statSync(full).isDirectory()) walk(full, out);
    else out.push(full);
  }
  return out;
}

function verifyBuildInfo(opts) {
  const infoPath = join(opts.webappDir, 'build-info.json');
  if (!existsSync(infoPath)) {
    record(
      'build-info.json 存在',
      false,
      `${infoPath} 不存在（产物未由带 buildInfoPlugin 的 supersonic-fe 构建生成，或目录不对）`,
    );
    return null;
  }
  let info;
  try {
    info = JSON.parse(readFileSync(infoPath, 'utf-8'));
  } catch (error) {
    record('build-info.json 存在', false, `无法解析: ${error.message}`);
    return null;
  }
  record(
    'build-info.json 存在',
    true,
    `gitCommit=${info.gitCommit ?? 'n/a'} gitDirty=${info.gitDirty ?? 'n/a'} builtAt=${info.builtAt} node=${info.node}`,
  );

  const modules = info?.chatSdk?.modules ?? {};
  const rels = Object.keys(modules);
  record('bundle 含 chat-sdk 源码模块', rels.length > 0, `模块数=${rels.length}`);
  const sourceRootOk = info?.chatSdk?.sourceRoot === 'packages/chat-sdk/';
  record(
    'build-info.json 的 sourceRoot 约定一致',
    sourceRootOk,
    sourceRootOk ? 'packages/chat-sdk/' : `实际 ${info?.chatSdk?.sourceRoot}，与 verify-bundle.mjs 的路径约定不符`,
  );

  const missing = opts.requireModules.filter(rel => !(rel in modules));
  record(
    '必需模块已打进 bundle',
    missing.length === 0,
    missing.length === 0 ? opts.requireModules.join(', ') : `缺少 ${missing.join(', ')}`,
  );

  const stale = [];
  const unreadable = [];
  for (const rel of rels) {
    const file = join(CHAT_SDK_PACKAGE, rel);
    if (!existsSync(file)) {
      unreadable.push(`${rel} (源码文件不存在)`);
      continue;
    }
    if (modules[rel].sha256 !== sha256(file)) stale.push(rel);
  }
  record('产物与当前 chat-sdk 源码逐文件一致', stale.length === 0, stale.length === 0 ? `比对 ${rels.length} 个文件` : `过期文件: ${stale.join(', ')}`);
  record('清单中的源码文件均可读取', unreadable.length === 0, unreadable.length === 0 ? '' : unreadable.join('; '));
  return info;
}

function verifySdkDist(opts) {
  if (!existsSync(opts.sdkDist)) {
    record('chat-sdk ESM 产物存在', false, `${opts.sdkDist} 不存在，先执行 pnpm run build:sdk`);
    return;
  }
  const distStat = statSync(opts.sdkDist);
  const newestSource = walk(CHAT_SDK_SRC)
    .filter(f => /\.(ts|tsx|js|jsx|less|css)$/.test(f))
    .map(f => ({ f, mtime: statSync(f).mtimeMs }))
    .sort((a, b) => b.mtime - a.mtime)[0];
  const fresh = distStat.size > 0 && (!newestSource || distStat.mtimeMs >= newestSource.mtime);
  record(
    'chat-sdk ESM 产物不早于源码',
    fresh,
    fresh ? `${opts.sdkDist} (${distStat.size} bytes)` : `产物早于 ${newestSource?.f} 或为空`,
  );
  if (opts.sdkSymbol) {
    const text = readFileSync(opts.sdkDist, 'utf-8');
    const count = text.split(opts.sdkSymbol).length - 1;
    record(`chat-sdk ESM 产物含 ${opts.sdkSymbol}`, count > 0, `命中 ${count} 次`);
  }
}

function verifyGrep(opts) {
  if (!opts.grep) return;
  const hits = walk(opts.webappDir)
    .filter(f => f.endsWith('.js'))
    .filter(f => opts.grep.test(readFileSync(f, 'utf-8')));
  record(`产物 *.js 匹配 /${opts.grep.source}/`, hits.length > 0, hits.map(h => h.replace(`${opts.webappDir}/`, '')).join(', ') || '无命中');
}

const opts = parseArgs(process.argv.slice(2));
verifyBuildInfo(opts);
verifySdkDist(opts);
verifyGrep(opts);

const failed = results.filter(r => !r.passed);
console.log(`\n校验 ${results.length} 项，通过 ${results.length - failed.length} 项，失败 ${failed.length} 项`);
process.exit(failed.length > 0 ? 1 : 0);
