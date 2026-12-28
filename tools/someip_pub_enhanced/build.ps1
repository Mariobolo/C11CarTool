#requires -Version 5.1
<#
.SYNOPSIS
  Cross-builds someip_pub_enhanced (aarch64-linux-android28) against the original
  libsomeip.leapmotor.so using the Android NDK clang++ driver.

.DESCRIPTION
  Offline only: no device, no adb, no vehicle, no changes to C11Suite or pubinit.
  Output: bin\arm64-v8a\someip_pub_enhanced plus text evidence files:
    someip_pub_enhanced.dynamic.txt   (llvm-readelf -d : NEEDED/SONAME/RUNPATH/...)
    someip_pub_enhanced.symbols.txt   (llvm-nm -D     : vendor symbols imported)
    someip_pub_enhanced.relocs.txt    (llvm-readelf -r : JUMP_SLOT bindings to libsomeip)
    build-info.txt                    (toolchain, command, hash)

  By default libc++ is linked statically (-static-libstdc++) so the helper does
  not need /dev/leaplibs/libc++_shared.so. Pass -SharedLibcxx to build the
  alternative that NEEDs libc++_shared.so (the pubinit-style deployment).

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File .\build.ps1
  powershell -ExecutionPolicy Bypass -File .\build.ps1 -SharedLibcxx
  powershell -ExecutionPolicy Bypass -File .\build.ps1 -CheckOnly   # only re-run static checks
#>
param(
    [string]$Ndk = 'C:\Users\Mario\AppData\Local\Android\Sdk\ndk\23.2.8568313',
    [string]$JniLibs = 'D:\Stu\Android\03_逆向分析\projects\dds_location_bridge\android_app\app\src\main\jniLibs\arm64-v8a',
    [string]$OutDir = (Join-Path $PSScriptRoot 'bin\arm64-v8a'),
    [switch]$SharedLibcxx,
    [switch]$CheckOnly,
    [switch]$Clean
)

$ErrorActionPreference = 'Stop'

$bin = Join-Path $Ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin'
$clangxx = Join-Path $bin 'clang++.exe'
$readelf = Join-Path $bin 'llvm-readelf.exe'
$nm = Join-Path $bin 'llvm-nm.exe'
$objdump = Join-Path $bin 'llvm-objdump.exe'
$srcDir = Join-Path $PSScriptRoot 'src'
$src = Join-Path $srcDir 'someip_pub_enhanced.cpp'
$lib = Join-Path $JniLibs 'libsomeip.leapmotor.so'
$out = Join-Path $OutDir 'someip_pub_enhanced'

foreach ($p in @($clangxx, $readelf, $nm, $objdump, $src, $lib)) {
    if (-not (Test-Path -LiteralPath $p)) { throw "missing required path: $p" }
}
if ($Clean -and (Test-Path -LiteralPath $OutDir)) {
    Get-ChildItem -LiteralPath $OutDir -File | Remove-Item -Force
}
if (-not (Test-Path -LiteralPath $OutDir)) { New-Item -ItemType Directory -Path $OutDir -Force | Out-Null }

# Expected inputs (same values the binary checks at runtime).
$libHash = (Get-FileHash -LiteralPath $lib -Algorithm SHA256).Hash
$libSize = (Get-Item -LiteralPath $lib).Length

if (-not $CheckOnly) {
    $cargs = @(
        '--target=aarch64-linux-android28',
        '-std=c++17', '-O2', '-fPIE', '-pie',
        '-fstack-protector-strong', '-D_FORTIFY_SOURCE=2',
        '-Wall', '-Wextra', '-Wpedantic', '-Wshadow', '-Wconversion',
        '-Wl,-z,relro', '-Wl,-z,now', '-Wl,-z,noexecstack',
        '-Wl,--gc-sections', '-Wl,--build-id=sha1',
        '-Wl,-rpath,$ORIGIN',
        "-Wl,-rpath-link,$JniLibs",
        "-I$srcDir",
        $src,
        $lib,
        '-fuse-ld=lld'
    )
    if (-not $SharedLibcxx) { $cargs += '-static-libstdc++' }
    $cargs += @('-o', $out)

    Write-Host "== building someip_pub_enhanced (aarch64-linux-android28, static_libcxx=$(-not $SharedLibcxx)) =="
    Write-Host "clang++: $clangxx"
    & $clangxx @cargs
    if ($LASTEXITCODE -ne 0) { throw "clang++ failed with exit code $LASTEXITCODE" }
}

if (-not (Test-Path -LiteralPath $out)) { throw "output binary missing: $out" }

# ---- static evidence -------------------------------------------------------
$dynTxt = Join-Path $OutDir 'someip_pub_enhanced.dynamic.txt'
$symTxt = Join-Path $OutDir 'someip_pub_enhanced.symbols.txt'
$relTxt = Join-Path $OutDir 'someip_pub_enhanced.relocs.txt'
$infoTxt = Join-Path $OutDir 'build-info.txt'

& $readelf -h -d -l $out | Out-File -LiteralPath $dynTxt -Encoding utf8
& $nm -D --defined-only $out | Out-File -LiteralPath $symTxt -Encoding utf8
'--- undefined (imported) dynamic symbols ---' | Out-File -LiteralPath $symTxt -Append -Encoding utf8
& $nm -D --undefined-only $out | Out-File -LiteralPath $symTxt -Append -Encoding utf8
& $readelf -r $out | Out-File -LiteralPath $relTxt -Encoding utf8

$dyn = & $readelf -d $out | Out-String
$imp = & $nm -D --undefined-only $out | Out-String
$required = @(
    '_ZN15leap_someip_pubC1Ev',
    '_ZN15leap_someip_pub4initEN9leapmotor11someip_infoE',
    '_ZN15leap_someip_pub9add_groupEt',
    '_ZN15leap_someip_pub9add_eventEt',
    '_ZN15leap_someip_pub21add_event_by_protocolEtN10vsomeip_v318reliability_type_eE',
    '_ZN15leap_someip_pub5startEv',
    '_ZN15leap_someip_pub6notifyEtPKhj',
    '_ZN15leap_someip_pub4stopEv'
)
$missing = @()
foreach ($s in $required) { if ($imp -notmatch [regex]::Escape($s)) { $missing += $s } }

$hasRpath = $dyn -match 'RUNPATH|RPATH' -and $dyn -match '\$ORIGIN'
$hasNeededSomeip = $dyn -match 'NEEDED.*libsomeip\.leapmotor\.so'
$hasTextRel = $dyn -match 'TEXTREL'

$info = @()
$info += "built_utc      : $((Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ'))"
$info += "host           : $([System.Environment]::OSVersion.VersionString)"
$info += "toolchain      : $(& $clangxx --version | Select-Object -First 1)"
$info += "target         : aarch64-linux-android28"
$info += "source         : $src"
$info += "vendor_lib     : $lib"
$info += "vendor_lib_size: $libSize"
$info += "vendor_lib_sha : $libHash"
$info += "static_libcxx : $(-not $SharedLibcxx)"
$info += "binary         : $out"
$info += "binary_size    : $((Get-Item -LiteralPath $out).Length)"
$info += "binary_sha256  : $((Get-FileHash -LiteralPath $out -Algorithm SHA256).Hash)"
$info += "needed_someip  : $hasNeededSomeip"
$info += "runpath_origin : $hasRpath"
$info += "textrel        : $hasTextRel"
$info += "vendor_symbols_imported: $($required.Count - $missing.Count)/$($required.Count)"
foreach ($s in $required) { $info += "  $(if ($imp -match [regex]::Escape($s)) { 'U' } else { 'MISSING' }) $s" }
$info | Out-File -LiteralPath $infoTxt -Encoding utf8

Write-Host ""
Write-Host "== static checks =="
Write-Host "  NEEDED libsomeip.leapmotor.so : $hasNeededSomeip"
Write-Host "  RUNPATH/RPATH contains ORIGIN : $hasRpath"
Write-Host "  vendor C++ symbols imported   : $($required.Count - $missing.Count)/$($required.Count)"
Write-Host "  TEXTREL                       : $hasTextRel"
Write-Host "  binary size                   : $((Get-Item -LiteralPath $out).Length) bytes"
Write-Host "  binary sha256                 : $((Get-FileHash -LiteralPath $out -Algorithm SHA256).Hash)"
Write-Host ""
Write-Host "-- llvm-readelf -d --"
& $readelf -d $out | Select-String 'NEEDED|SONAME|RUNPATH|RPATH|FLAGS|RELRO' | ForEach-Object { $_.Line }
Write-Host ""
if ($missing.Count -gt 0) { throw "vendor symbols missing from imports: $($missing -join ', ')" }
if (-not $hasNeededSomeip) { Write-Warning "binary does not declare NEEDED libsomeip.leapmotor.so" }
if ($hasTextRel) { Write-Warning "binary has DT_TEXTREL" }
Write-Host "BUILD OK: $out"
Write-Host "evidence: $dynTxt | $symTxt | $relTxt | $infoTxt"
