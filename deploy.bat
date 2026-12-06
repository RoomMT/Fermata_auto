@echo off
REM === Deploy Fermata Auto (Optimization) ===
REM Run this script when the Galaxy S8 is connected via USB

echo === Checking ADB connection ===
adb devices
echo.

echo === Installing Fermata Auto APK ===
adb install -r "D:\For Car\For Auto\Fermata\Femata_HB\Fermata_auto\fermata\build\outputs\apk_from_bundle\autoRelease\fermata-2.0.0-auto-release-universal.apk"
if %ERRORLEVEL% NEQ 0 (
    echo ERROR: Install failed! Check USB connection.
    pause
    exit /b 1
)
echo.

echo === Force AOT speed compilation ===
adb shell "cmd package compile -m speed -f me.aap.fermata.auto.mazda.hb"
echo.

echo === Verify compilation status ===
adb shell "dumpsys package me.aap.fermata.auto.mazda.hb | grep -A 2 -i arm64:"
echo.

echo === Force stop Fermata Auto to apply changes ===
adb shell "am force-stop me.aap.fermata.auto.mazda.hb"
echo.

echo === Done! Fermata auto deployed successfully ===

pause
