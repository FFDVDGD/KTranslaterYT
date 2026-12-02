param(
    [Parameter(Mandatory)]
    [string]$Keystore,
    [string]$Alias = 'ktranslateryt',
    [string]$PasswordFile,
    [string]$InputApk = 'app\build\outputs\apk\release\app-release-unsigned.apk',
    [string]$OutDir = 'dist',
    [string]$Version,
    [string]$Sdk = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }),
    [string]$Jdk = $env:JAVA_HOME,
    [switch]$InitKeystore
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

function Invoke-Tool([string]$Tool, [string[]]$Arguments) {
    & $Tool @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Tool exited with code $LASTEXITCODE"
    }
}

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$gradleFile = Join-Path $repoRoot 'app\build.gradle.kts'
$gradleText = Get-Content -LiteralPath $gradleFile -Raw -Encoding UTF8

if (!$Version) {
    if ($gradleText -match '(?m)^\s*versionName\s*=\s*"([^"]+)"\s*$') {
        $Version = $Matches[1]
    } else {
        throw "Could not read versionName from $gradleFile"
    }
}

$resolvedKeystore = [System.IO.Path]::GetFullPath($Keystore)
if ($resolvedKeystore.StartsWith($repoRoot + [System.IO.Path]::DirectorySeparatorChar, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "Refusing to use a keystore inside the Git workspace ($resolvedKeystore). Store your release keystore outside the repository."
}

if (!$Jdk) {
    $studioJbr = "$env:ProgramFiles\Android\Android Studio\jbr"
    if (Test-Path $studioJbr) { $Jdk = $studioJbr }
}
$javaExe = if ($Jdk) { Join-Path $Jdk 'bin\java.exe' } else { 'java' }
$keytoolExe = if ($Jdk) { Join-Path $Jdk 'bin\keytool.exe' } else { 'keytool' }

if ($InitKeystore) {
    if (Test-Path -LiteralPath $resolvedKeystore) {
        throw "Keystore already exists: $resolvedKeystore"
    }
    $keystoreDir = Split-Path -Parent $resolvedKeystore
    if ($keystoreDir) { New-Item -ItemType Directory -Force $keystoreDir | Out-Null }
    $keytoolArgs = @(
        '-genkeypair',
        '-storetype', 'PKCS12',
        '-keystore', $resolvedKeystore,
        '-alias', $Alias,
        '-keyalg', 'RSA',
        '-keysize', '4096',
        '-validity', '10000',
        '-dname', 'CN=KTranslaterYT, O=FFDVDGD'
    )
    if ($PasswordFile) {
        $resolvedPass = (Resolve-Path -LiteralPath $PasswordFile).Path
        $keytoolArgs += @('-storepass:file', $resolvedPass)
    }
    Invoke-Tool $keytoolExe $keytoolArgs
    Write-Host "Created PKCS12 keystore at $resolvedKeystore (alias: $Alias). Back it up securely!"
    if (!(Test-Path -LiteralPath $InputApk)) {
        return
    }
}

if (!(Test-Path -LiteralPath $resolvedKeystore)) {
    throw "Keystore not found: $resolvedKeystore (pass -InitKeystore to create a new PKCS12 keystore)"
}

$resolvedInput = (Resolve-Path -LiteralPath $InputApk).Path

# Validate required modern Xposed metadata before signing.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($resolvedInput)
try {
    $entries = @($zip.Entries | ForEach-Object { $_.FullName })
    foreach ($required in @('AndroidManifest.xml', 'META-INF/xposed/module.prop', 'META-INF/xposed/java_init.list', 'META-INF/xposed/scope.list')) {
        if ($entries -notcontains $required) {
            throw "Input APK is missing required entry: $required"
        }
    }
} finally {
    $zip.Dispose()
}

$buildToolsRoot = Join-Path $Sdk 'build-tools'
$toolsDir = Get-ChildItem -LiteralPath $buildToolsRoot -Directory |
    Where-Object Name -Match '^\d+\.\d+\.\d+$' |
    Sort-Object { [version]$_.Name } -Descending |
    Select-Object -First 1
if (!$toolsDir) {
    throw "No Android build-tools found under $buildToolsRoot"
}

$apksignerJar = Join-Path $toolsDir.FullName 'lib\apksigner.jar'
$zipalignExe = Join-Path $toolsDir.FullName 'zipalign.exe'
if (!(Test-Path -LiteralPath $apksignerJar)) { throw "apksigner.jar not found at $apksignerJar" }
if (!(Test-Path -LiteralPath $zipalignExe)) { throw "zipalign.exe not found at $zipalignExe" }

$resolvedOutDir = [System.IO.Path]::GetFullPath($OutDir)
New-Item -ItemType Directory -Force $resolvedOutDir | Out-Null

$apkName = "KTranslaterYT-v$Version.apk"
$outApk = Join-Path $resolvedOutDir $apkName
$alignedApk = Join-Path $resolvedOutDir ".aligned-$apkName"

try {
    Invoke-Tool $zipalignExe @('-f', '-P', '16', '4', $resolvedInput, $alignedApk)

    $signArgs = @(
        '-jar', $apksignerJar, 'sign',
        '--ks', $resolvedKeystore,
        '--ks-key-alias', $Alias,
        '--v1-signing-enabled', 'false',
        '--v2-signing-enabled', 'true',
        '--v3-signing-enabled', 'true',
        '--v4-signing-enabled', 'false',
        '--debuggable-apk-permitted', 'false',
        '--out', $outApk
    )
    if ($PasswordFile) {
        $resolvedPass = (Resolve-Path -LiteralPath $PasswordFile).Path
        $signArgs += @('--ks-pass', "file:$resolvedPass")
    }
    $signArgs += $alignedApk

    Invoke-Tool $javaExe $signArgs
    Invoke-Tool $javaExe @('-jar', $apksignerJar, 'verify', '--verbose', '--print-certs', $outApk)
    Invoke-Tool $zipalignExe @('-c', '-P', '16', '-v', '4', $outApk)

    $hash = (Get-FileHash -LiteralPath $outApk -Algorithm SHA256).Hash.ToLowerInvariant()
    $sumsPath = Join-Path $resolvedOutDir 'SHA256SUMS'
    $utf8NoBom = [System.Text.UTF8Encoding]::new($false)
    [System.IO.File]::WriteAllText($sumsPath, "$hash  $apkName`n", $utf8NoBom)

    Write-Host ""
    Write-Host "Signed Release APK : $outApk"
    Write-Host "SHA256SUMS         : $sumsPath"
    Write-Host "APK SHA-256        : $hash"
} finally {
    if (Test-Path -LiteralPath $alignedApk) {
        Remove-Item -LiteralPath $alignedApk -Force
    }
}
