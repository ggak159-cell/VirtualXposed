#!/usr/bin/env bash
set -euo pipefail

HOST_PKG="${HOST_PKG:-io.virtualapp}"
HOST_APK="${1:-app/build/outputs/apk/debug/app-debug.apk}"
TARGET_APK="${2:-}"
TARGET_PKG="${3:-}"
LOG_DIR="${LOG_DIR:-./va_validation_logs_$(date +%Y%m%d_%H%M%S)}"

mkdir -p "$LOG_DIR"

echo "[1/7] Checking connected ADB devices..."
adb wait-for-device
DEVICE_API="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
DEVICE_ABI="$(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
PAGE_SIZE="$(adb shell getconf PAGESIZE 2>/dev/null | tr -d '\r' || echo unknown)"
echo "Device SDK=$DEVICE_API ABI=$DEVICE_ABI PageSize=$PAGE_SIZE" | tee "$LOG_DIR/device_info.txt"

if [ ! -f "$HOST_APK" ]; then
  echo "Host APK not found at $HOST_APK. Build first with ./gradlew :app:assembleDebug" >&2
  exit 1
fi

echo "[2/7] Installing VirtualXposed host APK: $HOST_APK"
adb install -r -t "$HOST_APK" | tee "$LOG_DIR/install_host.txt"

if [ -n "$TARGET_APK" ] && [ -f "$TARGET_APK" ]; then
  echo "[3/7] Installing target test APK on host for outside-clone/install validation: $TARGET_APK"
  adb install -r -t "$TARGET_APK" | tee "$LOG_DIR/install_target.txt"
else
  echo "[3/7] No TARGET_APK passed; testing host + manually cloned/internal APK workflow."
fi

echo "[4/7] Granting runtime storage / notification permissions where supported..."
adb shell pm grant "$HOST_PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true
adb shell appops set "$HOST_PKG" MANAGE_EXTERNAL_STORAGE allow 2>/dev/null || true
adb shell appops set "$HOST_PKG" REQUEST_INSTALL_PACKAGES allow 2>/dev/null || true

echo "[5/7] Clearing logcat and launching VirtualXposed home..."
adb logcat -c
adb shell am force-stop "$HOST_PKG"
adb shell am start -W -n "$HOST_PKG/io.virtualapp.home.HomeActivity" | tee "$LOG_DIR/launch_host.txt"
sleep 3

echo "[6/7] Waiting for interactive cloning/launching (pass TARGET_PKG or trigger in UI)..."
if [ -n "$TARGET_PKG" ]; then
  echo "Attempting virtual launch via LoadingActivity / shortcut or monkey check for $TARGET_PKG"
  echo "Clone $TARGET_PKG inside VirtualXposed UI, launch it once, press Home, relaunch it, then press Enter."
else
  echo "Inside the emulator/device UI: clone a test APK, cold-launch it, return Home, and warm-relaunch it, then press Enter."
fi
if [ -t 0 ]; then
  read -r _
else
  sleep 10
fi

echo "[7/7] Collecting logs and crash artifacts into $LOG_DIR..."
adb logcat -d -v time > "$LOG_DIR/logcat_full.txt"
grep -E "VA-Diagnostics|VA_CRASH|ActivityStack|HCallbackStub|VClientImpl|SandXposed|NativeEngine|ArtHookBackendRegistry|SubsystemState|LoadingActivity|VActivityManagerService|VAppManagerService|PackageParserEx" \
  "$LOG_DIR/logcat_full.txt" > "$LOG_DIR/logcat_va_filtered.txt" || true

adb shell "run-as $HOST_PKG cat files/last_crash.log" > "$LOG_DIR/last_crash.log" 2>/dev/null || true
if [ ! -s "$LOG_DIR/last_crash.log" ]; then
  rm -f "$LOG_DIR/last_crash.log"
  echo "No host last_crash.log recorded."
else
  echo "WARNING: Crash trace captured in $LOG_DIR/last_crash.log" >&2
fi

echo "=== Recent VA Diagnostics ==="
tail -n 60 "$LOG_DIR/logcat_va_filtered.txt" || true
echo "Validation logs written to: $LOG_DIR"
