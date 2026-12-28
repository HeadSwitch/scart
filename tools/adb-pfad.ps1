# Macht "adb" in jedem neuen Terminal verfuegbar. Mit -Entfernen wieder rueckgaengig.
param([switch]$Entfernen)
$ErrorActionPreference = 'Stop'
$dir = Join-Path (Split-Path $PSScriptRoot -Parent) '.tools\sdk\platform-tools'
if (-not (Test-Path (Join-Path $dir 'adb.exe'))) { throw "adb fehlt, zuerst tools\setup.ps1 ausfuehren." }

$key = [Microsoft.Win32.Registry]::CurrentUser.OpenSubKey('Environment', $true)
# Unveraendert lesen, damit Eintraege wie %USERPROFILE%\bin so bleiben.
$old = [string]$key.GetValue('Path', '', 'DoNotExpandEnvironmentNames')
$parts = @($old -split ';' | Where-Object { $_ -ne '' -and $_.TrimEnd('\') -ne $dir })
if (-not $Entfernen) { $parts += $dir }
$new = $parts -join ';'
if ($new -ne $old) {
    $key.SetValue('Path', $new, 'ExpandString')
    # Sagt laufenden Programmen Bescheid, dass sich die Umgebung geaendert hat.
    [Environment]::SetEnvironmentVariable('SCART_PFAD', $null, 'User')
}
$key.Close()
if ($Entfernen) { 'adb ist aus dem Pfad entfernt.' } else { "adb ist eingerichtet: $dir" }
