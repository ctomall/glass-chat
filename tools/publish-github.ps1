# Publish an APK + update.json to a GitHub repo so the app can self-update.
#
#   $env:GITHUB_TOKEN = "ghp_..."      # repo scope, classic or fine-grained
#   .\publish-github.ps1 -Repo yourname/glass-chat -Notes "修复 xxx"
#
# Then bake the raw URL into the app:
#   cd ..\android
#   .\build.ps1 -UpdateUrl https://raw.githubusercontent.com/yourname/glass-chat/main/update.json

param(
    [Parameter(Mandatory = $true)][string]$Repo,
    [string]$Token = $env:GITHUB_TOKEN,
    [string]$Apk = (Join-Path (Split-Path -Parent $PSScriptRoot) 'android\GlassChat.apk'),
    [string]$Tag = '',
    [string]$Notes = 'Glass Chat release',
    [string]$Branch = 'main'
)

$ErrorActionPreference = 'Stop'

if (-not $Token) { throw 'GITHUB_TOKEN is not set' }
if (-not (Test-Path $Apk)) { throw "APK not found: $Apk" }

$headers = @{
    Authorization          = "Bearer $Token"
    Accept                 = 'application/vnd.github+json'
    'X-GitHub-Api-Version' = '2022-11-28'
    'User-Agent'           = 'glass-chat-publisher'
}

# ---------------------------------------------------------------- version
$bt = 'E:\dev\android-sdk\build-tools\36.0.0\aapt2.exe'
$badging = & $bt dump badging $Apk 2>&1 | Select-Object -First 1
if ($badging -notmatch "versionCode='(\d+)'.*versionName='([^']*)'") {
    throw "cannot read version from $Apk"
}
$versionCode = [int]$Matches[1]
$versionName = $Matches[2]
if (-not $Tag) { $Tag = "v$versionName" }
Write-Host "publishing $versionName ($versionCode) as $Tag"

$size = (Get-Item $Apk).Length
$sha = (Get-FileHash $Apk -Algorithm SHA256).Hash.ToLower()

# ---------------------------------------------------------------- release
$release = $null
try {
    $release = Invoke-RestMethod -Method Post `
        -Uri "https://api.github.com/repos/$Repo/releases" `
        -Headers $headers `
        -Body (@{ tag_name = $Tag; name = $Tag; body = $Notes; draft = $false; prerelease = $false } | ConvertTo-Json) `
        -ContentType 'application/json'
    Write-Host "created release $($release.id)"
} catch {
    $status = $_.Exception.Response.StatusCode.value__
    if ($status -ne 422) { throw }
    $release = Invoke-RestMethod -Uri "https://api.github.com/repos/$Repo/releases/tags/$Tag" -Headers $headers
    Write-Host "release $Tag already exists, reusing"
}

# ---------------------------------------------------------------- asset
$assets = Invoke-RestMethod -Uri "https://api.github.com/repos/$Repo/releases/$($release.id)/assets" -Headers $headers
foreach ($asset in $assets) {
    if ($asset.name -eq 'GlassChat.apk') {
        Invoke-RestMethod -Method Delete -Uri "https://api.github.com/repos/$Repo/releases/assets/$($asset.id)" -Headers $headers | Out-Null
        Write-Host "removed old asset $($asset.id)"
    }
}

$uploadUrl = ($release.upload_url -replace '\{\?name,label\}', '') + '?name=GlassChat.apk'
Invoke-RestMethod -Method Post `
    -Uri $uploadUrl `
    -Headers $headers `
    -InFile $Apk `
    -ContentType 'application/vnd.android.package-archive' | Out-Null
Write-Host "uploaded GlassChat.apk"

$apkUrl = "https://github.com/$Repo/releases/download/$Tag/GlassChat.apk"

# ---------------------------------------------------------------- update.json
$manifest = [ordered]@{
    versionCode = $versionCode
    versionName = $versionName
    size        = $size
    sha256      = $sha
    apkUrl      = $apkUrl
    notes       = $Notes
    publishedAt = (Get-Date).ToString('o')
} | ConvertTo-Json

$contentUrl = "https://api.github.com/repos/$Repo/contents/update.json"
$existingSha = $null
try {
    $existing = Invoke-RestMethod -Uri "$contentUrl?ref=$Branch" -Headers $headers
    $existingSha = $existing.sha
} catch {
    # first publish: file does not exist yet
}

$body = @{
    message = "chore: update manifest for $Tag"
    content = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($manifest))
    branch  = $Branch
}
if ($existingSha) { $body.sha = $existingSha }

Invoke-RestMethod -Method Put -Uri $contentUrl -Headers $headers `
    -Body ($body | ConvertTo-Json) -ContentType 'application/json' | Out-Null

Write-Host ''
Write-Host "update source for the app:"
Write-Host "  https://raw.githubusercontent.com/$Repo/$Branch/update.json"
Write-Host ''
Write-Host "bake it with:"
Write-Host "  cd android; .\build.ps1 -UpdateUrl https://raw.githubusercontent.com/$Repo/$Branch/update.json"
