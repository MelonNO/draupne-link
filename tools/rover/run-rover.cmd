@echo off
rem DRAUPNE Link ROVER TEST: the PC app from this source tree beside the installed DRAUPNE Link, with its own
rem settings, logs, documents and videos in %LOCALAPPDATA%\DraupneRoverTest (docs\rover\PI-INSTALL.md).
rem Close the installed DRAUPNE Link first if both would use the same radio or the same link port.
setlocal
cd /d "%~dp0..\.."
title DRAUPNE Link ROVER TEST
call gradlew.bat runRover --console=plain
if errorlevel 1 (
  echo.
  echo ROVER TEST ended with an error - see above.
  pause
)
