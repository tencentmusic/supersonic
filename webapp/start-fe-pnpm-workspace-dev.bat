@echo off
rem Frontend dev server (supersonic-fe, port 9000). Equivalent to start-fe-dev.bat; kept for compatibility (issue #49).
node "%~dp0scripts\build-webapp.mjs" dev %*
exit /b %ERRORLEVEL%
