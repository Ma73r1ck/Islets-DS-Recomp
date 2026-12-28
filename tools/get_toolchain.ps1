# Download the approved build tools, verify checksums, unpack into ..\toolchain.
$ErrorActionPreference = 'Stop'; $ProgressPreference = 'SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol = 'Tls12'
$root = Join-Path (Split-Path $PSScriptRoot) 'toolchain'; $dl = Join-Path $root 'archives'
New-Item -ItemType Directory -Force $dl | Out-Null
$g = 'https://dl.google.com/android/repository/'
$gradle = 'https://services.gradle.org/distributions/gradle-8.9-bin.zip'
$jdk = 'https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/OpenJDK17U-jdk_x64_windows_hotspot_17.0.21.1_2.zip'
$x = Join-Path $dl 'repository2-3.xml'; curl.exe -sSfL -o $x ($g + 'repository2-3.xml')
[xml]$cat = Get-Content $x -Raw
$sum = @{}
foreach ($a in $cat.SelectNodes('//archive/complete')) { $sum[$a.url] = "$($a.checksum.InnerText)$(if ($a.checksum -is [string]) { $a.checksum })" }
# archive, url, algorithm, expected, destination, folder inside the archive ('' = as is)
$items = @(
    @('android-ndk-r27d-windows.zip', 'SHA1', 'ndk\27.3.13750724'),
    @('platform-35_r02.zip', 'SHA1', 'sdk\platforms\android-35'),
    @('build-tools_r35.0.1_windows.zip', 'SHA1', 'sdk\build-tools\35.0.1'),
    @('platform-tools_r37.0.3-win.zip', 'SHA1', 'sdk\platform-tools')) | ForEach-Object {
    [pscustomobject]@{ File = $_[0]; Url = $g + $_[0]; Alg = $_[1]; Sum = $sum[$_[0]]; Dst = $_[2] } }
$items += [pscustomobject]@{ File = 'gradle-8.9-bin.zip'; Url = $gradle; Alg = 'SHA256'; Dst = 'gradle'
    Sum = (curl.exe -sSfL "$gradle.sha256") }
$items += [pscustomobject]@{ File = 'jdk17.zip'; Url = $jdk; Alg = 'SHA256'; Dst = 'jdk'
    Sum = ((curl.exe -sSfL "$jdk.sha256.txt") -split '\s+')[0] }
$procs = foreach ($i in $items) {
    if (-not $i.Sum) { throw "no checksum for $($i.File)" }
    $out = Join-Path $dl $i.File
    Start-Process curl.exe -ArgumentList '-sSfL', '--retry', '3', '-C', '-', '-o', "`"$out`"", $i.Url -NoNewWindow -PassThru
}
$procs | Wait-Process
foreach ($i in $items) {
    $f = Join-Path $dl $i.File; $h = (Get-FileHash $f -Algorithm $i.Alg).Hash
    if ($h -ne $i.Sum) { throw "$($i.File): checksum $h, expected $($i.Sum)" }
    $dst = Join-Path $root $i.Dst
    if (-not (Test-Path $dst)) {
        $tmp = Join-Path $root ('tmp_' + $i.File); New-Item -ItemType Directory -Force $tmp | Out-Null
        tar.exe -xf $f -C $tmp; if ($LASTEXITCODE) { throw "unpacking $($i.File)" }
        New-Item -ItemType Directory -Force (Split-Path $dst) | Out-Null
        Move-Item (Get-ChildItem $tmp -Directory | Select-Object -First 1).FullName $dst
        Remove-Item $tmp -Recurse -Force
    }
    "{0}: {1} ok, {2:N1} MB -> {3}" -f $i.File, $i.Alg, ((Get-Item $f).Length / 1MB), $i.Dst
}
