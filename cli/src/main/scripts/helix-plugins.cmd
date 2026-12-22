@echo off
rem helix-plugins: the Helix Plugin Manager command line, offline mode (CWBA-564). Needs Java 17 or later.
setlocal
set "JAVA=java"
if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java"
"%JAVA%" -jar "%~dp0..\lib\helix-plugins.jar" %*
exit /b %ERRORLEVEL%
