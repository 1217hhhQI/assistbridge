# Build assistbridge.apk without Gradle (aapt2 + javac + d8 + apksigner)
# Requirements:
#   JDK 17           -> set JAVA_HOME
#   Android SDK      -> set ANDROID_HOME  (needs build-tools 34+ and platform android-34)
#
# Usage:  powershell -ExecutionPolicy Bypass -File .\build.ps1
param(
  [string]$JdkHome = $env:JAVA_HOME,
  [string]$AndroidHome = $env:ANDROID_HOME
)
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.IO.Compression.FileSystem

$root = $PSScriptRoot
if (-not $JdkHome) { throw "JAVA_HOME not set" }
if (-not $AndroidHome) { throw "ANDROID_HOME not set" }

$bt = Get-ChildItem "$AndroidHome\build-tools" -Directory | Sort-Object Name | Select-Object -Last 1
$plat = Get-ChildItem "$AndroidHome\platforms" -Directory | Sort-Object Name | Select-Object -Last 1
$ajar = Join-Path $plat.FullName "android.jar"
Write-Host "build-tools: $($bt.FullName)"
Write-Host "platform   : $($plat.FullName)"

$env:JAVA_HOME = $JdkHome
$env:PATH = "$JdkHome\bin;$($bt.FullName);$env:PATH"

# 1. javac
$classes = Join-Path $root "build\classes"
Remove-Item (Join-Path $root "build") -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force $classes | Out-Null
$cp = "$ajar;$root\libs\shizuku-api-13.1.5.jar;$root\libs\shizuku-aidl-13.1.5.jar"
$sources = Get-ChildItem "$root\app\src" -Recurse -Filter *.java | Select-Object -ExpandProperty FullName
& "$JdkHome\bin\javac.exe" -encoding UTF-8 --release 8 -classpath $cp -d $classes $sources
if (-not (Test-Path (Join-Path $classes "com\littlesauce\assistbridge\BridgeService.class"))) { throw "javac failed" }

# 2. classes.jar
$classesJar = Join-Path $root "build\classes.jar"
[System.IO.Compression.ZipFile]::CreateFromDirectory($classes, $classesJar)

# 3. d8
$dex = Join-Path $root "build\dex"
New-Item -ItemType Directory -Force $dex | Out-Null
& "$($bt.FullName)\d8.bat" --lib $ajar --output $dex $classesJar `
    "$root\libs\shizuku-api-13.1.5.jar" "$root\libs\shizuku-provider-13.1.5.jar" "$root\libs\shizuku-aidl-13.1.5.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

# 4. aapt2 (resources)
$resZip = Join-Path $root "build\res.zip"
& "$($bt.FullName)\aapt2.exe" compile --dir "$root\app\res" -o $resZip
$base = Join-Path $root "build\base.apk"
& "$($bt.FullName)\aapt2.exe" link -o $base -I $ajar --manifest "$root\app\AndroidManifest.xml" -R $resZip `
    --auto-add-overlay --min-sdk-version 29 --target-sdk-version 34
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

# 5. add classes.dex
$zip = [System.IO.Compression.ZipFile]::Open($base, 'Update')
$e = $zip.CreateEntry("classes.dex", [System.IO.Compression.CompressionLevel]::NoCompression)
$st = $e.Open(); $b = [System.IO.File]::ReadAllBytes("$dex\classes.dex"); $st.Write($b, 0, $b.Length); $st.Close(); $zip.Dispose()

# 6. zipalign + sign
$aligned = Join-Path $root "build\aligned.apk"
& "$($bt.FullName)\zipalign.exe" -f 4 $base $aligned
$ks = Join-Path $root "build\debug.keystore"
if (-not (Test-Path $ks)) {
  & "$JdkHome\bin\keytool.exe" -genkeypair -keystore $ks -alias a -keyalg RSA -keysize 2048 `
      -validity 10000 -storepass android -keypass android -dname "CN=assistbridge"
}
$out = Join-Path $root "prebuilt\assistbridge.apk"
& "$JdkHome\bin\java.exe" -jar "$($bt.FullName)\lib\apksigner.jar" sign `
    --ks $ks --ks-pass pass:android --key-pass pass:android --out $out $aligned
Write-Host "built: $out"
