package com.lody.virtual.sandxposed;

import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.remote.InstalledAppInfo;
import com.swift.sandhook.HookLog;
import com.swift.sandhook.PendingHookHandler;
import com.swift.sandhook.SandHookConfig;
import com.swift.sandhook.utils.ReflectionUtils;
import com.swift.sandhook.xposedcompat.XposedCompat;

import java.io.File;
import java.util.List;

import de.robv.android.xposed.XposedBridge;
import mirror.dalvik.system.VMRuntime;

import static com.swift.sandhook.xposedcompat.utils.DexMakerUtils.MD5;

public class SandXposed {

    private static final String TAG = "SandXposed";
    public static final int SUPPORTED_MAX_SDK = 29;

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

    public static void init() {
        initForSdk(Build.VERSION.SDK_INT);
    }

    static void initForSdk(int sdkInt) {
        sInitialized = false;
        sArtHookSupported = false;
        sLastFailureReason = null;
        if (sdkInt > SUPPORTED_MAX_SDK) {
            SandHookConfig.SDK_INT = sdkInt;
            SandHookConfig.compiler = false;
            sLastFailureReason = "SandHook 4.1.7 ART layout only verified through API "
                    + SUPPORTED_MAX_SDK + "; current API is " + sdkInt + ". Skipping Xposed ART hooking.";
            Log.w(TAG, sLastFailureReason);
            Diagnostics.record(Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED, sLastFailureReason, null);
            return;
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
            sArtHookSupported = true;
            sInitialized = true;
        } catch (Throwable e) {
            sArtHookSupported = false;
            sInitialized = false;
            sLastFailureReason = "SandXposed init failed on API " + sdkInt + ": " + e.getMessage();
            Log.w(TAG, sLastFailureReason, e);
            Diagnostics.record(Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED, sLastFailureReason, e);
        }
    }

    public static void injectXposedModule(Context context, String packageName, String processName) {

        if (BlackList.canNotInject(packageName, processName))
            return;

        if (!sArtHookSupported) {
            if (Build.VERSION.SDK_INT > SUPPORTED_MAX_SDK) {
                Log.w(TAG, "Skipping Xposed module injection on API " + Build.VERSION.SDK_INT
                        + " (SandHook max supported API=" + SUPPORTED_MAX_SDK + ")");
            }
            return;
        }

        List<InstalledAppInfo> appInfos = null;
        try {
            appInfos = VirtualCore.get().getInstalledApps(InstalledAppInfo.FLAG_XPOSED_MODULE | InstalledAppInfo.FLAG_ENABLED_XPOSED_MODULE);
        } catch (Throwable e) {
            Log.w(TAG, "Failed querying Xposed modules: " + e.getMessage());
        }
        if (appInfos == null || appInfos.isEmpty()) {
            return;
        }

        try {
            if (PendingHookHandler.canWork()) {
                Log.e("SandHook", "Pending Hook Mode!");
            }
        } catch (Throwable e) {
            sLastFailureReason = "PendingHookHandler unavailable: " + e.getMessage();
            Log.w("SandHook", sLastFailureReason);
            Diagnostics.record(Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED, sLastFailureReason, e);
            return;
        }

        try {
            ClassLoader classLoader = context.getClassLoader();

            for (InstalledAppInfo module : appInfos) {
                if (TextUtils.equals(packageName, module.packageName)) {
                    Log.d("injectXposedModule", "injectSelf : " + processName);
                }
                XposedCompat.loadModule(module.apkPath, module.getOdexFile().getParent(), module.libPath, XposedBridge.class.getClassLoader());
            }

            XposedCompat.context = context;
            XposedCompat.packageName = packageName;
            XposedCompat.processName = processName;
            XposedCompat.cacheDir = new File(context.getCacheDir(), MD5(processName));
            XposedCompat.classLoader = XposedCompat.getSandHookXposedClassLoader(classLoader, XposedBridge.class.getClassLoader());
            XposedCompat.isFirstApplication = true;

            SandHookHelper.initHookPolicy();
            EnvironmentSetup.init(context, packageName, processName);

            XposedCompat.callXposedModuleInit();
        } catch (Throwable throwable) {
            sLastFailureReason = "injectXposedModule failed: " + throwable.getMessage();
            Log.w("SandHook", sLastFailureReason, throwable);
            Diagnostics.record(Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED, sLastFailureReason, throwable);
        }
    }



}
