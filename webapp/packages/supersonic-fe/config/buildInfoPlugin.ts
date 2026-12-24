/**
 * 构建产物清单插件（issue #46）。
 *
 * supersonic-fe 通过 umi alias 把 `supersonic-chat-sdk` 直指 `../../chat-sdk/src/` 源码，
 * 打进 bundle 的是 chat-sdk 源码而不是 chat-sdk/dist；而生产 bundle 又经过压缩改名，
 * `grep buildTrendChartData` 这类按标识符查找的方法必然失败，无法据此判断产物是否新鲜。
 *
 * 本插件在 webpack 编译期记录「哪些 chat-sdk 源码模块被打进了 bundle，以及当时的文件内容
 * sha256」，输出到 `<outputPath>/build-info.json`。这样：
 *   - 部署后访问 `/webapp/build-info.json` 即可知道镜像是哪一份源码打出来的；
 *   - `webapp/scripts/verify-bundle.mjs` 用它和当前工作区的源码逐文件比对，产物过期即构建失败。
 */
import { createHash } from 'crypto';
import { execSync } from 'child_process';
import { readFileSync } from 'fs';
import path from 'path';

const CHAT_SDK_PACKAGE_DIR = path.join('packages', 'chat-sdk');
const CHAT_SDK_SRC_DIR = path.join(CHAT_SDK_PACKAGE_DIR, 'src');

type WebpackModuleLike = {
  resource?: string;
  rootModule?: WebpackModuleLike;
};

export type BuildInfo = {
  builtAt: string;
  gitCommit: string | null;
  gitDirty: boolean | null;
  node: string;
  chatSdk: {
    /** 模块路径的基准目录（相对仓库根），例如 packages/chat-sdk/ */
    sourceRoot: string;
    /** key 为相对 sourceRoot 的路径（如 src/utils/trendChartData.ts） */
    modules: Record<string, { sha256: string | null; bytes: number | null }>;
  };
};

function toPosix(p: string): string {
  return p.split(path.sep).join('/');
}

/** 位于 `packages/chat-sdk/src/` 下的模块返回相对 `packages/chat-sdk/` 的路径（含 src/ 前缀），否则返回 undefined。 */
export function chatSdkRelativePath(resource: string): string | undefined {
  const normalized = toPosix(resource.split('?')[0]);
  const srcIdx = normalized.lastIndexOf(CHAT_SDK_SRC_DIR + '/');
  if (srcIdx === -1) return undefined;
  const pkgIdx = normalized.lastIndexOf(CHAT_SDK_PACKAGE_DIR + '/', srcIdx);
  if (pkgIdx === -1) return undefined;
  return normalized.slice(pkgIdx + CHAT_SDK_PACKAGE_DIR.length + 1);
}

function sha256Of(file: string): { sha256: string | null; bytes: number | null } {
  try {
    const buf = readFileSync(file);
    return { sha256: createHash('sha256').update(buf).digest('hex'), bytes: buf.length };
  } catch {
    return { sha256: null, bytes: null };
  }
}

function git(args: string, cwd: string): string | null {
  try {
    return execSync(`git ${args}`, { cwd, stdio: ['ignore', 'pipe', 'ignore'] })
      .toString()
      .trim();
  } catch {
    return null;
  }
}

export class BuildInfoPlugin {
  private readonly gitDir: string;

  /** @param gitDir 执行 git 命令的目录（仓库根），拿不到 git 信息时相应字段为 null */
  constructor(options: { gitDir: string }) {
    this.gitDir = options.gitDir;
  }

  apply(compiler: any) {
    const modules: BuildInfo['chatSdk']['modules'] = {};

    compiler.hooks.thisCompilation.tap('SupersonicBuildInfoPlugin', (compilation: any) => {
      // finishModules 在 seal/模块串联之前触发（ModuleConcatenationPlugin 串联后会把原模块从
      // compilation.modules 删掉），这里拿到的是实际参与打包的原始模块列表。
      compilation.hooks.finishModules.tap(
        'SupersonicBuildInfoPlugin',
        (built: Set<WebpackModuleLike>) => {
          for (const mod of built) {
            const resource: string | undefined =
              (mod && (mod.resource || mod.rootModule?.resource)) || undefined;
            if (!resource) continue;
            const rel = chatSdkRelativePath(resource);
            if (!rel || modules[rel]) continue;
            modules[rel] = sha256Of(resource.split('?')[0]);
          }
        },
      );

      compilation.hooks.processAssets.tap(
        {
          name: 'SupersonicBuildInfoPlugin',
          stage: compiler.webpack.Compilation.PROCESS_ASSETS_STAGE_ADDITIONAL,
        },
        () => {
          if (Object.keys(modules).length === 0) {
            compilation.warnings.push(
              new Error(
                '[build-info] bundle 中没有任何 packages/chat-sdk/src 模块，请检查 supersonic-chat-sdk alias 是否仍指向源码',
              ),
            );
          }
          const status = git('status --porcelain', this.gitDir);
          const info: BuildInfo = {
            builtAt: new Date().toISOString(),
            gitCommit: git('rev-parse HEAD', this.gitDir),
            gitDirty: status === null ? null : status.length > 0,
            node: process.version,
            chatSdk: {
              sourceRoot: toPosix(CHAT_SDK_PACKAGE_DIR) + '/',
              modules: Object.fromEntries(
                Object.keys(modules)
                  .sort()
                  .map((rel) => [rel, modules[rel]]),
              ),
            },
          };
          compilation.emitAsset(
            'build-info.json',
            new compiler.webpack.sources.RawSource(JSON.stringify(info, null, 2) + '\n'),
          );
        },
      );
    });
  }
}
