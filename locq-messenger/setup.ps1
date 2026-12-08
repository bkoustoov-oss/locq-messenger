<#
.SYNOPSIS
    LocQ Messenger - Windows Dependency Installer & Updater
.DESCRIPTION
    Idempotently installs or updates all dependencies required to build, test,
    and run LocQ Messenger on Windows (Erlang/OTP, Rebar3, Git, and optional
    Bluetooth diagnostics), then compiles the project and runs EUnit tests.
.PARAMETER Update
    Checks for and installs newer versions of dependencies.
.PARAMETER SkipBuild
    Only installs/updates dependencies without compiling or running tests.
.EXAMPLE
    .\setup.ps1
    .\setup.ps1 -Update
#>
[CmdletBinding()]
param(
    [switch]$Update,
    [switch]$SkipBuild,
    [switch]$WithAndroid
)

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$LocalBin  = Join-Path $env:LOCALAPPDATA "LocQ\bin"
$LocalErl  = Join-Path $env:LOCALAPPDATA "LocQ\erlang"

function Write-Step($msg)  { Write-Host "`n==> $msg" -ForegroundColor Cyan }
function Write-Ok($msg)    { Write-Host "    [OK] $msg" -ForegroundColor Green }
function Write-Warn($msg)  { Write-Host "    [WARN] $msg" -ForegroundColor Yellow }
function Write-Fail($msg)  { Write-Host "    [ERROR] $msg" -ForegroundColor Red }

function Refresh-SessionPath {
    $machinePath = [Environment]::GetEnvironmentVariable("Path", "Machine")
    $userPath    = [Environment]::GetEnvironmentVariable("Path", "User")
    $combined    = @($machinePath, $userPath, $LocalBin) | Where-Object { $_ }
    $env:Path    = ($combined -join ";")

    # Probe standard Erlang/OTP install directories
    $erlRoots = @(
        $LocalErl,
        "C:\Program Files\Erlang OTP",
        "C:\Program Files (x86)\Erlang OTP",
        (Join-Path $env:LOCALAPPDATA "Programs\Erlang OTP")
    )
    # Also match versioned erl-* directories
    foreach ($base in @("C:\Program Files", "C:\Program Files (x86)")) {
        if (Test-Path $base) {
            Get-ChildItem -Path $base -Directory -Filter "erl*" -ErrorAction SilentlyContinue | ForEach-Object {
                $erlRoots += $_.FullName
            }
        }
    }
    foreach ($root in $erlRoots) {
        $bin = Join-Path $root "bin"
        if ((Test-Path (Join-Path $bin "erl.exe")) -and ($env:Path -notlike "*$bin*")) {
            $env:Path = "$bin;$env:Path"
            Ensure-UserPath $bin
        }
    }
}

function Ensure-UserPath($dir) {
    if (-not (Test-Path $dir)) { return }
    $userPath = [Environment]::GetEnvironmentVariable("Path", "User")
    if (-not $userPath) { $userPath = "" }
    $parts = $userPath -split ";" | Where-Object { $_ -ne "" }
    if ($parts -notcontains $dir) {
        $newPath = ($parts + $dir) -join ";"
        [Environment]::SetEnvironmentVariable("Path", $newPath, "User")
        Write-Ok "Added '$dir' to User PATH"
    }
}

function Test-Cmd($name) {
    return [bool](Get-Command $name -ErrorAction SilentlyContinue)
}

function Get-LatestErlangTag {
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    $req = [System.Net.HttpWebRequest]::Create("https://github.com/erlang/otp/releases/latest")
    $req.AllowAutoRedirect = $false
    $req.UserAgent = "LocQ-Setup"
    $resp = $req.GetResponse()
    $loc = $resp.Headers["Location"]
    $resp.Close()
    if ($loc -match "tag/(OTP-[0-9\.]+)$") {
        return $Matches[1]
    }
    throw "Could not resolve latest Erlang/OTP release tag from '$loc'."
}

function Install-ErlangPortable {
    Write-Step "Installing Erlang/OTP (portable, no UAC required)..."
    $tag = Get-LatestErlangTag
    $ver = $tag -replace "^OTP-", ""
    $zipName = "otp_win64_$ver.zip"
    $url = "https://github.com/erlang/otp/releases/download/$tag/$zipName"
    $zipPath = Join-Path $env:TEMP $zipName

    Write-Host "    Downloading $zipName ($tag)..."
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    Invoke-WebRequest -Uri $url -OutFile $zipPath

    if (Test-Path $LocalErl) {
        Remove-Item $LocalErl -Recurse -Force -ErrorAction SilentlyContinue
    }
    New-Item -ItemType Directory -Path $LocalErl -Force | Out-Null
    Write-Host "    Extracting to $LocalErl..."
    if (Get-Command "tar.exe" -ErrorAction SilentlyContinue) {
        & tar.exe -xf $zipPath -C $LocalErl
    } else {
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        [System.IO.Compression.ZipFile]::ExtractToDirectory($zipPath, $LocalErl)
    }
    Remove-Item $zipPath -Force -ErrorAction SilentlyContinue

    # If the zip extracted into a nested subfolder, flatten or locate bin\erl.exe
    if (-not (Test-Path (Join-Path $LocalErl "bin\erl.exe"))) {
        $nested = Get-ChildItem -Path $LocalErl -Directory | Where-Object { Test-Path (Join-Path $_.FullName "bin\erl.exe") } | Select-Object -First 1
        if ($nested) {
            Get-ChildItem -Path $nested.FullName | Move-Item -Destination $LocalErl -Force
            Remove-Item $nested.FullName -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
    Ensure-UserPath (Join-Path $LocalErl "bin")
}

function Ensure-Erlang {
    Write-Step "Checking Erlang/OTP..."
    Refresh-SessionPath

    $hasErl = (Test-Cmd "erl") -and (Test-Cmd "erlc") -and (Test-Cmd "escript")
    if ($hasErl -and -not $Update) {
        $ver = & erl -noshell -eval "io:format(\`"~s\`", [erlang:system_info(otp_release)]), halt()."
        Write-Ok "Erlang/OTP $ver already installed ($( (Get-Command erl).Source ))"
        return
    }

    if ($hasErl -and $Update) {
        Write-Host "    Updating Erlang/OTP..."
        Install-ErlangPortable
        Refresh-SessionPath
        $ver = & erl -noshell -eval "io:format(\`"~s\`", [erlang:system_info(otp_release)]), halt()."
        Write-Ok "Erlang/OTP $ver ready."
        return
    }

    # Primary: portable zero-UAC ZIP install; fallback: scoop -> choco -> winget
    $installed = $false
    try {
        Install-ErlangPortable
        $installed = $true
    } catch {
        Write-Warn "Portable ZIP install failed ($($_.Exception.Message)); trying package managers..."
    }
    if (-not $installed -and (Test-Cmd "scoop")) {
        & scoop install erlang
        if ($LASTEXITCODE -eq 0) { $installed = $true }
    }
    if (-not $installed -and (Test-Cmd "choco")) {
        & choco install erlang -y
        if ($LASTEXITCODE -eq 0) { $installed = $true }
    }
    if (-not $installed -and (Test-Cmd "winget")) {
        & winget install --id Erlang.ErlangOTP -e --accept-source-agreements --accept-package-agreements
        if ($LASTEXITCODE -eq 0) { $installed = $true }
    }

    Refresh-SessionPath
    if (-not ((Test-Cmd "erl") -and (Test-Cmd "erlc") -and (Test-Cmd "escript"))) {
        throw "Erlang/OTP installation completed, but erl/erlc/escript were not found on PATH. Please restart your terminal."
    }
    $ver = & erl -noshell -eval "io:format(\`"~s\`", [erlang:system_info(otp_release)]), halt()."
    Write-Ok "Erlang/OTP $ver installed and verified."
}

function Ensure-Rebar3 {
    Write-Step "Checking Rebar3..."
    New-Item -ItemType Directory -Path $LocalBin -Force | Out-Null
    Ensure-UserPath $LocalBin
    Refresh-SessionPath

    $rebarEscript = Join-Path $LocalBin "rebar3"
    $rebarCmd     = Join-Path $LocalBin "rebar3.cmd"

    if ((Test-Cmd "rebar3") -and -not $Update) {
        Write-Ok "rebar3 already installed ($( (Get-Command rebar3).Source ))"
        return
    }

    Write-Host "    Downloading latest rebar3 escript..."
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    Invoke-WebRequest -Uri "https://s3.amazonaws.com/rebar3/rebar3" -OutFile $rebarEscript
    @"
@echo off
escript "%~dp0rebar3" %*
"@ | Set-Content -Path $rebarCmd -Encoding ASCII

    Refresh-SessionPath
    if (Test-Cmd "rebar3") {
        $rver = & rebar3 version 2>&1
        Write-Ok "rebar3 ready: $rver"
    } else {
        Write-Warn "rebar3 downloaded to $LocalBin, but could not be invoked yet."
    }
}

function Check-Bluetooth {
    Write-Step "Checking Windows Bluetooth adapter status..."
    try {
        $bt = Get-PnpDevice -Class Bluetooth -ErrorAction SilentlyContinue | Where-Object { $_.Status -eq "OK" }
        if ($bt) {
            Write-Ok "Active Bluetooth device(s) detected: $($bt.Count)"
        } else {
            Write-Warn "No active Bluetooth hardware detected (LocQ will use simulation fallback)."
        }
    } catch {
        Write-Warn "Could not query Bluetooth devices (LocQ will use simulation fallback)."
    }
}

function Build-And-Test {
    Write-Step "Compiling LocQ Messenger and running EUnit tests..."
    Push-Location $ScriptDir
    try {
        New-Item -ItemType Directory -Path "ebin" -Force | Out-Null
        if (Test-Path "native\locq_bt_win.cs") {
            Get-Process -Name "locq_bt_win" -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
            $csc = Get-ChildItem "C:\Windows\Microsoft.NET\Framework64\v4*\csc.exe" -ErrorAction SilentlyContinue | Select-Object -First 1
            if ($csc) {
                $fx = Split-Path $csc.FullName -Parent
                $wm = "C:\Windows\System32\WinMetadata"
                & $csc.FullName /nologo /optimize /out:"priv\locq_bt_win.exe" `
                    /r:"$fx\System.Runtime.dll" `
                    /r:"$fx\System.Runtime.InteropServices.WindowsRuntime.dll" `
                    /r:"$fx\System.Runtime.WindowsRuntime.dll" `
                    /r:"$wm\Windows.Devices.winmd" `
                    /r:"$wm\Windows.Foundation.winmd" `
                    /r:"$wm\Windows.Storage.winmd" `
                    "native\locq_bt_win.cs"
                if ($LASTEXITCODE -eq 0) { Write-Ok "Compiled native Windows Bluetooth port (priv\locq_bt_win.exe)." } else { throw "Failed to compile priv\locq_bt_win.exe" }
            } else {
                Write-Warn "csc.exe not found; skipping native Windows Bluetooth port."
            }
        }
        if (Test-Path "src\locq_bt.erl") {
            & erlc -o ebin +debug_info "src\locq_bt.erl"
            if ($LASTEXITCODE -ne 0) { throw "Compilation of src/locq_bt.erl failed." }
        }
        $srcFiles = Get-ChildItem -Path "src\*.erl" | Where-Object { $_.Name -ne "locq_bt.erl" } | ForEach-Object { $_.FullName }
        & erlc -o ebin -pa ebin +debug_info @srcFiles
        if ($LASTEXITCODE -ne 0) { throw "Compilation of src/*.erl failed." }
        Write-Ok "Compiled $($srcFiles.Count + 1) source modules."

        $eunitInc = & erl -noshell -eval "io:format(\`"~s\`", [code:lib_dir(eunit, include)]), halt()."
        $testFiles = Get-ChildItem -Path "test\*.erl" | ForEach-Object { $_.FullName }
        if ($testFiles.Count -gt 0) {
            & erlc -o ebin -I $eunitInc @testFiles
            if ($LASTEXITCODE -ne 0) { throw "Compilation of test/*.erl failed." }

        $mods = ($testFiles | ForEach-Object { [System.IO.Path]::GetFileNameWithoutExtension($_) }) -join ", "
        Write-Host "    Running EUnit suites: $mods"
        & erl -noshell -pa ebin -eval "case eunit:test([$mods], [verbose]) of ok -> halt(0); _ -> halt(1) end."
        if ($LASTEXITCODE -ne 0) { throw "One or more EUnit tests failed." }
        Write-Ok "All EUnit tests passed!"
        }
        & erl -noshell -pa ebin -eval "locq_integrity:sign_executables(), halt(0)."
        Write-Ok "Cryptographically signed BEAM modules & native binaries (Ed25519 + SHA-256)."
    } finally {
        Pop-Location
    }
}

function Ensure-AndroidToolchain {
    Write-Step "Checking Local Gradle & Android SDK/Emulator..."
    $jdkDir = (Get-ChildItem "C:\Program Files\Microsoft\jdk-*" -Directory -ErrorAction SilentlyContinue | Select-Object -First 1).FullName
    if ($jdkDir) {
        [Environment]::SetEnvironmentVariable("JAVA_HOME", $jdkDir, "User")
        $env:JAVA_HOME = $jdkDir
    }
    $gradleRoot = Join-Path $env:LOCALAPPDATA "LocQ\gradle"
    $gradleHome = Join-Path $gradleRoot "gradle-8.9"
    if (-not (Test-Path (Join-Path $gradleHome "bin\gradle.bat"))) {
        New-Item -ItemType Directory -Path $gradleRoot -Force | Out-Null
        $gZip = Join-Path $env:TEMP "gradle-8.9-bin.zip"
        Invoke-WebRequest -Uri "https://services.gradle.org/distributions/gradle-8.9-bin.zip" -OutFile $gZip
        & tar.exe -xf $gZip -C $gradleRoot
        Remove-Item $gZip -Force -ErrorAction SilentlyContinue
    }
    Ensure-UserPath (Join-Path $gradleHome "bin")

    $sdkRoot = Join-Path $env:LOCALAPPDATA "Android\Sdk"
    $sdkMgr = Join-Path $sdkRoot "cmdline-tools\latest\bin\sdkmanager.bat"
    if (-not (Test-Path $sdkMgr)) {
        $cZip = Join-Path $env:TEMP "cmdline-tools.zip"
        Invoke-WebRequest -Uri "https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip" -OutFile $cZip
        $tmp = Join-Path $env:TEMP "cmdline-extract"
        if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force }
        New-Item -ItemType Directory -Path $tmp -Force | Out-Null
        & tar.exe -xf $cZip -C $tmp
        New-Item -ItemType Directory -Path (Join-Path $sdkRoot "cmdline-tools") -Force | Out-Null
        Move-Item (Join-Path $tmp "cmdline-tools") (Join-Path $sdkRoot "cmdline-tools\latest")
        Remove-Item $cZip, $tmp -Recurse -Force -ErrorAction SilentlyContinue
    }
    [Environment]::SetEnvironmentVariable("ANDROID_HOME", $sdkRoot, "User")
    $env:ANDROID_HOME = $sdkRoot
    ("y`n" * 40) | & $sdkMgr "platform-tools" "platforms;android-34" "build-tools;34.0.0" "emulator" "system-images;android-34;google_apis;x86_64" | Out-Null
    $avdMgr = Join-Path $sdkRoot "cmdline-tools\latest\bin\avdmanager.bat"
    if ((& $avdMgr list avd) -notmatch "LocQ_Pixel_API34") {
        "no" | & $avdMgr create avd -n "LocQ_Pixel_API34" -k "system-images;android-34;google_apis;x86_64" --device "pixel_6" --force | Out-Null
    }
    Ensure-UserPath (Join-Path $sdkRoot "platform-tools")
    Ensure-UserPath (Join-Path $sdkRoot "emulator")
    $escapedSdk = $sdkRoot -replace "\\", "\\"
    "sdk.dir=$escapedSdk" | Set-Content -Path (Join-Path $ScriptDir "android\local.properties") -Encoding ASCII
    Write-Ok "Gradle 8.9, Android SDK 34, and AVD LocQ_Pixel_API34 ready."
}

# --- Main ---
Write-Host "=== LocQ Messenger Windows Setup ===" -ForegroundColor Magenta
Ensure-Erlang
Ensure-Rebar3
Check-Bluetooth
if ($WithAndroid) {
    Ensure-AndroidToolchain
}
if (-not $SkipBuild) {
    Build-And-Test
}
Write-Host "`nSetup complete! Start LocQ Messenger web UI + node with:" -ForegroundColor Green
Write-Host "  erl -pa ebin -s locq_app start" -ForegroundColor White
Write-Host "  Then open http://localhost:8080 in your browser.`n" -ForegroundColor White
