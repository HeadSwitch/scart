# Baut eine neue Version von Scart und schickt sie ohne ADB auf den Stick.
# Auf dem Stick dazu oeffnen: Scart > Einstellungen > Update. Die Reihenfolge ist egal.
#   .\update.ps1 -Stick 192.168.0.50   beim ersten Mal, die Adresse steht auf dem Fernseher
#   .\update.ps1                      danach, die Adresse ist gemerkt
#   .\update.ps1 -OhneBauen           schickt die zuletzt gebaute Version noch einmal
#   .\update.ps1 -GitHub              legt sie auf GitHub in den Zweig app, von dort holt Scart sie selbst
param([string]$Stick, [switch]$OhneBauen, [switch]$GitHub)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$known = Join-Path $PSScriptRoot '.tools\stick.txt'
$versionFile = Join-Path $PSScriptRoot 'version.txt'
$apk = Join-Path $PSScriptRoot 'app\build\outputs\apk\release\app-release.apk'

if (-not $Stick -and (Test-Path $known)) { $Stick = (Get-Content $known -TotalCount 1).Trim() }
if (-not $Stick -and -not $GitHub) { throw 'Adresse des Sticks fehlt. Sie steht auf dem Fernseher unter Scart > Einstellungen > Update, dann: .\update.ps1 -Stick <Adresse>' }
if (-not $GitHub -and $Stick -notmatch '^\d{1,3}(\.\d{1,3}){3}(:\d+)?$') { throw "Das ist keine Adresse wie 192.168.1.3: $Stick" }
$url = 'http://' + $Stick + $(if ($Stick -notmatch ':') { ':8090' }) + '/'

if ($GitHub) {
    # Vor dem langen Bau pruefen, was fuer ein Release fehlt.
    $next = [int](Get-Content $versionFile -TotalCount 1) + $(if ($OhneBauen) { 0 } else { 1 })
    if (-not (Test-Path (Join-Path $PSScriptRoot "docs\releases\1.$next.md"))) { throw "Es fehlt docs\releases\1.$next.md mit den Neuigkeiten." }
    if (git -C $PSScriptRoot tag --list "v1.$next") { throw "Version 1.$next ist schon veroeffentlicht." }
    if (git -C $PSScriptRoot status --porcelain | Where-Object { $_ -notmatch 'version\.txt$' }) { throw 'Es gibt Aenderungen, die noch nicht festgehalten sind (git commit).' }
}

if (-not $OhneBauen) {
    $number = [int](Get-Content $versionFile -TotalCount 1) + 1
    [IO.File]::WriteAllText($versionFile, "$number`n")
    "Version 1.$number wird gebaut."
    & (Join-Path $PSScriptRoot 'gradle.ps1') ':app:assembleRelease' '-q'
    if ($LASTEXITCODE) { throw 'Der Bau ist fehlgeschlagen, auf dem Stick hat sich nichts geaendert.' }
}
if (-not (Test-Path $apk)) { throw 'Es gibt noch keine gebaute Version. Bitte ohne -OhneBauen starten.' }

if ($GitHub) {
    # Im Zweig app liegt nur die fertige App, immer genau eine Version. Deshalb jedes Mal ein frischer Verlauf:
    # Sonst waechst das Repo mit jeder Version um zehn Megabyte. Der Code in main bleibt davon unberuehrt.
    $repo = 'https://github.com/HeadSwitch/scart.git'
    $out = Join-Path $PSScriptRoot '.tools\ausgabe'
    if (Test-Path $out) { Remove-Item $out -Recurse -Force }
    New-Item -ItemType Directory $out | Out-Null
    Copy-Item $apk (Join-Path $out 'scart.apk')
    $number = [int](Get-Content $versionFile -TotalCount 1)
    $hash = (Get-FileHash $apk -Algorithm SHA256).Hash.ToLower()
    $info = "{""code"":$number,""name"":""1.$number"",""size"":$((Get-Item $apk).Length),""sha256"":""$hash""}`n"
    [IO.File]::WriteAllText((Join-Path $out 'latest.json'), $info)
    git -C $out init -q -b app
    git -C $out config core.autocrlf false
    git -C $out config user.name (git -C $PSScriptRoot config user.name)
    git -C $out config user.email (git -C $PSScriptRoot config user.email)
    git -C $out add -A
    git -C $out commit -q -m "Scart 1.$number"
    git -C $out push -q --force $repo refs/heads/app:refs/heads/app
    if ($LASTEXITCODE) { throw 'Das Hochladen ist fehlgeschlagen. Bist du bei GitHub angemeldet?' }
    # Die Marke loest bei GitHub das Release aus (.github/workflows/release.yml).
    if (git -C $PSScriptRoot status --porcelain version.txt) { git -C $PSScriptRoot commit -q -m "Scart 1.$number" version.txt }
    git -C $PSScriptRoot tag "v1.$number"
    git -C $PSScriptRoot push -q origin main "v1.$number"
    if ($LASTEXITCODE) { throw 'Die App liegt auf GitHub, aber Code und Release fehlen noch.' }
    "Version 1.$number liegt auf GitHub. Scart findet sie beim naechsten Start, das Release entsteht in etwa einer Minute."
    exit 0
}

# Der Stick antwortet nur, solange die Update-Seite offen ist.
"Auf dem Stick oeffnen: Scart > Einstellungen > Update ($Stick)"
$end = (Get-Date).AddMinutes(10)
for ($try = 1; $true; $try++) {
    while ($true) {
        $hello = "$(curl.exe --noproxy '*' -s -m 3 $url)"
        if ($hello -match '^(?:Scart|Lumen) (\d+)$') { break }
        if ((Get-Date) -gt $end) {
            throw 'Der Stick hat zehn Minuten lang nicht geantwortet. Ist die Update-Seite offen und die Adresse noch dieselbe? Bei laufendem VPN muss Proton LAN-Verbindungen erlauben, sonst das VPN kurz trennen.'
        }
        Start-Sleep -Seconds 2
    }
    "Gefunden, dort laeuft Version 1.$($Matches[1]). Wird geschickt."
    $answer = @(curl.exe --noproxy '*' -sS -m 600 -H 'Expect:' -w '\n%{http_code}' -T $apk ($url + 'update'))
    if (-not $LASTEXITCODE -and $answer.Count -ge 2) { break }
    # Kommt vor, wenn sich das VPN mittendrin verbindet oder trennt.
    if ($try -ge 3) { throw 'Die Uebertragung ist dreimal abgebrochen. Mit -OhneBauen noch einmal versuchen.' }
    'Abgebrochen, neuer Versuch.'
    Start-Sleep -Seconds 3
}
$answer[0]
if ($answer[-1] -ne '200') { exit 1 }
Set-Content $known $Stick -Encoding ascii
