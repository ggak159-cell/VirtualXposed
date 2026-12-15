package com.lody.virtual.sandxposed.backend;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import com.lody.virtual.helper.utils.OSUtils;
import com.swift.sandhook.HookLog;
import com.swift.sandhook.PendingHookHandler;
import com.swift.sandhook.SandHook;
import com.swift.sandhook.SandHookConfig;
import com.swift.sandhook.utils.ReflectionUtils;
import com.swift.sandhook.xposedcompat.XposedCompat;

import java.io.File;

import mirror.dalvik.system.VMRuntime;

import static com.swift.sandhook.xposedcompat.utils.DexMakerUtils.MD5;

/**
 * Legacy SandHook 4.1.7 + XposedCompat backend.
 * Verified only for Android 5.0 - 10 (API 21 - 29); refuses activation on API 30+
 * because opaque jmethodIDs and changed ART ArtMethod/JIT structures break SandHook offsets.
 */
public final class SandHookBackend implements ArtHookBackend {

    private static final String TAG = "SandHookBackend";
    public static final String ID = "sandhook-4.1.7";
    public static final int MIN_SDK = 21;
    public static final int MAX_SDK = 29;

    private volatile boolean mInitialized = false;

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getDisplayName() {
        return "SandHook 4.1.7 (Legacy ART <= API 29)";
    }

    @Override
    public String getLicense() {
        return "MIT / Apache-2.0 compatible (com.swift.sandhook)";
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
        return true;
    }

    @Override
    public BackendInitResult initialize(int sdkInt) {
        mInitialized = false;
        if (!supportsApiLevel(sdkInt)) {
            SandHookConfig.SDK_INT = sdkInt;
            SandHookConfig.compiler = false;
            return BackendInitResult.unsupported(
                    "SandHook 4.1.7 ART layout only verified for API " + MIN_SDK + "-" + MAX_SDK
                            + "; current API is " + sdkInt + ".");
        }
        try {
            if (sdkInt >= Build.VERSION_CODES.P) {
                ReflectionUtils.passApiCheck();
            }
            boolean debug = false;
            if (VMRuntime.getRuntime != null && VMRuntime.isJavaDebuggable != null) {
                Object runtime = VMRuntime.getRuntime.call();
                if (runtime != null) {
                    Boolean result = VMRuntime.isJavaDebuggable.call(runtime);
                    debug = result != null && result;
                }
            }
            SandHookConfig.DEBUG = debug;
            HookLog.DEBUG = SandHookConfig.DEBUG;
            SandHookConfig.SDK_INT = sdkInt;
            SandHookConfig.compiler = sdkInt < Build.VERSION_CODES.O;
            mInitialized = true;
            return BackendInitResult.initialized("SandHook 4.1.7 initialized for API " + sdkInt);
        } catch (Throwable e) {
            mInitialized = false;
            return BackendInitResult.failed("SandHook 4.1.7 initialization failed on API " + sdkInt + ": " + e.getMessage(), e);
        }
    }

    @Override
    public boolean canUsePendingHooks() {
        if (!mInitialized) {
            return false;
        }
        return PendingHookHandler.canWork();
    }

    @Override
    public boolean disableVmInline() {
        if (!mInitialized) {
            return false;
        }
        try {
            SandHook.disableVMInline();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "disableVMInline failed: " + t.getMessage());
            return false;
        }
    }

    @Override
    public void configureEnvironment(Context context, String packageName, String processName) {
        XposedCompat.context = context;
        XposedCompat.packageName = packageName;
        XposedCompat.processName = processName;
        XposedCompat.cacheDir = new File(context.getCacheDir(), MD5(processName));
        XposedCompat.isFirstApplication = true;
        disableVmInline();
        if (OSUtils.getInstance().isAndroidQ() || Build.VERSION.SDK_INT >= 29) {
            XposedCompat.useInternalStub = false;
            try {
                XposedCompat.cacheDir = context.getCacheDir();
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
