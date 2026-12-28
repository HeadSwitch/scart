# Laedt JDK, Gradle und Android SDK nach iptv/.tools und prueft jede Pruefsumme.
# Die Android-Plattform holt sich Gradle beim ersten Bauen selbst.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol = 'Tls12'
Add-Type -AssemblyName System.IO.Compression.FileSystem

$root = Join-Path (Split-Path $PSScriptRoot -Parent) '.tools'
$dl = Join-Path $root 'dl'
$sdk = Join-Path $root 'sdk'
New-Item -ItemType Directory -Force $dl, $sdk | Out-Null

function Get-Verified($url, $algo, $hash) {
    $file = Join-Path $dl (Split-Path $url -Leaf)
    if (-not (Test-Path $file) -or (Get-FileHash $file -Algorithm $algo).Hash -ne $hash) {
        & curl.exe -sSfL --retry 3 -o $file $url
        if ($LASTEXITCODE -ne 0) { throw "Download fehlgeschlagen: $url" }
    }
    if ((Get-FileHash $file -Algorithm $algo).Hash -ne $hash) { throw "Pruefsumme falsch: $file" }
    Write-Output $file
}

# Entpackt und legt den einzigen Ordner der obersten Ebene als $target ab.
function Expand-Into($zip, $target) {
    if (Test-Path $target) { return }
    $tmp = Join-Path $root ('x' + [guid]::NewGuid().ToString('N').Substring(0, 6))
    [IO.Compression.ZipFile]::ExtractToDirectory($zip, $tmp)
    New-Item -ItemType Directory -Force (Split-Path $target -Parent) | Out-Null
    Move-Item (Get-ChildItem $tmp -Directory | Select-Object -First 1).FullName $target
    Remove-Item $tmp -Recurse -Force
}

$jdk = (Invoke-RestMethod 'https://api.adoptium.net/v3/assets/version/%5B21.0.13,21.0.14)?architecture=x64&image_type=jdk&os=windows&vendor=eclipse')[0].binaries[0].package
Expand-Into (Get-Verified $jdk.link 'SHA256' $jdk.checksum) (Join-Path $root 'jdk')
"JDK: $($jdk.name)"

$gurl = 'https://services.gradle.org/distributions/gradle-9.9.4-bin.zip'
$ghash = (& curl.exe -sSfL "$gurl.sha256").Trim()
Expand-Into (Get-Verified $gurl 'SHA256' $ghash) (Join-Path $root 'gradle')
'Gradle: 9.9.4'

[xml]$repo = (& curl.exe -sSfL 'https://dl.google.com/android/repository/repository2-3.xml') -join "`n"
$want = [ordered]@{
    'commandlinetools-win-17093898_latest.zip' = 'cmdline-tools\latest'
    'platform-tools_r37.0.4-win.zip'           = 'platform-tools'
    'build-tools_r36_windows.zip'              = 'build-tools\36.0.0'
}
foreach ($name in $want.Keys) {
    $a = $repo.SelectNodes('//archive/complete') | Where-Object { $_.url -eq $name } | Select-Object -First 1
    if (-not $a) { throw "Nicht im Verzeichnis: $name" }
    $sum = if ($a.checksum.'#text') { $a.checksum.'#text' } else { $a.checksum }
    Expand-Into (Get-Verified "https://dl.google.com/android/repository/$name" 'SHA1' $sum) (Join-Path $sdk $want[$name])
    "SDK: $name"
}
