@echo off
rem Frontend dev server (supersonic-fe, port 9000). Same logic as start-fe-dev.sh via
rem scripts\build-webapp.mjs (issue #49): pinned pnpm + frozen-lockfile install, then supersonic-fe start.
node "%~dp0scripts\build-webapp.mjs" dev %*
exit /b %ERRORLEVEL%
