package com.lody.virtual.sandxposed;

import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.utils.OSUtils;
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

    public static void init() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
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
            SandHookConfig.SDK_INT = Math.min(Build.VERSION.SDK_INT, 29);
            SandHookConfig.compiler = SandHookConfig.SDK_INT < Build.VERSION_CODES.O;
        } catch (Throwable e) {
            Log.w("SandHook", "SandXposed init skipped: " + e.getMessage());
        }
    }

    public static void injectXposedModule(Context context, String packageName, String processName) {

        if (BlackList.canNotInject(packageName, processName))
            return;

        List<InstalledAppInfo> appInfos = null;
        try {
            appInfos = VirtualCore.get().getInstalledApps(InstalledAppInfo.FLAG_XPOSED_MODULE | InstalledAppInfo.FLAG_ENABLED_XPOSED_MODULE);
        } catch (Throwable ignored) {
        }
        if (appInfos == null || appInfos.isEmpty()) {
            return;
        }

        try {
            if (PendingHookHandler.canWork()) {
                Log.e("SandHook", "Pending Hook Mode!");
            }
        } catch (Throwable e) {
            Log.w("SandHook", "PendingHookHandler unavailable: " + e.getMessage());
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
            Log.w("SandHook", "injectXposedModule failed: " + throwable.getMessage(), throwable);
        }
    }



}
