@echo off
setlocal
set "SCRIPT_DIR=%~dp0"
where py >nul 2>&1
if %errorlevel%==0 (
  py -3 "%SCRIPT_DIR%directdrop_lan.py" %*
  goto :done
)
where python >nul 2>&1
if %errorlevel%==0 (
  python "%SCRIPT_DIR%directdrop_lan.py" %*
  goto :done
)
echo Python 3 was not found in PATH.
echo Install Python 3 from https://www.python.org/downloads/ and check "Add Python to PATH".
pause
exit /b 1
:done
if %errorlevel% neq 0 pause
