@echo off
setlocal
for %%D in ("%~dp0..\..\..\_work\android") do set "TOOLS=%%~fD"
set "JAVA_HOME=C:\Program Files\Microsoft\jdk-21.0.8.9-hotspot"
set "GRADLE_USER_HOME=%TOOLS%\gradle-home"
set "ANDROID_HOME=%TOOLS%\sdk"
set "ANDROID_SDK_ROOT=%ANDROID_HOME%"
set "ANDROID_USER_HOME=%TOOLS%\userhome"
set "TMP=%TOOLS%\tmp"
set "TEMP=%TMP%"
call "%TOOLS%\gradle\gradle-8.7\bin\gradle.bat" -p "%~dp0." --offline --no-daemon --no-watch-fs --console=plain %*
exit /b %errorlevel%
