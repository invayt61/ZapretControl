@echo off
setlocal
cd /d "%~dp0" || exit /b 1
set "TOOLS=C:\android zapret\.tools"
if not defined JAVA_HOME set "JAVA_HOME=%TOOLS%\jdk17\jdk-17.0.13+11"
if not defined ANDROID_HOME set "ANDROID_HOME=C:\ANDROI~1\ANDROI~1"
if not defined GRADLE_USER_HOME if exist "%TOOLS%\gradle-home" set "GRADLE_USER_HOME=%TOOLS%\gradle-home"
set "ANDROID_SDK_ROOT=%ANDROID_HOME%"
set "PATH=%JAVA_HOME%\bin;%ANDROID_HOME%\platform-tools;%PATH%"
set "GRADLE=%TOOLS%\gradle-8.7\bin\gradle.bat"
if not exist "%GRADLE%" set "GRADLE=%~dp0gradlew.bat"
set "MODE=--offline"
if /I "%~1"=="--online" set "MODE="
call "%GRADLE%" --console=plain --max-workers=4 :app:assembleDebug :app:testDebugUnitTest %MODE% || exit /b 1
set "APK=app\build\outputs\apk\debug\app-debug.apk"
call "%ANDROID_HOME%\build-tools\34.0.0\apksigner.bat" verify "%APK%" || exit /b 1
if not exist dist mkdir dist
copy /y "%APK%" "dist\ZapretControl-arm64-debug.apk" >nul || exit /b 1
echo Ready: %CD%\dist\ZapretControl-arm64-debug.apk
exit /b 0
