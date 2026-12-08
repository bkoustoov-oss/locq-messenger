@echo off
setlocal
set "SDK_ROOT=%LOCALAPPDATA%\Android\Sdk"
set "EMULATOR=%SDK_ROOT%\emulator\emulator.exe"
set "ADB=%SDK_ROOT%\platform-tools\adb.exe"
set "GRADLE=%LOCALAPPDATA%\LocQ\gradle\gradle-8.9\bin\gradle.bat"

cd /d "%~dp0android"
echo Building LocQ Android APK locally...
call "%GRADLE%" assembleDebug
if errorlevel 1 (
    echo Gradle build failed.
    exit /b 1
)

echo Launching Android Emulator (LocQ_Pixel_API34)...
start "" "%EMULATOR%" -avd LocQ_Pixel_API34 -no-snapshot-load
echo Waiting for device to boot...
"%ADB%" wait-for-device
:bootloop
for /f "delims=" %%i in ('"%ADB%" shell getprop sys.boot_completed 2^>nul') do set BOOTED=%%i
if not "%BOOTED%"=="1" (
    timeout /t 2 /nobreak >nul
    goto bootloop
)

echo Installing and launching LocQ Messenger...
"%ADB%" install -r app\build\outputs\apk\debug\app-debug.apk
"%ADB%" shell am start -n com.locq.messenger/.MainActivity
echo LocQ Messenger launched on Emulator!
