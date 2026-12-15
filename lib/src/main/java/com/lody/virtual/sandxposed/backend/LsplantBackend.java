package com.lody.virtual.sandxposed.backend;

import android.content.Context;
import android.util.Log;

import com.swift.sandhook.SandHookConfig;
import com.swift.sandhook.xposedcompat.XposedCompat;

import java.io.File;

/**
 * Active LSPlant (LSPosed/LSPlant, LGPL-3.0) ART hooking backend for Android 11 - 16 (API 30 - 36).
 * <p>
 * Strict initialization guarantees:
 * <ul>
 *   <li>API 30 - 35: Succeeds only when {@code libvx_lsplant.so} loads, {@code lsplant::Init}
 *       resolves ART symbols cleanly, and {@code XposedBridge} native hooks attach.</li>
 *   <li>API 36 (Android 16): Additionally requires an end-to-end ART hook/backup/unhook
 *       compatibility verification pass before reporting {@link InitOutcome#INITIALIZED}.</li>
 *   <li>Never claims initialization merely because {@code System.loadLibrary("vx_lsplant")} succeeded.</li>
 * </ul>
 */
public final class LsplantBackend implements ArtHookBackend {

    private static final String TAG = "LsplantBackend";
    public static final String ID = "lsplant";
    public static final int MIN_SDK = 30;
    public static final int MAX_SDK = 36;

    interface NativeRuntime {
        boolean ensureLoaded();

        boolean isLibraryLoaded();

        String getLoadError();

        boolean initialize(int expectedSdkInt);

        boolean isInitialized();

        String getLastError();

        String getRuntimeAbi();
    }

    interface CompatibilityProbe {
        boolean verify();
    }

    private static final NativeRuntime DEFAULT_NATIVE_RUNTIME = new NativeRuntime() {
        @Override
        public boolean ensureLoaded() {
            return LsplantNative.ensureLoaded();
        }

        @Override
        public boolean isLibraryLoaded() {
            return LsplantNative.isLibraryLoaded();
        }

        @Override
        public String getLoadError() {
            return LsplantNative.getLoadError();
        }

        @Override
        public boolean initialize(int expectedSdkInt) {
            return LsplantNative.initialize(expectedSdkInt);
        }

        @Override
        public boolean isInitialized() {
            return LsplantNative.isInitialized();
        }

        @Override
        public String getLastError() {
            return LsplantNative.getLastError();
        }

        @Override
        public String getRuntimeAbi() {
            return LsplantNative.getRuntimeAbi();
        }
    };

    private final NativeRuntime mNativeRuntime;
    private final LsplantXposedBridge mBridge;
    private final CompatibilityProbe mApi36CompatibilityProbe;

    private volatile boolean mInitialized = false;
    private volatile boolean mApi36Verified = false;
    private volatile String mLastStatusDetail = "Not initialized";

    public LsplantBackend() {
        this(DEFAULT_NATIVE_RUNTIME,
                LsplantXposedBridge.getInstance(),
                LsplantXposedBridge.getInstance()::verifyRuntimeCompatibility);
    }

    LsplantBackend(NativeRuntime nativeRuntime,
                   LsplantXposedBridge bridge,
                   CompatibilityProbe api36CompatibilityProbe) {
        mNativeRuntime = nativeRuntime != null ? nativeRuntime : DEFAULT_NATIVE_RUNTIME;
        mBridge = bridge != null ? bridge : LsplantXposedBridge.getInstance();
        mApi36CompatibilityProbe = api36CompatibilityProbe != null
                ? api36CompatibilityProbe
                : mBridge::verifyRuntimeCompatibility;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getDisplayName() {
        return "LSPlant ART Hook Engine (API " + MIN_SDK + "-" + MAX_SDK + ")";
    }

    @Override
    public String getLicense() {
        return "LGPL-3.0 (LSPosed/LSPlant) + Apache-2.0 (Dobby, DexBuilder) + MIT (xDL)";
    }

    @Override
    public int getMinSdk() {
        return MIN_SDK;
    }

    @Override
    public int getMaxSdk() {
        return MAX_SDK;
    }

    @Override
    public boolean supportsApiLevel(int sdkInt) {
        return sdkInt >= MIN_SDK && sdkInt <= MAX_SDK;
    }

    @Override
    public boolean isBackendAvailable() {
        return mNativeRuntime.ensureLoaded();
    }

    public boolean isApi36Verified() {
        return mApi36Verified;
    }

    public String getLastStatusDetail() {
        return mLastStatusDetail;
    }

    @Override
    public BackendInitResult initialize(int sdkInt) {
        mInitialized = false;
        mApi36Verified = false;
        SandHookConfig.SDK_INT = sdkInt;
        SandHookConfig.compiler = false;

        if (sdkInt < MIN_SDK) {
            mLastStatusDetail = "LSPlant backend targets API " + MIN_SDK + "-" + MAX_SDK
                    + "; API " + sdkInt + " is handled by SandHook.";
            return BackendInitResult.unsupported(mLastStatusDetail);
        }
        if (sdkInt > MAX_SDK) {
            mLastStatusDetail = "LSPlant ART compatibility has not been verified above API " + MAX_SDK
                    + "; refusing API " + sdkInt + " without silent bypass.";
            return BackendInitResult.unsupported(mLastStatusDetail);
        }

        if (!mNativeRuntime.ensureLoaded() || !mNativeRuntime.isLibraryLoaded()) {
            String loadErr = mNativeRuntime.getLoadError();
            mLastStatusDetail = "lib" + LsplantNative.NATIVE_LIB_NAME + ".so unavailable on API " + sdkInt
                    + (loadErr != null ? (" (" + loadErr + ")") : "");
            return BackendInitResult.nativeNotBundled(mLastStatusDetail);
        }

        boolean nativeInitOk = false;
        Throwable initError = null;
        try {
            nativeInitOk = mNativeRuntime.initialize(sdkInt) && mNativeRuntime.isInitialized();
        } catch (Throwable t) {
            initError = t;
            nativeInitOk = false;
        }

        if (!nativeInitOk) {
            String nativeErr = mNativeRuntime.getLastError();
            mLastStatusDetail = "lsplant::Init failed on API " + sdkInt
                    + " (" + mNativeRuntime.getRuntimeAbi() + ")"
                    + (nativeErr != null ? (": " + nativeErr) : "");
            if (sdkInt == 36) {
                return BackendInitResult.unsupported(
                        "Android 16 (API 36) ART symbols incompatible with lsplant::Init: " + mLastStatusDetail);
            }
            return BackendInitResult.failed(mLastStatusDetail, initError);
        }

        if (!mBridge.installXposedBridgeHooks()) {
            mLastStatusDetail = "lsplant::Init succeeded on API " + sdkInt
                    + ", but hooking XposedBridge entry points failed: " + mNativeRuntime.getLastError();
            mBridge.uninstallXposedBridgeHooks();
            if (sdkInt == 36) {
                return BackendInitResult.unsupported(
                        "Android 16 (API 36) failed XposedBridge hook attachment: " + mLastStatusDetail);
            }
            return BackendInitResult.failed(mLastStatusDetail, null);
        }

        if (sdkInt == 36) {
            boolean verified = false;
            try {
                verified = mApi36CompatibilityProbe.verify();
            } catch (Throwable t) {
                Log.w(TAG, "API 36 ART verification probe threw: " + t.getMessage(), t);
                verified = false;
            }
            if (!verified) {
                mBridge.uninstallXposedBridgeHooks();
                mApi36Verified = false;
                mInitialized = false;
                mLastStatusDetail = "Android 16 (API 36) ART runtime compatibility verification failed "
                        + "after lsplant::Init; Xposed hooking disabled safely.";
                return BackendInitResult.unsupported(mLastStatusDetail);
            }
            mApi36Verified = true;
        }

        mInitialized = true;
        mLastStatusDetail = "LSPlant ART hook engine initialized on API " + sdkInt
                + " (" + mNativeRuntime.getRuntimeAbi() + ")"
                + (sdkInt == 36 ? " [API 36 ART compatibility verified]" : "");
        return BackendInitResult.initialized(mLastStatusDetail);
    }

    @Override
    public boolean canUsePendingHooks() {
        return false;
    }

    @Override
    public boolean disableVmInline() {
        // LSPlant handles method deoptimization and JIT inline protection internally via ART hooks;
        // SandHook.disableVMInline() must not be called on API 30+.
        return mInitialized;
    }

    @Override
    public void configureEnvironment(Context context, String packageName, String processName) {
        XposedCompat.context = context;
        XposedCompat.packageName = packageName;
        XposedCompat.processName = processName;
        XposedCompat.isFirstApplication = true;
        XposedCompat.useInternalStub = false;
        if (context != null) {
            try {
                File cacheDir = context.getCacheDir();
                if (cacheDir != null) {
                    XposedCompat.cacheDir = cacheDir;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public boolean loadXposedModule(String apkPath, String odexDir, String libPath, ClassLoader bridgeClassLoader) {
        if (!mInitialized) {
            return false;
        }
        XposedCompat.loadModule(apkPath, odexDir, libPath, bridgeClassLoader);
        return true;
    }

    @Override
    public ClassLoader createXposedClassLoader(ClassLoader hostClassLoader, ClassLoader parentClassLoader) {
        ClassLoader cl = XposedCompat.getSandHookXposedClassLoader(hostClassLoader, parentClassLoader);
        XposedCompat.classLoader = cl;
        return cl;
    }

    @Override
    public void dispatchModuleInitCallbacks() throws Throwable {
        if (!mInitialized) {
            return;
        }
        XposedCompat.callXposedModuleInit();
    }
}
