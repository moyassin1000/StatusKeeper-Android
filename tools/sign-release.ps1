[CmdletBinding()]
param(
  [string]$ArtifactFolder = (Split-Path -Parent $PSScriptRoot),
  [string]$ReferenceAab,
  [string]$ExpectedSha256,
  [string]$Keystore = (Join-Path $env:USERPROFILE 'StatusSaveKit-signing\statussavekit-upload.p12'),
  [string]$Alias = 'statuskeeper-upload'
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
function Run-Native([string]$Exe,[string[]]$Arguments) {
  $old = $ErrorActionPreference
  try {
    $ErrorActionPreference = 'Continue'
    $result = (& $Exe @Arguments 2>&1 | Out-String)
    $code = $LASTEXITCODE
  } finally { $ErrorActionPreference = $old }
  if ($code -ne 0) { throw "Tool failed (exit $code): $([IO.Path]::GetFileName($Exe))" }
  return $result
}
function Find-Jdk([string]$Name) {
  $cmd = Get-Command $Name -ErrorAction SilentlyContinue
  if ($cmd) { return $cmd.Source }
  $paths = @()
  if ($env:JAVA_HOME) { $paths += (Join-Path $env:JAVA_HOME "bin\$Name") }
  if ($env:ProgramFiles) { $paths += (Join-Path $env:ProgramFiles "Android\Android Studio\jbr\bin\$Name") }
  foreach ($path in $paths) { if (Test-Path -LiteralPath $path -PathType Leaf) { return $path } }
  throw "$Name missing. Install JDK 17 or Android Studio."
}
function Normalize-Digest([string]$Value) {
  $v = ($Value -replace '[:\s]','').ToUpperInvariant()
  if ($v -notmatch '^[0-9A-F]{64}$') { throw 'Expected a SHA-256 certificate fingerprint (64 hex digits).' }
  return $v
}
function Read-Digest([string]$Text) {
  $matchesFound = @([regex]::Matches($Text,'(?im)^\s*SHA-?256:\s*([0-9a-f:]+)\s*$') | ForEach-Object { Normalize-Digest $_.Groups[1].Value } | Select-Object -Unique)
  if ($matchesFound.Count -ne 1) { throw 'Expected exactly one certificate fingerprint.' }
  return $matchesFound[0]
}
function Find-Input([string]$Name) {
  $items = @(Get-ChildItem -LiteralPath $ArtifactFolder -Recurse -File -Filter $Name)
  if ($items.Count -ne 1) { throw "Expected one $Name in extracted artifact. Found $($items.Count)." }
  return $items[0].FullName
}
function Assert-Unsigned([string]$File) {
  $zip = [IO.Compression.ZipFile]::OpenRead($File)
  try {
    if (@($zip.Entries | Where-Object {$_.FullName -match '(?i)^META-INF/.*\.(SF|RSA|DSA|EC)$'}).Count -gt 0) {
      throw "Already has JAR signatures: $File"
    }
  } finally { $zip.Dispose() }
}
function Secret-ToEnv([string]$Name,[Security.SecureString]$Value) {
  $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($Value)
  try { [Environment]::SetEnvironmentVariable($Name,[Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr),'Process') }
  finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr) }
}
$stage = $null
try {
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  if (!(Test-Path -LiteralPath $Keystore -PathType Leaf)) { throw "Original upload key not found: $Keystore. Do NOT create a new key." }
  $keytool = Find-Jdk 'keytool.exe'
  $jarsigner = Find-Jdk 'jarsigner.exe'
  $sdkRoots = @($env:ANDROID_HOME,$env:ANDROID_SDK_ROOT,(Join-Path $env:LOCALAPPDATA 'Android\Sdk')) | Where-Object {$_ -and (Test-Path -LiteralPath $_ -PathType Container)}
  $bt = $null
  foreach ($sdk in $sdkRoots) {
    $candidate = Join-Path $sdk 'build-tools\36.0.0'
    if ((Test-Path (Join-Path $candidate 'apksigner.bat')) -and (Test-Path (Join-Path $candidate 'zipalign.exe')) -and (Test-Path (Join-Path $candidate 'aapt.exe'))) { $bt = $candidate; break }
  }
  if (!$bt) { throw 'Install Android SDK Build-Tools 36.0.0 using Android Studio SDK Manager first.' }
  $apkSigner = Join-Path $bt 'apksigner.bat'
  $zipalign = Join-Path $bt 'zipalign.exe'
  $aapt = Join-Path $bt 'aapt.exe'
  $aab = Find-Input 'app-release.aab'
  $apk = Find-Input 'app-release-unsigned.apk'
  Assert-Unsigned $aab
  Assert-Unsigned $apk
  $badging = Run-Native $aapt @('dump','badging',$apk)
  $match = [regex]::Match($badging,"(?m)^package: name='com\.statuskeeper\.local' versionCode='([0-9]+)' versionName='([0-9.]+)'")
  if (!$match.Success) { throw 'Unexpected package or version.' }
  $version = $match.Groups[2].Value
  $build = $match.Groups[1].Value
  $pinFile = Join-Path (Split-Path -Parent $Keystore) 'upload-certificate.sha256'
  $pin = $null
  if (Test-Path -LiteralPath $pinFile) { $pin = Normalize-Digest (Get-Content -LiteralPath $pinFile -Raw) }
  if ($ReferenceAab) {
    $ref = (Resolve-Path -LiteralPath $ReferenceAab).Path
    $verified = Run-Native $jarsigner @('-J-Duser.language=en','-J-Duser.country=US','-verify',$ref)
    if ($verified -notmatch 'jar verified\.') { throw 'Reference AAB signature not verified.' }
    $refPin = Read-Digest (Run-Native $keytool @('-J-Duser.language=en','-J-Duser.country=US','-printcert','-jarfile',$ref))
    if ($pin -and $pin -ne $refPin) { throw 'Reference certificate differs from pinned certificate.' }
    $pin = $refPin
  }
  if ($ExpectedSha256) {
    $provided = Normalize-Digest $ExpectedSha256
    if ($pin -and $pin -ne $provided) { throw 'Provided fingerprint differs from pinned certificate.' }
    $pin = $provided
  }
  if (!$pin) {
    Write-Host 'First run: copy SHA-256 from Play Console > App integrity > UPLOAD key certificate (not app signing key).'
    $pin = Normalize-Digest (Read-Host 'Upload certificate SHA-256')
  }
  $store = Read-Host 'Original keystore password (local only)' -AsSecureString
  Secret-ToEnv 'SK_SIGN_STORE_PASSWORD' $store
  $store.Dispose()
  # PKCS12 uses the same password for the private key and store.
  [Environment]::SetEnvironmentVariable('SK_SIGN_KEY_PASSWORD',$env:SK_SIGN_STORE_PASSWORD,'Process')
  $cert = Run-Native $keytool @('-J-Duser.language=en','-J-Duser.country=US','-list','-v','-keystore',$Keystore,'-storetype','PKCS12','-alias',$Alias,'-storepass:env','SK_SIGN_STORE_PASSWORD')
  if ((Read-Digest $cert) -ne $pin) { throw 'Original upload key certificate does NOT match the pinned fingerprint. Nothing signed.' }
  $output = Join-Path $ArtifactFolder "StatusSaveKit-v$version-Build$build-signed"
  if (Test-Path -LiteralPath $output) { throw "Output already exists: $output. Move it first; nothing overwritten." }
  $stage = Join-Path $ArtifactFolder ('.signing-' + [guid]::NewGuid().ToString('N'))
  New-Item -ItemType Directory -Path $stage | Out-Null
  $signedAab = Join-Path $stage "StatusSaveKit-v$version-Build$build-upload-signed.aab"
  $signedApk = Join-Path $stage "StatusSaveKit-v$version-Build$build-upload-key-signed.apk"
  $aligned = Join-Path $stage 'aligned.apk'
  $null = Run-Native $jarsigner @('-keystore',$Keystore,'-storetype','PKCS12','-storepass:env','SK_SIGN_STORE_PASSWORD','-keypass:env','SK_SIGN_KEY_PASSWORD','-signedjar',$signedAab,$aab,$Alias)
  $verified = Run-Native $jarsigner @('-J-Duser.language=en','-J-Duser.country=US','-verify',$signedAab)
  if ($verified -notmatch 'jar verified\.') { throw 'AAB signature verification failed.' }
  if ((Read-Digest (Run-Native $keytool @('-J-Duser.language=en','-J-Duser.country=US','-printcert','-jarfile',$signedAab))) -ne $pin) { throw 'AAB signer mismatch.' }
  $null = Run-Native $zipalign @('-P','16','-f','4',$apk,$aligned)
  $null = Run-Native $apkSigner @('sign','--ks',$Keystore,'--ks-type','PKCS12','--ks-key-alias',$Alias,'--ks-pass','env:SK_SIGN_STORE_PASSWORD','--key-pass','env:SK_SIGN_KEY_PASSWORD','--out',$signedApk,$aligned)
  $verifiedApk = Run-Native $apkSigner @('verify','--verbose','--print-certs',$signedApk)
  $signers = @([regex]::Matches($verifiedApk,'(?im)^Signer #\d+ certificate SHA-256 digest:\s*([0-9a-f:]+)\s*$') | ForEach-Object { Normalize-Digest $_.Groups[1].Value })
  if ($signers.Count -ne 1 -or $signers[0] -ne $pin) { throw 'APK signer mismatch.' }
  $null = Run-Native $zipalign @('-c','-P','16','4',$signedApk)
  Remove-Item -LiteralPath $aligned
  $report = @("Package: com.statuskeeper.local","Version: $version ($build)","Upload certificate SHA-256: $pin","Both signatures verified locally.","APK is upload-key signed, NOT necessarily Play app-signing-key signed.")
  foreach ($file in @($signedAab,$signedApk)) { $report += "$([IO.Path]::GetFileName($file)) SHA256: $((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash)" }
  $report | Set-Content -LiteralPath (Join-Path $stage 'signature-report.txt') -Encoding ASCII
  if (!(Test-Path -LiteralPath $pinFile)) { Set-Content -LiteralPath $pinFile -Value $pin -Encoding ASCII -NoNewline }
  Move-Item -LiteralPath $stage -Destination $output
  $stage = $null
  Write-Host "SUCCESS: $output"
  Write-Host 'AAB: upload to Play after approval. APK: clean install or update of same upload-key-signed APK only.'
  Write-Host 'For a Play-installed app, use a Play-distributed update or Play-signed universal APK instead.'
} finally {
  [Environment]::SetEnvironmentVariable('SK_SIGN_STORE_PASSWORD',$null,'Process')
  [Environment]::SetEnvironmentVariable('SK_SIGN_KEY_PASSWORD',$null,'Process')
  if ($stage -and (Test-Path -LiteralPath $stage)) { Remove-Item -LiteralPath $stage -Recurse -Force }
}
