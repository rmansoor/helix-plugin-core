@echo off
REM SPDX-FileCopyrightText: 2026 CrossWalk Data
REM SPDX-License-Identifier: Apache-2.0
rem pdi-plugins: the Plugin Manager command line for a PDI installation (CWDI-360); helix-plugins with --pdi.
rem The plugins folder: --pdi <folder>, else %PDI_HOME%\plugins, else .\plugins when run from data-integration.
setlocal
set "JAVA=java"
if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java"
echo %* | findstr /C:"--pdi " >nul
if not errorlevel 1 (
  "%JAVA%" -jar "%~dp0..\lib\helix-plugins.jar" %*
  exit /b %ERRORLEVEL%
)
set "HOME_DIR=%PDI_HOME%"
if not defined HOME_DIR if exist "plugins\" if exist "Spoon.bat" set "HOME_DIR=."
if not defined HOME_DIR (
  echo pdi-plugins: give --pdi ^<data-integration\plugins^>, set PDI_HOME, or run it from data-integration 1>&2
  exit /b 1
)
"%JAVA%" -jar "%~dp0..\lib\helix-plugins.jar" --pdi "%HOME_DIR%\plugins" %*
exit /b %ERRORLEVEL%
