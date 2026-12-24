param([switch]$Online)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$tools = 'C:\android zapret\.tools'
if (!$env:JAVA_HOME) { $env:JAVA_HOME = Join-Path $tools 'jdk17\jdk-17.0.13+11' }
if (!$env:ANDROID_HOME) { $env:ANDROID_HOME = 'C:\ANDROI~1\ANDROI~1' }
if (!$env:GRADLE_USER_HOME -and (Test-Path -LiteralPath "$tools\gradle-home")) {
    $env:GRADLE_USER_HOME = Join-Path $tools 'gradle-home'
}
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:Path = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:Path"
$gradle = Join-Path $tools 'gradle-8.7\bin\gradle.bat'
if (!(Test-Path -LiteralPath $gradle)) { $gradle = Join-Path $PSScriptRoot 'gradlew.bat' }
$options = @('--console=plain','--max-workers=4',':app:assembleDebug',':app:testDebugUnitTest')
if (!$Online) { $options += '--offline' }
& $gradle @options
if ($LASTEXITCODE -ne 0) { throw 'Android build failed' }
$apk = 'app\build\outputs\apk\debug\app-debug.apk'
& "$env:ANDROID_HOME\build-tools\34.0.0\apksigner.bat" verify $apk
if ($LASTEXITCODE -ne 0) { throw 'Signature verification failed' }
New-Item -ItemType Directory -Path dist -Force | Out-Null
Copy-Item -LiteralPath $apk -Destination 'dist\ZapretControl-arm64-debug.apk' -Force
Get-FileHash -LiteralPath 'dist\ZapretControl-arm64-debug.apk'
