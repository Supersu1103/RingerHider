# RingerHider one-click build script
# Usage:  powershell -NoProfile -ExecutionPolicy Bypass -File build_apk.ps1
# Output: RingerHider-v3.3.apk in the workspace root (overwritten)
#
# Toolchain layout on this machine (migrated 2026-12-01):
#   C:\Users\lw100\tools\jdk-21.0.13.1+2                    JDK 21 (GreenJDK-style portable)
#   C:\Users\lw100\tools\android-sdk                        Android SDK (platform-35, build-tools 35.0.0)
#   C:\Users\lw100\tools\libs\api-82.jar                   Xposed API 82
#   C:\Users\lw100\tools\sign.keystore                      signing key (store/key pass: ringer123)
#
# Notes:
#   - JDK 21 dropped -bootclasspath; compile with -source/-target 8 + -classpath android.jar.
#   - Intermediate build dir is ASCII-only, because d8.bat / apksigner.bat corrupt
#     non-ASCII arguments.
#   - d8 needs the output dir pre-created; aapt2 link needs --auto-add-overlay.
#   - Keep this file UTF-8 with BOM (PowerShell 5.1 needs the BOM for the Chinese workspace path).

param()
$ErrorActionPreference = "Continue"
$W = Split-Path -Parent $PSScriptRoot          # workspace root (parent of RingerHider folder)
$T = "C:\Users\lw100\tools"
$BT = "$T\android-sdk\build-tools\35.0.0"
$AJ = "$T\android-sdk\platforms\android-35\android.jar"
$XP = "$T\libs\api-82.jar"
$B = "$T\build"
$env:JAVA_HOME = "$T\jdk-21.0.13.1+2"
$env:Path = "$T\jdk-21.0.13.1+2\bin;$env:Path"

if (Test-Path $B) { Remove-Item $B -Recurse -Force }
# 防御：Remove-Item 可能因文件锁静默失败 → 旧 class 残留骗过后续检查，
# 使编译错误被掩盖（真机实证多次）。确认清空，失败则强制再试一次。
if (Test-Path "$B\out\classes") {
    Write-Host "WARN: build dir not cleared, retrying"
    Start-Sleep -Seconds 2
    Remove-Item $B -Recurse -Force -ErrorAction SilentlyContinue
}
New-Item -ItemType Directory -Path "$B\out\dex","$B\out\classes","$B\src\com\ringerhider" -Force | Out-Null

Copy-Item "$W\RingerHider\app\src\main\java\com\ringerhider\*.java" "$B\src\com\ringerhider\" -Force
Copy-Item "$W\RingerHider\app\src\main\res" "$B\res" -Recurse -Force
Copy-Item "$W\RingerHider\app\src\main\assets" "$B\assets" -Recurse -Force
$man = Get-Content "$W\RingerHider\app\src\main\AndroidManifest.xml" -Raw -Encoding UTF8
$man = $man -replace '<manifest ', '<manifest package="com.ringerhider" '
Set-Content -Path "$B\AndroidManifest.xml" -Value $man -Encoding UTF8

Write-Host "== 1. javac =="
$srcFiles = (Get-ChildItem "$B\src\com\ringerhider" -Filter "*.java").FullName
& "$T\jdk-21.0.13.1+2\bin\javac.exe" -source 1.8 -target 1.8 -encoding UTF-8 -classpath "$AJ;$XP" -d "$B\out\classes" $srcFiles 2>&1 | Out-File "$B\javac_err.txt" -Encoding utf8
if ($LASTEXITCODE -ne 0 -or -not (Test-Path "$B\out\classes\com\ringerhider\MainHook.class")) {
    Write-Host "== javac failed =="
    Get-Content "$B\javac_err.txt" | Select-Object -First 15
    throw "javac failed"
}

# CRITICAL: must feed ALL class files (incl. anonymous inner classes MainHook$N.class) to d8.
# Earlier builds passed only MainHook.class -> module crashed with NoClassDefFoundError at load.
Write-Host "== 2. jar all classes + d8 =="
& "$T\jdk-21.0.13.1+2\bin\jar.exe" -cf "$B\out\classes.jar" -C "$B\out\classes" .
& "$BT\d8.bat" --release --min-api 26 --lib $AJ --classpath $XP --output "$B\out\dex" "$B\out\classes.jar" 2>&1 | Out-Null
if (-not (Test-Path "$B\out\dex\classes.dex")) { throw "d8 failed" }
$innerCount = (Get-ChildItem "$B\out\classes\com\ringerhider" -Filter "MainHook`$*.class").Count
Write-Host ("   classes.dex OK ({0:N0} bytes, inner classes: {1})" -f (Get-Item "$B\out\dex\classes.dex").Length, $innerCount)

Write-Host "== 3. aapt2 =="
& "$BT\aapt2.exe" compile --dir "$B\res" -o "$B\out\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }
& "$BT\aapt2.exe" link -o "$B\out\unsigned.apk" -I $AJ --manifest "$B\AndroidManifest.xml" -R "$B\out\res.zip" -A "$B\assets" --min-sdk-version 26 --target-sdk-version 35 --version-code 73 --version-name 3.16.0 --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "== 4. inject classes.dex =="
@'
import zipfile, sys
src, dst, dex = sys.argv[1], sys.argv[2], sys.argv[3]
zin = zipfile.ZipFile(src)
zout = zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED)
for item in zin.infolist():
    zout.writestr(item, zin.read(item.filename))
zout.write(dex, "classes.dex")
zout.close()
print("   classes.dex injected")
'@ | Set-Content -Path "$B\add_dex.py" -Encoding ASCII
python "$B\add_dex.py" "$B\out\unsigned.apk" "$B\out\with-dex.apk" "$B\out\dex\classes.dex"

Write-Host "== 5. zipalign =="
& "$BT\zipalign.exe" -f -p 4 "$B\out\with-dex.apk" "$B\out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "== 6. sign =="
if (-not (Test-Path "$T\sign.keystore")) {
    & "$T\jdk-21.0.13.1+2\bin\keytool.exe" -genkeypair -keystore "$T\sign.keystore" -storepass ringer123 -keypass ringer123 -alias ringerhider -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=RingerHider,O=Local,C=CN" 2>&1 | Out-Null
}
& "$BT\apksigner.bat" sign --ks "$T\sign.keystore" --ks-pass pass:ringer123 --key-pass pass:ringer123 --out "$B\out\RingerHider-v3.16.0.apk" "$B\out\aligned.apk" 2>&1 | Out-Null
if (-not (Test-Path "$B\out\RingerHider-v3.16.0.apk")) { throw "apksigner failed" }

Copy-Item "$B\out\RingerHider-v3.16.0.apk" "$W\RingerHider-v3.16.0.apk" -Force
Write-Host ("DONE -> " + (Join-Path $W "RingerHider-v3.16.0.apk") + " ({0:N0} bytes)" -f (Get-Item "$W\RingerHider-v3.16.0.apk").Length)



