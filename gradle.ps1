# Startet Gradle mit den Werkzeugen aus .tools, z. B.: .\gradle.ps1 assembleRelease
$t = Join-Path $PSScriptRoot '.tools'
$env:JAVA_HOME = Join-Path $t 'jdk'
$env:ANDROID_HOME = Join-Path $t 'sdk'
$env:GRADLE_USER_HOME = Join-Path $t 'gradle-home'
$env:ANDROID_USER_HOME = Join-Path $t 'android-home'
& (Join-Path $t 'gradle\bin\gradle.bat') -p $PSScriptRoot --console=plain @args
exit $LASTEXITCODE
