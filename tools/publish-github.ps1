# Publish an APK + update.json to GitHub using the `gh` CLI (no PAT plumbing).
#
#   .\tools\publish-github.ps1 -Notes "修复了 xxx"
#
# What it does:
#   1. reads versionCode/versionName from the built APK
#   2. creates the release tag (or uploads into an existing one, --clobber)
#   3. rewrites update.json with the real size/sha256/release URL
#   4. commits + pushes update.json
#
# Requires: gh logged in (gh auth status), a git checkout with an `origin`.

param(
    [string]$Repo = 'ctomall/glass-chat',
    [string]$Apk = (Join-Path (Split-Path -Parent $PSScriptRoot) 'android\GlassChat.apk'),
    [string]$Tag = '',
    [string]$Notes = 'Glass Chat release',
    [string]$Branch = 'main',
    [switch]$DryRun
)

$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent $PSScriptRoot

function Fail($message) { Write-Host "error: $message" -ForegroundColor Red; exit 1 }

if (-not (Test-Path $Apk)) { Fail "APK not found: $Apk (build it first: cd android; .\build.ps1)" }

# ---------------------------------------------------------------- tooling
$gh = (Get-Command gh -ErrorAction SilentlyContinue)
if (-not $gh) {
    $candidate = 'C:\Program Files\GitHub CLI\gh.exe'
    if (Test-Path $candidate) { $gh = Get-Item $candidate } else { Fail 'gh CLI not found' }
}
$ghExe = if ($gh.Source) { $gh.Source } else { $gh.FullName }

& $ghExe auth status 2>&1 | Out-Null
if ($LASTEXITCODE -ne 0) { Fail 'gh is not logged in (run: gh auth login)' }

$aapt2 = 'E:\dev\android-sdk\build-tools\36.0.0\aapt2.exe'
if (-not (Test-Path $aapt2)) { Fail "aapt2 not found at $aapt2" }

# ---------------------------------------------------------------- version
$badging = & $aapt2 dump badging $Apk 2>&1 | Where-Object { $_ -like 'package:*' } | Select-Object -First 1
if ($badging -notmatch "versionCode='(\d+)' versionName='([^']*)'") {
    Fail "cannot read version from $Apk"
}
$versionCode = [int]$Matches[1]
$versionName = $Matches[2]
if (-not $Tag) { $Tag = "v$versionName" }

$size = (Get-Item $Apk).Length
$sha = (Get-FileHash $Apk -Algorithm SHA256).Hash.ToLower()
$apkUrl = "https://github.com/$Repo/releases/download/$Tag/GlassChat.apk"

Write-Host "publishing $versionName ($versionCode) -> $Repo $Tag"
Write-Host "  apk   $([math]::Round($size / 1MB, 2)) MB"
Write-Host "  sha   $sha"

if ($DryRun) { Write-Host 'dry run: stopping before any remote change'; exit 0 }

# ---------------------------------------------------------------- release
& $ghExe release view $Tag --repo $Repo 2>&1 | Out-Null
if ($LASTEXITCODE -ne 0) {
    & $ghExe release create $Tag $Apk --repo $Repo --title $Tag --notes $Notes
    if ($LASTEXITCODE -ne 0) { Fail 'release create failed' }
    Write-Host "created release $Tag"
} else {
    & $ghExe release upload $Tag $Apk --repo $Repo --clobber
    if ($LASTEXITCODE -ne 0) { Fail 'release upload failed' }
    Write-Host "uploaded asset into existing release $Tag"
}

# ---------------------------------------------------------------- manifest
$manifest = [ordered]@{
    versionCode = $versionCode
    versionName = $versionName
    size        = $size
    sha256      = $sha
    apkUrl      = $apkUrl
    notes       = $Notes
    publishedAt = (Get-Date).ToString('o')
} | ConvertTo-Json
$manifestPath = Join-Path $root 'update.json'
[IO.File]::WriteAllText($manifestPath, $manifest, (New-Object System.Text.UTF8Encoding($false)))

# Also ship the manifest as a release asset: raw.githubusercontent caches the
# branch ref for minutes and `releases/latest/download` has no such problem,
# which is what the app should point at.
& $ghExe release upload $Tag $manifestPath --repo $Repo --clobber
if ($LASTEXITCODE -ne 0) { Fail 'manifest asset upload failed' }
Write-Host 'uploaded update.json release asset'

Push-Location $root
try {
    & git add update.json
    & git -c user.name=ctomall -c user.email=ctomall@users.noreply.github.com commit -q -m "chore: update manifest for $Tag" 2>&1 | Out-Null
    $committed = ($LASTEXITCODE -eq 0)
    if ($committed) {
        & git push origin $Branch 2>&1 | Out-Null
        if ($LASTEXITCODE -ne 0) { Fail 'git push failed' }
        Write-Host 'manifest committed and pushed'
    } else {
        Write-Host 'manifest unchanged, nothing to commit'
    }
} finally {
    Pop-Location
}

# ---------------------------------------------------------------- summary
$raw = "https://github.com/$Repo/releases/latest/download/update.json"
Write-Host ''
Write-Host "release : https://github.com/$Repo/releases/tag/$Tag"
Write-Host "manifest: $raw"
Write-Host "apk     : $apkUrl"
Write-Host ''
Write-Host "apps already on GitHub OTA pick this up on next launch."
Write-Host "point the app at: $raw"; Write-Host "to bake the source into a fresh build:"
Write-Host "  cd android; .\build.ps1 -VersionCode $($versionCode + 1) -VersionName <next> -UpdateUrl $raw"
