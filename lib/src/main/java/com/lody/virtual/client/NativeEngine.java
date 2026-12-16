package com.lody.virtual.client;

import android.os.Binder;
import android.os.Build;
import android.os.Process;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.env.VirtualRuntime;
import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.client.natives.NativeMethods;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.SubsystemState;
import com.lody.virtual.helper.SubsystemState.Subsystem;
import com.lody.virtual.helper.compat.BuildCompat;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.os.VUserHandle;
import com.lody.virtual.remote.InstalledAppInfo;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * VirtualApp Native Project
 */
public class NativeEngine {

    private static final String TAG = NativeEngine.class.getSimpleName();

    private static Map<String, InstalledAppInfo> sDexOverrideMap;

    private static volatile boolean sLibraryLoaded = false;
    private static volatile boolean sIoRedirectEnabled = false;
    private static volatile boolean sLaunchAttempted = false;
    private static volatile boolean sEngineInitialized = false;
    private static volatile boolean sHookInstalled = false;
    private static volatile String sLastError = null;

    static {
        try {
            System.loadLibrary("va++");
            sLibraryLoaded = true;
            SubsystemState.markInitialized(Subsystem.NATIVE_ENGINE, "libva++", "libva++.so loaded.");
        } catch (Throwable e) {
            sLibraryLoaded = false;
            sLastError = "Failed to load native library libva++.so: " + e.getMessage();
            VLog.e(TAG, VLog.getStackTraceString(e));
            SubsystemState.markFailed(Subsystem.NATIVE_ENGINE, "libva++", sLastError);
            Diagnostics.record(Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED, sLastError, e);
        }
    }

    static {
        NativeMethods.init();
    }

    public static boolean isLibraryLoaded() {
        return sLibraryLoaded;
    }

    public static boolean isIoRedirectEnabled() {
        return sIoRedirectEnabled;
    }

    public static boolean isEngineInitialized() {
        return sEngineInitialized;
    }

    public static boolean isHookInstalled() {
        return sHookInstalled;
    }

    public static String getLastError() {
        return sLastError;
    }


    public static void startDexOverride() {
        List<InstalledAppInfo> installedAppInfos = VirtualCore.get().getInstalledApps(0);
        sDexOverrideMap = new HashMap<>(installedAppInfos.size());
        for (InstalledAppInfo info : installedAppInfos) {
            try {
                sDexOverrideMap.put(new File(info.apkPath).getCanonicalPath(), info);
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    public static String getRedirectedPath(String origPath) {
        if (!sLibraryLoaded || origPath == null) {
            return origPath;
        }
        try {
            return nativeGetRedirectedPath(origPath);
        } catch (Throwable e) {
            VLog.e(TAG, VLog.getStackTraceString(e));
        }
        return origPath;
    }

    public static String resverseRedirectedPath(String origPath) {
        if (!sLibraryLoaded || origPath == null) {
            return origPath;
        }
        try {
            return nativeReverseRedirectedPath(origPath);
        } catch (Throwable e) {
            VLog.e(TAG, VLog.getStackTraceString(e));
        }
        return origPath;
    }

    public static void redirectDirectory(String origPath, String newPath) {
        if (!sLibraryLoaded || origPath == null || newPath == null) {
            return;
        }
        if (!origPath.endsWith("/")) {
            origPath = origPath + "/";
        }
        if (!newPath.endsWith("/")) {
            newPath = newPath + "/";
        }
        try {
            nativeIORedirect(origPath, newPath);
        } catch (Throwable e) {
            VLog.e(TAG, VLog.getStackTraceString(e));
        }
    }

    public static void redirectFile(String origPath, String newPath) {
        if (!sLibraryLoaded || origPath == null || newPath == null) {
            return;
        }
        if (origPath.endsWith("/")) {
            origPath = origPath.substring(0, origPath.length() - 1);
        }
        if (newPath.endsWith("/")) {
            newPath = newPath.substring(0, newPath.length() - 1);
        }

        try {
            nativeIORedirect(origPath, newPath);
        } catch (Throwable e) {
            VLog.e(TAG, VLog.getStackTraceString(e));
        }
    }

    public static void whitelist(String path) {
        if (!sLibraryLoaded || path == null) {
            return;
        }
        try {
            nativeIOWhitelist(path);
        } catch (Throwable e) {
            VLog.e(TAG, VLog.getStackTraceString(e));
        }
    }

    public static void forbid(String path) {
        if (!sLibraryLoaded || path == null) {
            return;
        }
        if (!path.endsWith("/")) {
            path = path + "/";
        }
        try {
            nativeIOForbid(path);
        } catch (Throwable e) {
            VLog.e(TAG, VLog.getStackTraceString(e));
        }
    }

    public static void enableIORedirect() {
        if (!sLibraryLoaded) {
            SubsystemState.markFailed(Subsystem.NATIVE_ENGINE, "libva++",
                    "Cannot enable IO redirect because libva++.so failed to load");
            Diagnostics.record(Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED,
                    "Cannot enable IO redirect because libva++.so failed to load", null);
            return;
        }
        try {
            String nativeLibDir = VirtualCore.get().getContext() != null
                    ? VirtualCore.get().getContext().getApplicationInfo().nativeLibraryDir
                    : null;
            String soPath = nativeLibDir != null ? new File(nativeLibDir, "libva++.so").getPath() : null;
            if (soPath == null || !new File(soPath).exists()) {
                soPath = String.format("/data/data/%s/lib/libva++.so", VirtualCore.get().getHostPkg());
            }
            if (!new File(soPath).exists()) {
                VLog.w(TAG, "libva++.so not found on disk (" + soPath + "); passing library name.");
                soPath = "libva++.so";
            }
            nativeEnableIORedirect(soPath, Build.VERSION.SDK_INT, BuildCompat.getPreviewSDKInt());
            sIoRedirectEnabled = true;
            SubsystemState.markInitialized(Subsystem.NATIVE_ENGINE, "libva++",
                    "IO redirection initialized on API " + Build.VERSION.SDK_INT);
        } catch (Throwable e) {
            sIoRedirectEnabled = false;
            sLastError = "nativeEnableIORedirect failed: " + e.getMessage();
            VLog.e(TAG, VLog.getStackTraceString(e));
            SubsystemState.markFailed(Subsystem.NATIVE_ENGINE, "libva++", sLastError);
            Diagnostics.record(Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED, sLastError, e);
        }
    }

    public static synchronized boolean launchEngine() {
        if (sEngineInitialized) {
            return true;
        }
        if (sLaunchAttempted) {
            return false;
        }
        sLaunchAttempted = true;
        if (!sLibraryLoaded) {
            sLastError = "nativeLaunchEngine aborted: libva++.so is not loaded.";
            SubsystemState.markFailed(Subsystem.NATIVE_ENGINE, "libva++", sLastError);
            Diagnostics.record(Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED, sLastError, null);
            return false;
        }
        if (NativeMethods.gOpenDexFileNative == null) {
            sLastError = "gOpenDexFileNative is unavailable on API " + Build.VERSION.SDK_INT + "; optional native VM patch skipped.";
            VLog.w(TAG, sLastError);
            if (sIoRedirectEnabled) {
                SubsystemState.markDegraded(Subsystem.NATIVE_ENGINE, "libva++",
                        "IO redirect active; " + sLastError);
            } else {
                SubsystemState.markDegraded(Subsystem.NATIVE_ENGINE, "libva++", sLastError);
            }
            return false;
        }
        Method[] methods = {NativeMethods.gOpenDexFileNative, NativeMethods.gCameraNativeSetup, NativeMethods.gAudioRecordNativeCheckPermission};
        try {
            boolean hookOk = nativeLaunchEngine(
                    methods,
                    VirtualCore.get().getHostPkg(),
                    VirtualRuntime.isArt(),
                    Build.VERSION.SDK_INT,
                    NativeMethods.gCameraMethodType
            );
            sHookInstalled = hookOk;
            sEngineInitialized = hookOk;
            if (!hookOk) {
                sLastError = "nativeLaunchEngine skipped ART method offset patches on API "
                        + Build.VERSION.SDK_INT + " (opaque jmethodID or unsupported ArtMethod layout).";
                VLog.w(TAG, sLastError);
                if (sIoRedirectEnabled) {
                    SubsystemState.markDegraded(Subsystem.NATIVE_ENGINE, "libva++",
                            "IO redirect active; " + sLastError);
                } else {
                    SubsystemState.markDegraded(Subsystem.NATIVE_ENGINE, "libva++", sLastError);
                    Diagnostics.record(Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED, sLastError, null);
                }
            } else {
                sLastError = null;
                SubsystemState.markInitialized(Subsystem.NATIVE_ENGINE, "libva++",
                        "IO redirect and native VM patch active.");
            }
            return hookOk;
        } catch (Throwable e) {
            sHookInstalled = false;
            sEngineInitialized = false;
            sLastError = "nativeLaunchEngine threw exception: " + e.getMessage();
            VLog.e(TAG, VLog.getStackTraceString(e));
            SubsystemState.markDegraded(Subsystem.NATIVE_ENGINE, "libva++", sLastError);
            if (!sIoRedirectEnabled) {
                Diagnostics.record(Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED, sLastError, e);
            }
            return false;
        }
    }

    public static void onKillProcess(int pid, int signal) {
        VLog.e(TAG, "killProcess: pid = %d, signal = %d.", pid, signal);
        if (pid == android.os.Process.myPid()) {
            VLog.e(TAG, VLog.getStackTraceString(new Throwable()));
        }
    }

    public static int onGetCallingUid(int originUid) {
        int callingPid = Binder.getCallingPid();
        if (callingPid == Process.myPid()) {
            return VClientImpl.get().getBaseVUid();
        }
        if (callingPid == VirtualCore.get().getSystemPid()) {
            return Process.SYSTEM_UID;
        }
        int vuid = VActivityManager.get().getUidByPid(callingPid);
        if (vuid != -1) {
            return VUserHandle.getAppId(vuid);
        }
        VLog.d(TAG, "Unknown uid: " + callingPid);
        return VClientImpl.get().getBaseVUid();
    }

    public static void onOpenDexFileNative(String[] params) {
        String dexOrJarPath = params[0];
        String outputPath = params[1];
        VLog.d(TAG, "DexOrJarPath = %s, OutputPath = %s.", dexOrJarPath, outputPath);
        if (dexOrJarPath == null || sDexOverrideMap == null) {
            return;
        }
        try {
            String canonical = new File(dexOrJarPath).getCanonicalPath();
            InstalledAppInfo info = sDexOverrideMap.get(canonical);
            if (info != null && !info.dependSystem) {
                outputPath = info.getOdexFile().getPath();
                params[1] = outputPath;
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }


    private static native boolean nativeLaunchEngine(Object[] method, String hostPackageName, boolean isArt, int apiLevel, int cameraMethodType);

    private static native void nativeMark();

    private static native String nativeReverseRedirectedPath(String redirectedPath);

    private static native String nativeGetRedirectedPath(String orgPath);

    private static native void nativeIORedirect(String origPath, String newPath);

    private static native void nativeIOWhitelist(String path);

    private static native void nativeIOForbid(String path);

    private static native void nativeEnableIORedirect(String selfSoPath, int apiLevel, int previewApiLevel);

    public static int onGetUid(int uid) {
        return VClientImpl.get().getBaseVUid();
    }
}
