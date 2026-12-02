param([Parameter(Mandatory=$true)][string]$JavaHome)
$ErrorActionPreference = 'Stop'
$env:JAVA_HOME = $JavaHome
Set-Location (Split-Path $PSScriptRoot -Parent)
& .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug -PlauncherEnabled=true '-Pandroid.injected.build.abi=arm64-v8a' '--max-workers=2' '-Dorg.gradle.jvmargs=-Xmx1536m -Dfile.encoding=UTF-8'
if ($LASTEXITCODE -ne 0) { throw 'Baseline verification failed.' }
# Deliberately no adb install, service restart, or training invocation.
