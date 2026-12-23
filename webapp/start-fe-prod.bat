@echo off
rem Frontend production build. The logic lives in scripts\build-webapp.mjs so that this file and
rem start-fe-prod.sh stay identical in behaviour (issue #49): pinned pnpm + frozen-lockfile install,
rem supersonic-chat-sdk build, supersonic-fe build:os-local, verify-bundle, then pack the tarball.
node "%~dp0scripts\build-webapp.mjs" prod %*
exit /b %ERRORLEVEL%
