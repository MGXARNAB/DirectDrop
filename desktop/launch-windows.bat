@echo off
setlocal
set "SCRIPT_DIR=%~dp0"
where py >nul 2>&1
if %errorlevel%==0 (
  py -3 "%SCRIPT_DIR%directdrop_lan.py" %*
) else (
  python "%SCRIPT_DIR%directdrop_lan.py" %*
)
