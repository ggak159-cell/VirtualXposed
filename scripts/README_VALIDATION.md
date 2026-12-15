# Android 12-16 Local Emulator & Runtime Validation Guide

Because hardware acceleration (`/dev/kvm`), emulator binaries, and outbound network downloads are unavailable in the cloud build container, live runtime validation of cloned apps must be executed locally on a developer workstation with Android SDK + KVM/HVF enabled.

## 1. Reproducible Android 12-16 Emulator Setup

```bash
# Install Android 12 (31), 13 (33), 14 (34), 15 (35), and 16 (36) images + emulator
sdkmanager --install \
  "emulator" \
  "platform-tools" \
  "system-images;android-31;google_apis;x86_64" \
  "system-images;android-33;google_apis;x86_64" \
  "system-images;android-34;google_apis;x86_64" \
  "system-images;android-35;google_apis_ps16k;x86_64" \
  "system-images;android-36;google_apis_ps16k;x86_64"

# Example: create Android 15 (16 KB page size) and Android 16 (16 KB page size) AVDs
avdmanager create avd -n vx_api35_16k -k "system-images;android-35;google_apis_ps16k;x86_64" -d pixel_7
avdmanager create avd -n vx_api36_16k -k "system-images;android-36;google_apis_ps16k;x86_64" -d pixel_7

# Boot target AVD
$ANDROID_SDK_ROOT/emulator/emulator -avd vx_api36_16k -no-snapshot-load
```

For ARM64 hosts or physical devices, replace `x86_64` with `arm64-v8a`.

## 2. Automated Build, Install & Log Capture

```bash
# 1. Build host APK cleanly
./gradlew :app:assembleDebug

# 2. Run interactive/automated ADB validation + diagnostic log collection
chmod +x scripts/validate_android_15_16.sh
./scripts/validate_android_15_16.sh app/build/outputs/apk/debug/app-debug.apk /path/to/test_app.apk com.example.testapp
```

Expected healthy log signals on Android 12-16:
- `SubsystemState` shows `VIRTUAL_APP_MANAGER=INITIALIZED`, `PACKAGE_PARSER=INITIALIZED`, `VIRTUAL_PROCESS_MANAGER=INITIALIZED`, `ACTIVITY_LAUNCH=INITIALIZED`, `CLASS_LOADER=INITIALIZED`.
- `SandXposed` / `ArtHookBackendRegistry` reports `XPOSED_FRAMEWORK=DISABLED_UNSUPPORTED` on API 30-36 (does **not** fake SandHook 4.1.7 success, and does **not** abort standard cloned app launch).
- `NativeEngine` enables `libva++.so` IO redirection (`enableIORedirect`) and cleanly marks `NATIVE_ENGINE=DEGRADED` if `nativeLaunchEngine` ArtMethod offset scan is skipped on API 30+.
- No unhandled exceptions in `VA_CRASH` or `last_crash.log`.

## 3. Test APK Matrix

| Matrix Case | Target App Characteristics | Launch Scenarios | Expected Runtime Outcome |
|---|---|---|---|
| **M1: Pure Java Single Activity** | No custom `Application`, 1 launcher `Activity`, targetSdk 28-35 | Clone APK -> Cold launch -> Back -> Warm relaunch -> Force-stop -> Relaunch | Launches actual launcher `Activity`; warm relaunch brings task to front (`movedToFront`). |
| **M2: Material / Jetpack Multi-Activity** | `AppCompatActivity` / AndroidX Startup, resources, multiple screens | Cold launch -> Navigate to secondary `Activity` -> Rotate -> Home -> Relaunch | Secondary activity resolves via `VirtualCore.resolveActivityInfo`, preserves theme & `ClassLoader`. |
| **M3: Custom `Application` + `ContentProvider`** | Explicit `<application android:name="...">` + `<provider android:authorities="...">` | Cold launch -> Verify provider authority & `Application.onCreate()` execution | `VClientImpl.createInitialApplication()` + `installContentProviders()` bind virtual app before Activity. |
| **M4: Multi-Launcher `Activity`** | 2+ `<intent-filter>` entries with `MAIN` + `LAUNCHER`/`INFO` | Tap app icon in VirtualXposed home -> Choose non-default launcher item | `LoadingActivity.launch()` displays chooser dialog and starts chosen component directly. |
| **M5: Native JNI `.so` App (`arm64-v8a` / `x86_64`)** | Bundled `lib/*.so` native library, 16 KB page alignment on API 35/36 | Clone -> Cold launch -> Exercise JNI call | `NativeLibraryHelperCompat` copies matching ABI `.so`; `PathClassLoader` sets `librarySearchPath`. |
| **M6: Multi-Process Virtual App** | Service or second `Activity` running in `:remote` process | Cold launch main -> Trigger `:remote` service/activity | `VActivityManagerService` allocates separate `:pN` stub process, keeps distinct `vpid` & shared `vuid`. |
| **M7: Xposed Module + Target App** | Active Xposed module (`xposedmodule=true`) + target app | API <= 29 vs API 31-36 | **API <= 29**: `SandHookBackend` initializes and runs hooks. **API 31-36**: Xposed cleanly disabled/skipped; target app still opens without crashing. |
