#!/usr/bin/env node
/**
 * Windows 批处理入口的静态检查（issue #49）。
 *
 * 不是 cmd.exe 解析器：Windows 主机不可达时，用它保证 webapp/*.bat 与同名 .sh 转发到同一个模式、
 * 引用的脚本存在、结构完整（@echo off 开头、exit /b %ERRORLEVEL% 结尾、括号成对、纯 ASCII）。
 * 这些 .bat 都只有「一行 node 转发」，静态可覆盖除 cmd 语法本身以外的全部内容。
 *
 * 用法（webapp/ 目录）：node scripts/check-bat-scripts.mjs   退出码 0 全部通过，1 存在问题。
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const webappRoot = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const batFiles = readdirSync(webappRoot)
  .filter((name) => name.endsWith('.bat'))
  .sort();

const results = [];
const record = (name, passed, detail = '') => {
  results.push({ name, passed, detail });
  console.log(`[${passed ? 'OK' : 'FAIL'}] ${name}${detail ? ` — ${detail}` : ''}`);
};

const FORWARD_RE = /^node "%~dp0([^"]+)" (prod|dev)( %\*)?$/;

for (const bat of batFiles) {
  const text = readFileSync(join(webappRoot, bat), 'utf-8');
  const lines = text.replace(/\r\n/g, '\n').split('\n');
  const code = lines.filter((line) => line.trim() && !line.trim().toLowerCase().startsWith('rem '));
  const shTwin = bat.replace(/\.bat$/, '.sh');

  record(`${bat}: 以 @echo off 开头`, lines[0].trim().toLowerCase() === '@echo off');
  record(`${bat}: 纯 ASCII（cmd 代码页安全）`, /^[\x00-\x7F]*$/.test(text));
  record(`${bat}: 括号成对`, (text.match(/\(/g) ?? []).length === (text.match(/\)/g) ?? []).length);
  record(`${bat}: 以 exit /b %ERRORLEVEL% 结尾`, code[code.length - 1].trim() === 'exit /b %ERRORLEVEL%');

  const forwards = code.filter((line) => FORWARD_RE.test(line.trim()));
  record(`${bat}: 恰好一行 node 转发到 scripts/build-webapp.mjs`, forwards.length === 1, forwards[0]?.trim());
  const match = forwards[0] ? FORWARD_RE.exec(forwards[0].trim()) : null;
  if (match) {
    const [, script, mode] = match;
    // .bat 里是 Windows 反斜杠路径，换成当前平台的分隔符再检查
    const scriptPath = script.replace(/\\/g, '/');
    record(`${bat}: 转发目标存在`, existsSync(join(webappRoot, scriptPath)), script);
    const shText = existsSync(join(webappRoot, shTwin)) ? readFileSync(join(webappRoot, shTwin), 'utf-8') : '';
    const shMode = /build-webapp\.mjs" (prod|dev)/.exec(shText)?.[1];
    record(`${bat}: 与 ${shTwin} 转发到同一模式`, shMode === mode, `bat=${mode} sh=${shMode ?? '未找到'}`);
  }
  record(`${bat}: 行尾为 LF（与仓库其它 .bat 一致）`, !text.includes('\r\n'));
}

const failed = results.filter((r) => !r.passed);
console.log(`\n检查 ${batFiles.length} 个 .bat，${results.length} 项，通过 ${results.length - failed.length} 项，失败 ${failed.length} 项`);
process.exit(failed.length > 0 ? 1 : 0);
