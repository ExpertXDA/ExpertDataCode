param(
    [string] $GameDirectory = (Join-Path $PSScriptRoot '..\run-smoke'),
    [string] $DownloadCache = (Join-Path $env:LOCALAPPDATA 'ExpertDataCode\downloads')
)

$ErrorActionPreference = 'Stop'
$game = [System.IO.Path]::GetFullPath($GameDirectory)
$downloads = [System.IO.Path]::GetFullPath($DownloadCache)
New-Item -ItemType Directory -Force -Path $game, $downloads | Out-Null

function Get-VerifiedArchive {
    param([string] $Url, [string] $Destination, [string] $Sha256)
    if (-not (Test-Path -LiteralPath $Destination) -or (Get-FileHash -LiteralPath $Destination).Hash -ne $Sha256) {
        $download = "$Destination.partial"
        & curl.exe -fLsS --retry 2 --connect-timeout 15 --max-time 300 --output $download $Url
        if ($LASTEXITCODE -ne 0) { throw "Download failed for $Url" }
        if ((Get-FileHash -LiteralPath $download).Hash -ne $Sha256) {
            throw "SHA-256 mismatch for $download"
        }
        Move-Item -LiteralPath $download -Destination $Destination -Force
    }
}

$workbenchVersion = '1.143.17232'
$workbenchName = "vscodium-reh-web-win32-x64-$workbenchVersion.tar.gz"
$workbenchHash = '391348E8FCECce9A6A14907D9663D5D0A67726ABB2A001A71AAABE2616613489'
$workbenchDirectory = Join-Path $game "expertdata\vscodium-$workbenchVersion"
if (-not (Test-Path -LiteralPath (Join-Path $workbenchDirectory '.edc-integrity'))) {
    $archive = Join-Path $downloads $workbenchName
    Get-VerifiedArchive "https://github.com/VSCodium/vscodium/releases/download/$workbenchVersion/$workbenchName" $archive $workbenchHash
    New-Item -ItemType Directory -Force -Path $workbenchDirectory | Out-Null
    & tar.exe -xf $archive -C $workbenchDirectory
    if ($LASTEXITCODE -ne 0) { throw 'Code-OSS extraction failed' }
    Set-Content -LiteralPath (Join-Path $workbenchDirectory '.verified') -Value $workbenchHash.ToLowerInvariant() -Encoding Ascii
}

$nativeVersion = 'jcef-d3de827+cef-146.0.10+g8219561+chromium-146.0.7680.179'
$nativeName = "jcef-natives-windows-amd64-$nativeVersion"
$nativeHash = 'E9A2D4EF3C33B372C24655EE4CDAF9EF23FE2DE5F7E57410576569977299C4B4'
$cefDirectory = Join-Path $game 'config\mcef-modern\jcef'
if (-not (Test-Path -LiteralPath (Join-Path $cefDirectory '.edc-integrity'))) {
    $archive = Join-Path $downloads "$nativeName.jar"
    Get-VerifiedArchive "https://repo.maven.apache.org/maven2/me/friwi/jcef-natives-windows-amd64/$nativeVersion/$nativeName.jar" $archive $nativeHash
    & tar.exe -xf $archive -C $downloads "$nativeName.tar.gz"
    if ($LASTEXITCODE -ne 0) { throw 'JCEF bundle extraction failed' }
    New-Item -ItemType Directory -Force -Path $cefDirectory | Out-Null
    & tar.exe -xf (Join-Path $downloads "$nativeName.tar.gz") -C $cefDirectory
    if ($LASTEXITCODE -ne 0) { throw 'JCEF native extraction failed' }
    New-Item -ItemType File -Force -Path (Join-Path $cefDirectory 'install.lock') | Out-Null
}

function Write-IntegrityManifest([string] $Directory, [string] $ArchiveHash) {
    $paths = [string[]][IO.Directory]::GetFiles($Directory, '*', [IO.SearchOption]::AllDirectories)
    [Array]::Sort($paths, [StringComparer]::OrdinalIgnoreCase)
    $lines = [Collections.Generic.List[string]]::new()
    $lines.Add($ArchiveHash.ToLowerInvariant())
    foreach ($path in $paths) {
        $relative = [IO.Path]::GetRelativePath($Directory, $path)
        if ($relative -eq '.edc-integrity') { continue }
        $digest = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
        $lines.Add("$digest $relative")
    }
    [IO.File]::WriteAllText((Join-Path $Directory '.edc-integrity'), ($lines -join [char]10) + [char]10)
}

if (-not (Test-Path -LiteralPath (Join-Path $workbenchDirectory '.edc-integrity'))) {
    Write-IntegrityManifest $workbenchDirectory $workbenchHash
}
if (-not (Test-Path -LiteralPath (Join-Path $cefDirectory '.edc-integrity'))) {
    Write-IntegrityManifest $cefDirectory $nativeHash
}
Write-Output "Workbench and JCEF are ready in $game"
