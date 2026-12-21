# Sign a local, unsigned release with a per-user key. Never use the Android debug key for upgrades.
[CmdletBinding()]
param(
    [string]$ReleaseDir = (Join-Path $PSScriptRoot '..\app\build\outputs\apk\release')
)
$ErrorActionPreference = 'Stop'
if ($env:OS -ne 'Windows_NT') { throw 'This helper uses Windows DPAPI.' }
$metadata = Get-Content -Raw -LiteralPath (Join-Path $ReleaseDir 'output-metadata.json') | ConvertFrom-Json
if ($metadata.applicationId -ne 'com.kefanlee.hongguoqingtiao' -or $metadata.elements.Count -ne 1) {
    throw 'Expected a single QingTiao APK.'
}
$entry = $metadata.elements[0]
$inputApk = (Resolve-Path -LiteralPath (Join-Path $ReleaseDir $entry.outputFile)).Path
$dist = New-Item -ItemType Directory -Force -Path (Join-Path $PSScriptRoot '..\dist')
$outputApk = Join-Path $dist.FullName "LiteLeap-$($entry.versionName).apk"
$homeDir = Join-Path $env:USERPROFILE 'AppData\Local\HongguoDev\signing\HongGuoQingTiao'
$keyFile = Join-Path $homeDir 'qingtiao.p12'
$protectedPass = Join-Path $homeDir 'qingtiao.dpapi'
$tools = Join-Path $env:ANDROID_HOME 'build-tools\34.0.0'
$keyTool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
$signer = Join-Path $tools 'apksigner.bat'
foreach ($file in @($keyTool, $signer)) {
    if (-not (Test-Path -LiteralPath $file)) { throw "Missing $file" }
}
if ((Test-Path -LiteralPath $keyFile) -ne (Test-Path -LiteralPath $protectedPass)) {
    throw "Incomplete signing material. Restore both files in $homeDir."
}
try {
    if (-not (Test-Path -LiteralPath $keyFile)) {
        New-Item -ItemType Directory -Force -Path $homeDir | Out-Null
        $random = [byte[]]::new(32)
        $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
        try { $rng.GetBytes($random) } finally { $rng.Dispose() }
        $env:QINGTIAO_LOCAL_PASS = [Convert]::ToBase64String($random)
        ConvertTo-SecureString -String $env:QINGTIAO_LOCAL_PASS -AsPlainText -Force |
            ConvertFrom-SecureString | Set-Content -LiteralPath $protectedPass -Encoding ascii
        & $keyTool -genkeypair -alias qingtiao -keystore $keyFile -storetype PKCS12 -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=kefanlee, OU=HongGuoQingTiao' -storepass:env QINGTIAO_LOCAL_PASS -noprompt
        if ($LASTEXITCODE) { throw 'Key generation failed.' }
    } else {
        $pass = Get-Content -LiteralPath $protectedPass | ConvertTo-SecureString
        $env:QINGTIAO_LOCAL_PASS = [Net.NetworkCredential]::new('', $pass).Password
    }
    & $signer sign --ks $keyFile --ks-key-alias qingtiao --ks-pass env:QINGTIAO_LOCAL_PASS --v4-signing-enabled false --out $outputApk $inputApk
    if ($LASTEXITCODE) { throw 'Signing failed.' }
} finally {
    $env:QINGTIAO_LOCAL_PASS = $null
}
& $signer verify --verbose --print-certs $outputApk
if ($LASTEXITCODE) { throw 'Signature verification failed.' }
& (Join-Path $tools 'zipalign.exe') -c 4 $outputApk
if ($LASTEXITCODE) { throw 'APK alignment verification failed.' }
$hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $outputApk).Hash.ToLowerInvariant()
"$hash  $([IO.Path]::GetFileName($outputApk))" | Set-Content -LiteralPath "$outputApk.sha256" -Encoding ascii
Write-Output "$outputApk  SHA-256 $hash"
