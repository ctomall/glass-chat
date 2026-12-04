param(
    [string]$Url = "",
    [string]$Out = "",
    [int]$VersionCode = 3,
    [string]$VersionName = "0.3.0",
    [string]$UpdateUrl = "",
    [string]$Notes = "OTA update build"
)

$ErrorActionPreference = 'Stop'

$sdk        = 'E:\dev\android-sdk'
$bt         = Join-Path $sdk 'build-tools\36.0.0'
$androidJar = Join-Path $sdk 'platforms\android-36\android.jar'
$jdk        = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { 'C:\Program Files\Eclipse Adoptium\jdk-21.0.13.9-hotspot' }

$java    = Join-Path $jdk 'bin\java.exe'
$javac   = Join-Path $jdk 'bin\javac.exe'
$keytool = Join-Path $jdk 'bin\keytool.exe'

$root    = Split-Path -Parent $MyInvocation.MyCommand.Path
$build   = Join-Path $root 'build'
$server  = Join-Path (Split-Path -Parent $root) 'server\public'

foreach ($tool in @($java, $javac, $keytool, (Join-Path $bt 'aapt2.exe'), (Join-Path $bt 'zipalign.exe'), (Join-Path $bt 'lib\apksigner.jar'), (Join-Path $bt 'lib\d8.jar'), $androidJar)) {
    if (-not (Test-Path $tool)) { throw "missing tool: $tool" }
}

if (-not $Out) { $Out = Join-Path $root 'GlassChat.apk' }

# default url = current LAN address + token from the running server
if (-not $Url) {
    $tokenFile = Join-Path (Split-Path -Parent $root) 'server\data\token.txt'
    $token = if (Test-Path $tokenFile) { (Get-Content $tokenFile -Raw).Trim() } else { '' }
    $ip = (Get-NetIPConfiguration |
        Where-Object { $_.IPv4DefaultGateway -and $_.NetAdapter.Status -eq 'Up' } |
        Select-Object -First 1).IPv4Address.IPAddress
    if (-not $ip) {
        $ip = (Get-NetIPAddress -AddressFamily IPv4 |
            Where-Object { $_.IPAddress -match '^(192\.168|10\.|172\.(1[6-9]|2\d|3[01]))\.' } |
            Where-Object { $_.InterfaceAlias -notmatch 'Loopback|vEthernet|WSL|VirtualBox|VMware' } |
            Select-Object -First 1).IPAddress
    }
    if (-not $ip) { $ip = '127.0.0.1' }
    $Url = "http://${ip}:8787/?token=$token"
}

Write-Host "baking default url: $Url"

if (Test-Path $build) { Remove-Item $build -Recurse -Force }
New-Item -ItemType Directory -Force -Path $build, "$build\gen", "$build\classes", "$build\dex" | Out-Null

# ---------------------------------------------------------------- strings
$escaped = $Url.Replace('&', '&amp;').Replace('<', '&lt;').Replace('>', '&gt;')
$escapedUpdate = $UpdateUrl.Replace('&', '&amp;').Replace('<', '&lt;').Replace('>', '&gt;')
$strings = @"
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">Glass Chat</string>
    <string name="default_url">$escaped</string>
    <string name="update_url">$escapedUpdate</string>
</resources>
"@
New-Item -ItemType Directory -Force -Path "$root\res\values" | Out-Null
Set-Content -Path "$root\res\values\strings.xml" -Value $strings -Encoding UTF8

# ---------------------------------------------------------------- version
$manifestPath = Join-Path $root 'AndroidManifest.xml'
$manifest = Get-Content $manifestPath -Raw
$manifest = [regex]::Replace($manifest, 'android:versionCode="\d+"', ('android:versionCode="{0}"' -f $VersionCode))
$manifest = [regex]::Replace($manifest, 'android:versionName="[^"]*"', ('android:versionName="{0}"' -f $VersionName))
Set-Content -Path $manifestPath -Value $manifest -Encoding UTF8
Write-Host "version: $VersionName ($VersionCode)"

# ---------------------------------------------------------------- resources
# Web UI ships as APK assets (unpacked at runtime by MainActivity), so a pure
# UI change only needs a repackage — not a Rust rebuild of the native bridge.
$assets = Join-Path $root 'assets\web'
if (Test-Path $assets) { Remove-Item $assets -Recurse -Force }
New-Item -ItemType Directory -Force -Path $assets | Out-Null
foreach ($webFile in @('index.html', 'app.js', 'style.css', 'manifest.webmanifest', 'icon.svg')) {
    $from = Join-Path $server $webFile
    if (Test-Path $from) { Copy-Item $from $assets -Force }
}

& "$bt\aapt2.exe" compile --dir "$root\res" -o "$build\res.zip"
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

& "$bt\aapt2.exe" link `
    -o "$build\base.apk" `
    -I $androidJar `
    --manifest "$root\AndroidManifest.xml" `
    --java "$build\gen" `
    -A "$root\assets" `
    --min-sdk-version 26 `
    --target-sdk-version 34 `
    --version-code $VersionCode `
    --version-name $VersionName `
    "$build\res.zip"
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

# ---------------------------------------------------------------- java
$sources = @(Get-ChildItem "$root\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$sources += "$build\gen\com\glass\chat\R.java"

& $javac --release 17 -encoding UTF-8 -nowarn -classpath $androidJar -d "$build\classes" @sources
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

# ---------------------------------------------------------------- dex
$classes = @(Get-ChildItem "$build\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName })
& $java -cp "$bt\lib\d8.jar" com.android.tools.r8.D8 --release --min-api 26 --lib $androidJar --output "$build\dex" @classes
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

# ---------------------------------------------------------------- package
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$build\base.apk", 'Update')
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
    $zip, "$build\dex\classes.dex", 'classes.dex',
    [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null

# native bridge libraries (Rust), one folder per ABI
$jniDir = Join-Path $root 'jniLibs'
if (Test-Path $jniDir) {
    Get-ChildItem $jniDir -Recurse -Filter *.so | ForEach-Object {
        $entry = 'lib/{0}/{1}' -f $_.Directory.Name, $_.Name
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $zip, $_.FullName, $entry,
            [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
        Write-Host "packed $entry ($([math]::Round($_.Length / 1KB)) KB)"
    }
}
$zip.Dispose()

& "$bt\zipalign.exe" -f -p 4 "$build\base.apk" "$build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

# ---------------------------------------------------------------- sign
$ks = Join-Path $root 'debug.keystore'
if (-not (Test-Path $ks)) {
    & $keytool -genkeypair -v `
        -keystore $ks `
        -storepass android `
        -alias glass `
        -keypass android `
        -keyalg RSA `
        -keysize 2048 `
        -validity 10000 `
        -dname 'CN=Glass Chat,O=Personal,C=CN' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
}

& $java -jar "$bt\lib\apksigner.jar" sign `
    --ks $ks `
    --ks-pass pass:android `
    --key-pass pass:android `
    --out $Out `
    "$build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'apksigner sign failed' }

& $java -jar "$bt\lib\apksigner.jar" verify --print-certs $Out | Select-Object -First 6

# ---------------------------------------------------------------- publish
$sha = (Get-FileHash $Out -Algorithm SHA256).Hash.ToLower()
$sizeBytes = (Get-Item $Out).Length

if (Test-Path $server) {
    Copy-Item $Out (Join-Path $server 'glass-chat.apk') -Force
    $update = [ordered]@{
        versionCode = $VersionCode
        versionName = $VersionName
        size        = $sizeBytes
        sha256      = $sha
        apkUrl      = '/glass-chat.apk'
        notes       = $Notes
        publishedAt = (Get-Date).ToString('o')
    }
    $updateJson = $update | ConvertTo-Json
    [System.IO.File]::WriteAllText((Join-Path $server 'update.json'), $updateJson, (New-Object System.Text.UTF8Encoding($false)))
    Write-Host "published: glass-chat.apk + update.json"
}

$size = [math]::Round($sizeBytes / 1KB, 1)
Write-Host ""
Write-Host "APK: $Out ($size KB)"
Write-Host "sha256: $sha"

