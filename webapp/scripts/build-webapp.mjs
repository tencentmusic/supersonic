#!/usr/bin/env node
/**
 * webapp 构建 / 开发入口 —— start-fe-prod.{sh,bat}、start-fe-dev.{sh,bat}、start-fe-pnpm-workspace-dev.{sh,bat}
 * 的公共实现（issue #46 / #49）。
 *
 * 用法（在 webapp/ 目录下）：
 *   node scripts/build-webapp.mjs prod [--skip-install] [--skip-tar]   生产构建（默认）
 *   node scripts/build-webapp.mjs dev  [--skip-install]               开发服务器（supersonic-fe，端口 9000）
 *   PNPM_VERSION=9.15.9 ...                                            覆盖 pnpm 版本（默认取 package.json 的 packageManager）
 *
 * 与平台无关的步骤全部放在这里，.sh / .bat 只做一行转发，避免 Windows 与 macOS/Linux 各维护一套流程而漂移。
 *
 * prod 步骤（详见 README_CN.md「构建链路」）：
 *   1. 整个工作区安装一次：pnpm <固定版本> install --frozen-lockfile
 *   2. supersonic-chat-sdk build → packages/chat-sdk/dist/index.es.js（ESM 产物，未压缩，可 grep 核对）
 *   3. supersonic-fe build:os-local → packages/supersonic-fe/supersonic-webapp/
 *      umi alias 把 supersonic-chat-sdk 直指 packages/chat-sdk/src 源码，bundle 消费的是源码而非 dist
 *   4. scripts/verify-bundle.mjs：产物必须是「当前」chat-sdk 源码打的，否则失败
 *   5. 打包 supersonic-webapp.tar.gz（顶层目录 supersonic-webapp/，供 assembly/bin/supersonic-build.sh 解包）
 * dev 步骤：1 → supersonic-fe start（max dev，端口 9000）。开发时 umi 直接编译 chat-sdk 源码，不需要 watch dist。
 *
 * 注意：包名是 supersonic-chat-sdk（不是 chat-sdk），`pnpm --filter chat-sdk ...` 会静默匹配不到任何项目。
 */
import { existsSync, readFileSync, rmSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const webappRoot = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const isWindows = process.platform === 'win32';
const VALIDATED_NODE_MAJOR = 18;

const [, , modeArg, ...restArgs] = process.argv;
const mode = modeArg === 'dev' ? 'dev' : 'prod';
const skipInstall = restArgs.includes('--skip-install');
const skipTar = restArgs.includes('--skip-tar');
if (modeArg && modeArg !== 'prod' && modeArg !== 'dev') {
  console.error(`未知模式 ${modeArg}，只支持 prod / dev`);
  process.exit(2);
}

function readPnpmVersion() {
  if (process.env.PNPM_VERSION) return process.env.PNPM_VERSION;
  const pkg = JSON.parse(readFileSync(join(webappRoot, 'package.json'), 'utf-8'));
  const match = /^pnpm@(\d+\.\d+\.\d+)/.exec(pkg.packageManager ?? '');
  if (!match) {
    console.error('webapp/package.json 的 packageManager 未固定为 pnpm@x.y.z，无法确定 pnpm 版本');
    process.exit(2);
  }
  return match[1];
}
const pnpmVersion = readPnpmVersion();

const nodeMajor = Number(process.versions.node.split('.')[0]);
if (nodeMajor !== VALIDATED_NODE_MAJOR) {
  console.warn(
    `[warn] 当前 Node ${process.version}，发布构建验证过的版本是 Node ${VALIDATED_NODE_MAJOR}.x（见 README_CN.md）；` +
      '其它大版本如遇 http_parser / 原生模块问题请切换后重试。',
  );
}
if (nodeMajor >= 17 && !String(process.env.NODE_OPTIONS ?? '').includes('--openssl-legacy-provider')) {
  process.env.NODE_OPTIONS = `${process.env.NODE_OPTIONS ?? ''} --openssl-legacy-provider`.trim();
}

/**
 * 跑子命令并透传退出码。
 * Windows 下 npx / pnpm 是 .cmd 脚本，必须经 shell 执行（参数里不能含空格）；
 * node.exe / tar.exe 是真可执行文件，不走 shell，这样路径含空格（如 C:\Program Files\...）也不会被拆开。
 */
function run(title, command, args, { shell = false, failMessage } = {}) {
  console.log(`\n==> ${title}\n    ${command} ${args.join(' ')}`);
  const result = spawnSync(command, args, { cwd: webappRoot, stdio: 'inherit', shell });
  if (result.error) {
    console.error(`${failMessage ?? title} 失败：无法执行 ${command}（${result.error.message}）`);
    process.exit(1);
  }
  if (result.status !== 0) {
    console.error(`${failMessage ?? `${title} 失败`}（exit=${result.status}）`);
    process.exit(result.status ?? 1);
  }
}

const pnpm = (args, options) =>
  run(`pnpm ${args.join(' ')}`, 'npx', ['-y', `pnpm@${pnpmVersion}`, ...args], { shell: isWindows, ...options });

function cleanUmiTmp() {
  for (const dir of ['packages/supersonic-fe/src/.umi', 'packages/supersonic-fe/src/.umi-production']) {
    rmSync(join(webappRoot, dir), { recursive: true, force: true });
  }
}

const startedAt = Date.now();

if (!skipInstall) {
  // 固定 pnpm 版本 + frozen lockfile：全局 pnpm 可能是别的大版本（会改写 lockfile / 重新解析依赖）
  pnpm(['install', '--frozen-lockfile'], { failMessage: 'Failed to install webapp dependencies.' });
}

if (mode === 'dev') {
  cleanUmiTmp();
  pnpm(['--filter', 'supersonic-fe', 'start'], { failMessage: 'Failed to start supersonic-fe dev server.' });
} else {
  rmSync(join(webappRoot, 'supersonic-webapp.tar.gz'), { force: true });
  cleanUmiTmp();

  pnpm(['--filter', 'supersonic-chat-sdk', 'build'], { failMessage: 'Failed to build chat sdk.' });
  pnpm(['--filter', 'supersonic-fe', 'build:os-local'], { failMessage: 'Failed to build supersonic-fe.' });

  run('node scripts/verify-bundle.mjs', process.execPath, [join(webappRoot, 'scripts/verify-bundle.mjs')], {
    failMessage: 'Failed to verify webapp bundle against chat-sdk sources.',
  });

  if (!skipTar) {
    // Windows 10 1803+ 自带 tar.exe（bsdtar），参数与 macOS/Linux 一致
    run(
      'tar supersonic-webapp.tar.gz',
      'tar',
      ['-zcvf', 'supersonic-webapp.tar.gz', '-C', './packages/supersonic-fe', './supersonic-webapp'],
      { failMessage: 'Failed to pack supersonic-webapp.tar.gz（需要 tar 命令在 PATH 中）.' },
    );
    if (!existsSync(join(webappRoot, 'supersonic-webapp.tar.gz'))) {
      console.error('Failed to get supersonic webapp package: supersonic-webapp.tar.gz 不存在。');
      process.exit(1);
    }
  }
}

console.log(`\nTime taken to execute commands is ${Math.round((Date.now() - startedAt) / 1000)} seconds.`);
