# Startet die App auf diesem PC und macht sie unter http://127.0.0.1:8098 bedienbar.
#   .\vorschau.ps1           mit Beispieldaten
#   .\vorschau.ps1 -Eigene   mit eigenem Xtream-Login (wird nach dem Beenden vergessen)
#   .\vorschau.ps1 -Tests    vorher alle Tests ausfuehren
param([switch]$Eigene, [switch]$Tests)
$mode = if ($Eigene) { 'eigene' } else { 'beispiel' }
$filter = if ($Tests) { @() } else { @("--tests", "*Preview") }
& (Join-Path $PSScriptRoot 'gradle.ps1') :app:testDebugUnitTest $filter "-Pscart.preview=$mode"