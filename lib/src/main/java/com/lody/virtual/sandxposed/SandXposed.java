package com.lody.virtual.sandxposed;

import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.SubsystemState;
import com.lody.virtual.helper.SubsystemState.Subsystem;
import com.lody.virtual.remote.InstalledAppInfo;
import com.lody.virtual.sandxposed.backend.ArtHookBackend;
import com.lody.virtual.sandxposed.backend.ArtHookBackendRegistry;
import com.lody.virtual.sandxposed.backend.LsplantBackend;

import java.util.List;

import de.robv.android.xposed.XposedBridge;

public class SandXposed {

    private static final String TAG = "SandXposed";
    public static final int SUPPORTED_MAX_SDK = LsplantBackend.MAX_SDK;

    private static volatile boolean sInitialized = false;
    private static volatile boolean sArtHookSupported = false;
    private static volatile String sLastFailureReason = null;

    public static boolean isInitialized() {
        return sInitialized;
    }

    public static boolean isArtHookingSupported() {
        return sArtHookSupported;
    }

    public static String getLastFailureReason() {
        return sLastFailureReason;
    }

    public static ArtHookBackend getActiveBackend() {
        return ArtHookBackendRegistry.getActiveBackend();
    }

    public static void init() {
        initForSdk(Build.VERSION.SDK_INT);
    }

    public static void initForSdk(int sdkInt) {
        sInitialized = false;
        sArtHookSupported = false;
        sLastFailureReason = null;

        ArtHookBackend.BackendInitResult result = ArtHookBackendRegistry.initializeForSdk(sdkInt);
        if (result != null && result.isInitialized()) {
            sArtHookSupported = true;
            sInitialized = true;
            sLastFailureReason = null;
        } else {
            sArtHookSupported = false;
            sInitialized = false;
            sLastFailureReason = result != null ? result.message : ("ART hooking unavailable for API " + sdkInt);
            Log.w(TAG, sLastFailureReason);
        }
    }

    public static void injectXposedModule(Context context, String packageName, String processName) {

        if (BlackList.canNotInject(packageName, processName)) {
            SubsystemState.markUnsupported(Subsystem.XPOSED_MODULE_LOADING, null,
                    "Package/process blacklisted from Xposed injection: " + packageName);
            return;
        }

        ArtHookBackend backend = ArtHookBackendRegistry.getActiveBackend();
        if (!sArtHookSupported || backend == null) {
            String msg = "Skipping Xposed module injection on API " + Build.VERSION.SDK_INT
                    + " (active ART hook backend unavailable; ordinary cloned apps continue).";
            Log.w(TAG, msg);
            SubsystemState.markUnsupported(Subsystem.XPOSED_MODULE_LOADING, null, msg);
            return;
        }

        List<InstalledAppInfo> appInfos = null;
        try {
            appInfos = VirtualCore.get().getInstalledApps(
                    InstalledAppInfo.FLAG_XPOSED_MODULE | InstalledAppInfo.FLAG_ENABLED_XPOSED_MODULE);
        } catch (Throwable e) {
            Log.w(TAG, "Failed querying Xposed modules: " + e.getMessage());
        }
        if (appInfos == null || appInfos.isEmpty()) {
            SubsystemState.markInitialized(Subsystem.XPOSED_MODULE_LOADING, backend.getId(),
                    "No enabled Xposed modules installed.");
            return;
        }

        try {
            if (backend.canUsePendingHooks()) {
                Log.w(TAG, "Pending Hook Mode active on backend " + backend.getId());
            }
        } catch (Throwable e) {
            sLastFailureReason = "PendingHookHandler unavailable: " + e.getMessage();
            Log.w(TAG, sLastFailureReason);
            SubsystemState.markFailed(Subsystem.XPOSED_MODULE_LOADING, backend.getId(), sLastFailureReason);
            Diagnostics.record(Diagnostics.XPOSED_FRAMEWORK_INITIALIZATION_FAILED, TAG, sLastFailureReason, e);
            return;
        }

        try {
            ClassLoader classLoader = context.getClassLoader();
            int loadedCount = 0;

            for (InstalledAppInfo module : appInfos) {
                if (TextUtils.equals(packageName, module.packageName)) {
                    Log.d("injectXposedModule", "injectSelf : " + processName);
                }
                if (backend.loadXposedModule(module.apkPath, module.getOdexFile().getParent(),
                        module.libPath, XposedBridge.class.getClassLoader())) {
                    loadedCount++;
                }
            }

            backend.configureEnvironment(context, packageName, processName);
            backend.createXposedClassLoader(classLoader, XposedBridge.class.getClassLoader());
            EnvironmentSetup.init(context, packageName, processName);
            backend.dispatchModuleInitCallbacks();
            SubsystemState.markInitialized(Subsystem.XPOSED_MODULE_LOADING, backend.getId(),
                    "Loaded " + loadedCount + " Xposed module(s) for " + packageName);
        } catch (Throwable throwable) {
            sLastFailureReason = "injectXposedModule failed: " + throwable.getMessage();
            Log.w(TAG, sLastFailureReason, throwable);
            SubsystemState.markFailed(Subsystem.XPOSED_MODULE_LOADING, backend.getId(), sLastFailureReason);
            Diagnostics.recordForPackage(Diagnostics.XPOSED_FRAMEWORK_INITIALIZATION_FAILED, TAG,
                    packageName, -1, sLastFailureReason, throwable);
        }
    }
}

