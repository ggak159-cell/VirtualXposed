package com.lody.virtual.client;

import android.annotation.SuppressLint;
import android.app.Application;
import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentProviderClient;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.res.Configuration;
import android.os.Binder;
import android.os.Build;
import android.os.ConditionVariable;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.os.Message;
import android.os.Process;
import android.os.RemoteException;
import android.os.StrictMode;
import android.util.Log;

import com.lody.virtual.client.core.CrashHandler;
import com.lody.virtual.client.core.InvocationStubManager;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.env.SpecialComponentList;
import com.lody.virtual.client.env.VirtualRuntime;
import com.lody.virtual.client.fixer.ContextFixer;
import com.lody.virtual.client.hook.delegate.AppInstrumentation;
import com.lody.virtual.client.hook.providers.ProviderHook;
import com.lody.virtual.client.hook.proxies.am.HCallbackStub;
import com.lody.virtual.client.hook.secondary.ProxyServiceFactory;
import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.client.ipc.VDeviceManager;
import com.lody.virtual.client.ipc.VPackageManager;
import com.lody.virtual.client.ipc.VirtualStorageManager;
import com.lody.virtual.sandxposed.SandXposed;
import com.lody.virtual.client.stub.VASettings;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.SubsystemState;
import com.lody.virtual.helper.SubsystemState.Subsystem;
import com.lody.virtual.helper.compat.BuildCompat;
import com.lody.virtual.helper.compat.StorageManagerCompat;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.os.VEnvironment;
import com.lody.virtual.os.VUserHandle;
import com.lody.virtual.remote.InstalledAppInfo;
import com.lody.virtual.remote.PendingResultData;
import com.lody.virtual.remote.VDeviceInfo;

import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import mirror.android.app.ActivityThread;
import mirror.android.app.ActivityThreadNMR1;
import mirror.android.app.ContextImpl;
import mirror.android.app.ContextImplKitkat;
import mirror.android.app.IActivityManager;
import mirror.android.app.LoadedApk;
import mirror.android.app.LoadedApkICS;
import mirror.android.app.LoadedApkKitkat;
import mirror.android.content.ContentProviderHolderOreo;
import mirror.android.content.res.CompatibilityInfo;
import mirror.android.providers.Settings;
import mirror.android.renderscript.RenderScriptCacheDir;
import mirror.android.view.CompatibilityInfoHolder;
import mirror.android.view.DisplayAdjustments;
import mirror.android.view.HardwareRenderer;
import mirror.android.view.RenderScript;
import mirror.android.view.ThreadedRenderer;
import mirror.com.android.internal.content.ReferrerIntent;
import mirror.dalvik.system.VMRuntime;
import mirror.java.lang.ThreadGroupN;

import static com.lody.virtual.os.VUserHandle.getUserId;

/**
 * @author Lody
 */

public final class VClientImpl extends IVClient.Stub {

    private static final int NEW_INTENT = 11;
    private static final int RECEIVER = 12;

    private static final String TAG = VClientImpl.class.getSimpleName();
    @SuppressLint("StaticFieldLeak")
    private static final VClientImpl gClient = new VClientImpl();
    private final H mH = new H();
    private ConditionVariable mTempLock;
    private Instrumentation mInstrumentation = AppInstrumentation.getDefault();
    private IBinder token;
    private int vuid;
    private VDeviceInfo deviceInfo;
    private AppBindData mBoundApplication;
    private Application mInitialApplication;
    private CrashHandler crashHandler;

    public static VClientImpl get() {
        return gClient;
    }

    public boolean isBound() {
        return mBoundApplication != null;
    }

    public VDeviceInfo getDeviceInfo() {
        if (deviceInfo == null) {
            synchronized (this) {
                if (deviceInfo == null) {
                    deviceInfo = VDeviceManager.get().getDeviceInfo(getUserId(vuid));
                }
            }
        }
        return deviceInfo;
    }

    public Application getCurrentApplication() {
        return mInitialApplication;
    }

    public String getCurrentPackage() {
        return mBoundApplication != null ?
                mBoundApplication.appInfo.packageName : VPackageManager.get().getNameForUid(getVUid());
    }

    public ApplicationInfo getCurrentApplicationInfo() {
        return mBoundApplication != null ? mBoundApplication.appInfo : null;
    }

    public CrashHandler getCrashHandler() {
        return crashHandler;
    }

    public void setCrashHandler(CrashHandler crashHandler) {
        this.crashHandler = crashHandler;
    }

    public int getVUid() {
        return vuid;
    }

    public int getBaseVUid() {
        return VUserHandle.getAppId(vuid);
    }

    private final Map<String, ClassLoader> mClassLoaderCache = new java.util.HashMap<>();

    private static boolean isSystemReadOnlyPath(String path) {
        return path != null && (path.startsWith("/system/")
                || path.startsWith("/product/")
                || path.startsWith("/vendor/")
                || path.startsWith("/apex/")
                || path.startsWith("/system_ext/"));
    }

    private static void ensureApkReadOnlyForApi34(String apkPath) {
        if (Build.VERSION.SDK_INT >= 34 && apkPath != null && !isSystemReadOnlyPath(apkPath)) {
            try {
                File f = new File(apkPath);
                if (f.exists() && f.canWrite()) {
                    if (!f.setReadOnly()) {
                        VLog.w(TAG, "Unable to mark APK read-only on API 34+: %s", apkPath);
                    }
                }
            } catch (Throwable t) {
                VLog.w(TAG, "Failed enforcing read-only mode on %s: %s", apkPath, t.getMessage());
            }
        }
    }

    private static void ensureAppApksReadOnlyForApi34(ApplicationInfo info, String primaryApkPath) {
        ensureApkReadOnlyForApi34(primaryApkPath);
        if (info == null) {
            return;
        }
        if (info.sourceDir != null && !info.sourceDir.equals(primaryApkPath)) {
            ensureApkReadOnlyForApi34(info.sourceDir);
        }
        if (info.publicSourceDir != null && !info.publicSourceDir.equals(primaryApkPath)) {
            ensureApkReadOnlyForApi34(info.publicSourceDir);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && info.splitSourceDirs != null) {
            for (String splitPath : info.splitSourceDirs) {
                ensureApkReadOnlyForApi34(splitPath);
            }
        }
        if (info.sharedLibraryFiles != null) {
            for (String libApk : info.sharedLibraryFiles) {
                ensureApkReadOnlyForApi34(libApk);
            }
        }
    }

    public static String buildDexPath(ApplicationInfo appInfo, String primaryApkPath) {
        java.util.LinkedHashSet<String> paths = new java.util.LinkedHashSet<>();
        if (primaryApkPath != null && !primaryApkPath.isEmpty()) {
            paths.add(primaryApkPath);
        }
        if (appInfo != null) {
            if (appInfo.sourceDir != null && !appInfo.sourceDir.isEmpty()) {
                paths.add(appInfo.sourceDir);
            }
            if (appInfo.publicSourceDir != null && !appInfo.publicSourceDir.isEmpty()) {
                paths.add(appInfo.publicSourceDir);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && appInfo.splitSourceDirs != null) {
                for (String split : appInfo.splitSourceDirs) {
                    if (split != null && !split.isEmpty()) {
                        paths.add(split);
                    }
                }
            }
            if (appInfo.sharedLibraryFiles != null) {
                for (String shared : appInfo.sharedLibraryFiles) {
                    if (shared != null && !shared.isEmpty()) {
                        paths.add(shared);
                    }
                }
            }
        }
        if (paths.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String p : paths) {
            if (sb.length() > 0) {
                sb.append(File.pathSeparatorChar);
            }
            sb.append(p);
        }
        return sb.toString();
    }

    public static String buildNativeLibrarySearchPath(ApplicationInfo appInfo, String hostNativeLibDir,
                                                      String primaryApkPath, String[] abis) {
        java.util.LinkedHashSet<String> dirs = new java.util.LinkedHashSet<>();
        if (appInfo != null && appInfo.nativeLibraryDir != null && !appInfo.nativeLibraryDir.isEmpty()) {
            dirs.add(appInfo.nativeLibraryDir);
        }
        if (hostNativeLibDir != null && !hostNativeLibDir.isEmpty()) {
            dirs.add(hostNativeLibDir);
        }
        java.util.LinkedHashSet<String> apks = new java.util.LinkedHashSet<>();
        if (primaryApkPath != null && !primaryApkPath.isEmpty()) {
            apks.add(primaryApkPath);
        }
        if (appInfo != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && appInfo.splitSourceDirs != null) {
                for (String split : appInfo.splitSourceDirs) {
                    if (split != null && !split.isEmpty()) {
                        apks.add(split);
                    }
                }
            }
            if (appInfo.sharedLibraryFiles != null) {
                for (String shared : appInfo.sharedLibraryFiles) {
                    if (shared != null && !shared.isEmpty()) {
                        apks.add(shared);
                    }
                }
            }
        }
        if (abis != null) {
            for (String apk : apks) {
                for (String abi : abis) {
                    if (abi != null && !abi.isEmpty()) {
                        dirs.add(apk + "!/lib/" + abi);
                    }
                }
            }
        }
        if (dirs.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String dir : dirs) {
            if (sb.length() > 0) {
                sb.append(File.pathSeparatorChar);
            }
            sb.append(dir);
        }
        return sb.toString();
    }

    private static String[] getPreferredRuntimeAbis() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            boolean is64Bit = android.os.Process.is64Bit();
            String[] abis = is64Bit ? Build.SUPPORTED_64_BIT_ABIS : Build.SUPPORTED_32_BIT_ABIS;
            if (abis != null && abis.length > 0) {
                return abis;
            }
        }
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP ? Build.SUPPORTED_ABIS : new String[]{Build.CPU_ABI};
    }

    public ClassLoader getClassLoader(ApplicationInfo appInfo) {
        if (appInfo == null) {
            return VirtualCore.get().getContext().getClassLoader();
        }
        synchronized (mClassLoaderCache) {
            ClassLoader cached = mClassLoaderCache.get(appInfo.packageName);
            if (cached != null) {
                return cached;
            }
            ClassLoader cl = null;
            Context hostContext = VirtualCore.get().getContext();
            ClassLoader hostClassLoader = hostContext != null ? hostContext.getClassLoader() : ClassLoader.getSystemClassLoader();
            String hostNativeLibDir = null;
            if (VirtualCore.get().isOutsideInstalled(appInfo.packageName)) {
                try {
                    PackageManager hostPM = VirtualCore.get().getUnHookPackageManager();
                    if (hostPM != null) {
                        ApplicationInfo hostInfo = hostPM.getApplicationInfo(
                                appInfo.packageName, PackageManager.GET_SHARED_LIBRARY_FILES | PackageManager.GET_META_DATA);
                        if (hostInfo != null) {
                            hostNativeLibDir = hostInfo.nativeLibraryDir;
                            com.lody.virtual.server.pm.parser.PackageParserEx.applyHostSplitAndLibraryInfo(appInfo, hostInfo);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            // 1. Prefer isolated LoadedApk if already resolved for this virtual package
            if (mBoundApplication != null && mBoundApplication.info != null) {
                try {
                    Object hostLoadedApk = ContextImpl.mPackageInfo != null ? ContextImpl.mPackageInfo.get(hostContext) : null;
                    if (mBoundApplication.info != hostLoadedApk) {
                        ClassLoader loadedCl = com.lody.virtual.helper.utils.Reflect.on(mBoundApplication.info).call("getClassLoader").get();
                        if (loadedCl != null && loadedCl != hostClassLoader) {
                            cl = loadedCl;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            // 2. Construct isolated PathClassLoader with base + split APKs + sharedLibraryFiles + native lib dirs
            if (cl == null || cl == hostClassLoader) {
                try {
                    String apkPath = appInfo.sourceDir != null ? appInfo.sourceDir : appInfo.publicSourceDir;
                    if (apkPath == null) {
                        InstalledAppInfo info = VirtualCore.get().getInstalledAppInfo(appInfo.packageName, 0);
                        if (info != null) {
                            apkPath = info.apkPath;
                        }
                    }
                    if (apkPath != null && new File(apkPath).exists()) {
                        ensureAppApksReadOnlyForApi34(appInfo, apkPath);
                        String dexPath = buildDexPath(appInfo, apkPath);
                        String libSearchPath = buildNativeLibrarySearchPath(
                                appInfo, hostNativeLibDir, apkPath, getPreferredRuntimeAbis());
                        if (dexPath != null) {
                            cl = new dalvik.system.PathClassLoader(dexPath, libSearchPath, hostClassLoader);
                        }
                    }
                } catch (Throwable t) {
                    Diagnostics.record(Diagnostics.CLASSLOADER_INITIALIZATION_FAILED, TAG,
                            "Failed creating PathClassLoader for " + appInfo.packageName, t);
                }
            }
            // 3. Secondary fallback for outside-installed system packages without direct APK access
            if (cl == null && VirtualCore.get().isOutsideInstalled(appInfo.packageName)) {
                try {
                    Context outsideCtx = createPackageContext(appInfo.packageName);
                    if (outsideCtx != null && outsideCtx != hostContext) {
                        cl = outsideCtx.getClassLoader();
                    }
                } catch (Throwable ignored) {
                }
            }
            if (cl == null) {
                SubsystemState.markDegraded(Subsystem.CLASS_LOADER, "HostClassLoaderFallback",
                        "Falling back to host ClassLoader for " + appInfo.packageName);
                Diagnostics.record(Diagnostics.CLASSLOADER_INITIALIZATION_FAILED, TAG,
                        "Falling back to host ClassLoader for " + appInfo.packageName, (String) null);
                cl = hostClassLoader;
            } else {
                SubsystemState.markInitialized(Subsystem.CLASS_LOADER, cl.getClass().getSimpleName(),
                        "Initialized ClassLoader for " + appInfo.packageName);
            }
            mClassLoaderCache.put(appInfo.packageName, cl);
            return cl;
        }
    }

    private void sendMessage(int what, Object obj) {
        Message msg = Message.obtain();
        msg.what = what;
        msg.obj = obj;
        mH.sendMessage(msg);
    }

    @Override
    public IBinder getAppThread() {
        if (!com.lody.virtual.helper.compat.HiddenApiCompat.isExempted()) {
            com.lody.virtual.helper.compat.HiddenApiCompat.exemptAll();
        }
        Object mainThread = VirtualCore.mainThread();
        if (mainThread == null && ActivityThread.currentActivityThread != null) {
            try {
                mainThread = ActivityThread.currentActivityThread.call();
            } catch (Throwable ignored) {
            }
        }
        if (mainThread == null) {
            try {
                mainThread = com.lody.virtual.helper.utils.Reflect.on("android.app.ActivityThread").call("currentActivityThread").get();
            } catch (Throwable ignored) {
            }
        }
        if (mainThread == null) {
            try {
                java.lang.reflect.Field f = Class.forName("android.app.ActivityThread").getDeclaredField("sCurrentActivityThread");
                f.setAccessible(true);
                mainThread = f.get(null);
            } catch (Throwable ignored) {
            }
        }
        if (mainThread == null) {
            return null;
        }
        if (ActivityThread.getApplicationThread != null) {
            try {
                Object res = ActivityThread.getApplicationThread.call(mainThread);
                if (res instanceof IBinder) {
                    return (IBinder) res;
                }
                if (res instanceof IInterface) {
                    return ((IInterface) res).asBinder();
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            Object res = com.lody.virtual.helper.utils.Reflect.on(mainThread).call("getApplicationThread").get();
            if (res instanceof IBinder) {
                return (IBinder) res;
            }
            if (res instanceof IInterface) {
                return ((IInterface) res).asBinder();
            }
        } catch (Throwable ignored) {
        }
        try {
            java.lang.reflect.Method m = mainThread.getClass().getMethod("getApplicationThread");
            m.setAccessible(true);
            Object res = m.invoke(mainThread);
            if (res instanceof IBinder) {
                return (IBinder) res;
            }
            if (res instanceof IInterface) {
                return ((IInterface) res).asBinder();
            }
        } catch (Throwable ignored) {
        }
        try {
            java.lang.reflect.Field f = mainThread.getClass().getDeclaredField("mAppThread");
            f.setAccessible(true);
            Object res = f.get(mainThread);
            if (res instanceof IBinder) {
                return (IBinder) res;
            }
            if (res instanceof IInterface) {
                return ((IInterface) res).asBinder();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Override
    public IBinder getToken() {
        return token;
    }

    public void initProcess(IBinder token, int vuid) {
        this.token = token;
        this.vuid = vuid;
    }

    private void handleNewIntent(NewIntentData data) {
        if (data == null) {
            return;
        }
        Intent intent;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1 && ReferrerIntent.ctor != null) {
            Intent built = ReferrerIntent.ctor.newInstance(data.intent, data.creator);
            intent = built != null ? built : data.intent;
        } else {
            intent = data.intent;
        }
        Object mainThread = VirtualCore.mainThread();
        if (mainThread == null) {
            return;
        }
        List<Intent> intents = Collections.singletonList(intent);
        if (ActivityThread.performNewIntents != null) {
            ActivityThread.performNewIntents.call(mainThread, data.token, intents);
            return;
        }
        if (ActivityThreadNMR1.performNewIntents != null) {
            ActivityThreadNMR1.performNewIntents.call(mainThread, data.token, intents, true);
            return;
        }
        // Android 14/15+: performNewIntents removed; resolve ActivityClientRecord via mActivities and call handleNewIntent/deliverNewIntents
        try {
            Map<IBinder, ?> activities = ActivityThread.mActivities != null
                    ? ActivityThread.mActivities.get(mainThread)
                    : null;
            Object record = (activities != null && data.token != null) ? activities.get(data.token) : null;
            if (record != null) {
                try {
                    com.lody.virtual.helper.utils.Reflect.on(mainThread).call("handleNewIntent", record, intents);
                    return;
                } catch (Throwable ignored) {
                    com.lody.virtual.helper.utils.Reflect.on(mainThread).call("deliverNewIntents", record, intents);
                    return;
                }
            }
        } catch (Throwable t) {
            Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED, TAG,
                    "handleNewIntent fallback failed on API " + Build.VERSION.SDK_INT, t);
        }
    }

    public void bindApplication(final String packageName, final String processName) {
        if (Looper.getMainLooper() == Looper.myLooper()) {
            bindApplicationNoCheck(packageName, processName, new ConditionVariable());
        } else {
            final ConditionVariable lock = new ConditionVariable();
            VirtualRuntime.getUIHandler().post(new Runnable() {
                @Override
                public void run() {
                    bindApplicationNoCheck(packageName, processName, lock);
                    lock.open();
                }
            });
            lock.block();
        }
    }

    private void bindApplicationNoCheck(String packageName, String processName, ConditionVariable lock) {
        VDeviceInfo deviceInfo = getDeviceInfo();
        if (processName == null) {
            processName = packageName;
        }
        mTempLock = lock;
        try {
            setupUncaughtHandler();
        } catch (Throwable e) {
            e.printStackTrace();
        }
        try {
            fixInstalledProviders();
        } catch (Throwable e) {
            e.printStackTrace();
        }
        if (mirror.android.os.Build.SERIAL != null && deviceInfo != null) {
            try {
                mirror.android.os.Build.SERIAL.set(deviceInfo.serial);
            } catch (Throwable ignored) {
            }
        }
        if (mirror.android.os.Build.DEVICE != null && Build.DEVICE != null) {
            try {
                mirror.android.os.Build.DEVICE.set(Build.DEVICE.replace(" ", "_"));
            } catch (Throwable ignored) {
            }
        }
        Object initialThread = VirtualCore.mainThread();
        if (initialThread != null && ActivityThread.mInitialApplication != null) {
            ActivityThread.mInitialApplication.set(initialThread, null);
        }
        AppBindData data = new AppBindData();
        int bindUserId = getUserId(vuid);
        InstalledAppInfo info = VirtualCore.get().getInstalledAppInfo(packageName, 0);
        if (info == null) {
            String msg = "InstalledAppInfo not found while binding " + packageName;
            Diagnostics.recordForPackage(Diagnostics.APPLICATION_BIND_FAILED, TAG,
                    packageName, bindUserId, msg, (String) null);
            Diagnostics.forwardLaunchDiagnosticToServer(packageName, bindUserId,
                    Diagnostics.APPLICATION_BIND_FAILED, msg);
            Process.killProcess(Process.myPid());
            return;
        }
        data.appInfo = VPackageManager.get().getApplicationInfo(packageName, 0, bindUserId);
        if (data.appInfo == null) {
            String msg = "ApplicationInfo not found while binding " + packageName;
            Diagnostics.recordForPackage(Diagnostics.APPLICATION_BIND_FAILED, TAG,
                    packageName, bindUserId, msg, (String) null);
            Diagnostics.forwardLaunchDiagnosticToServer(packageName, bindUserId,
                    Diagnostics.APPLICATION_BIND_FAILED, msg);
            Process.killProcess(Process.myPid());
            return;
        }
        String earlyApkPath = info.apkPath != null ? info.apkPath
                : (data.appInfo.sourceDir != null ? data.appInfo.sourceDir : data.appInfo.publicSourceDir);
        ensureAppApksReadOnlyForApi34(data.appInfo, earlyApkPath);
        Diagnostics.recordLaunchStage(packageName, bindUserId, Diagnostics.LaunchStage.CLIENT_BIND,
                TAG, "Binding process=" + processName);
        data.processName = processName;
        data.providers = VPackageManager.get().queryContentProviders(processName, getVUid(), PackageManager.GET_META_DATA);
        if (data.appInfo.dataDir != null) {
            new File(data.appInfo.dataDir).mkdirs();
        }
        Log.i(TAG, "Binding application " + data.appInfo.packageName + " (" + data.processName + ")");
        mBoundApplication = data;
        VirtualRuntime.setupRuntime(data.processName, data.appInfo);
        int targetSdkVersion = data.appInfo.targetSdkVersion;
        if (targetSdkVersion < Build.VERSION_CODES.GINGERBREAD) {
            StrictMode.ThreadPolicy newPolicy = new StrictMode.ThreadPolicy.Builder(StrictMode.getThreadPolicy()).permitNetwork().build();
            StrictMode.setThreadPolicy(newPolicy);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
                && targetSdkVersion < Build.VERSION_CODES.LOLLIPOP
                && mirror.android.os.Message.updateCheckRecycle != null) {
            mirror.android.os.Message.updateCheckRecycle.call(targetSdkVersion);
        }
        if (VASettings.ENABLE_IO_REDIRECT) {
            try {
                startIOUniformer();
            } catch (Throwable t) {
                VLog.w(TAG, "startIOUniformer failed: " + t.getMessage());
            }
        }
        try {
            NativeEngine.launchEngine();
        } catch (Throwable t) {
            VLog.w(TAG, "NativeEngine.launchEngine failed: " + t.getMessage());
        }
        Object mainThread = VirtualCore.mainThread();
        try {
            NativeEngine.startDexOverride();
        } catch (Throwable t) {
            VLog.w(TAG, "NativeEngine.startDexOverride failed: " + t.getMessage());
        }
        Context context = createPackageContext(data.appInfo.packageName);
        try {
            System.setProperty("java.io.tmpdir", context.getCacheDir().getAbsolutePath());
        } catch (Throwable ignored) {
        }
        File codeCacheDir = null;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                codeCacheDir = context.getCodeCacheDir();
            } else {
                codeCacheDir = context.getCacheDir();
            }
        } catch (Throwable ignored) {
        }

        if (codeCacheDir != null) {
            try {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                    if (HardwareRenderer.setupDiskCache != null) {
                        HardwareRenderer.setupDiskCache.call(codeCacheDir);
                    }
                } else {
                    if (ThreadedRenderer.setupDiskCache != null) {
                        ThreadedRenderer.setupDiskCache.call(codeCacheDir);
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    if (RenderScriptCacheDir.setupDiskCache != null) {
                        RenderScriptCacheDir.setupDiskCache.call(codeCacheDir);
                    }
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                    if (RenderScript.setupDiskCache != null) {
                        RenderScript.setupDiskCache.call(codeCacheDir);
                    }
                }
            } catch (Throwable t) {
                VLog.w(TAG, "setupDiskCache ignored on API %d: %s", Build.VERSION.SDK_INT, t.getMessage());
            }
        }
        Object boundApp = fixBoundApp(mBoundApplication);
        Context hostContext = VirtualCore.get().getContext();
        Object hostLoadedApk = (ContextImpl.mPackageInfo != null && hostContext != null)
                ? ContextImpl.mPackageInfo.get(hostContext) : null;
        Object pkgLoadedApk = (ContextImpl.mPackageInfo != null && context != null && context != hostContext)
                ? ContextImpl.mPackageInfo.get(context) : null;
        if (pkgLoadedApk == null && mainThread != null) {
            pkgLoadedApk = createLoadedApkLocked(mainThread, data.appInfo);
        }
        mBoundApplication.info = pkgLoadedApk;
        if (mBoundApplication.info != null && mBoundApplication.info != hostLoadedApk) {
            try {
                ClassLoader appCl = getClassLoader(data.appInfo);
                com.lody.virtual.helper.utils.Reflect.on(mBoundApplication.info).set("mClassLoader", appCl);
            } catch (Throwable t) {
                Diagnostics.record(Diagnostics.CLASSLOADER_INITIALIZATION_FAILED, TAG,
                        "Failed attaching ClassLoader to LoadedApk for " + packageName, t);
            }
        }
        if (boundApp != null && data.info != null && ActivityThread.AppBindData.info != null) {
            mirror.android.app.ActivityThread.AppBindData.info.set(boundApp, data.info);
        }
        if (VMRuntime.setTargetSdkVersion != null && VMRuntime.getRuntime != null) {
            try {
                VMRuntime.setTargetSdkVersion.call(VMRuntime.getRuntime.call(), data.appInfo.targetSdkVersion);
            } catch (Throwable ignored) {
            }
        }

        Configuration configuration = context != null
                ? context.getResources().getConfiguration()
                : VirtualCore.get().getContext().getResources().getConfiguration();
        try {
            Object compatInfo = CompatibilityInfo.ctor != null
                    ? CompatibilityInfo.ctor.newInstance(data.appInfo, configuration.screenLayout, configuration.smallestScreenWidthDp, false)
                    : null;
            if (compatInfo != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N && ContextImplKitkat.mDisplayAdjustments != null) {
                        DisplayAdjustments.setCompatibilityInfo.call(ContextImplKitkat.mDisplayAdjustments.get(context), compatInfo);
                    }
                    if (LoadedApkKitkat.mDisplayAdjustments != null && DisplayAdjustments.setCompatibilityInfo != null) {
                        Object displayAdj = LoadedApkKitkat.mDisplayAdjustments.get(mBoundApplication.info);
                        if (displayAdj != null) {
                            DisplayAdjustments.setCompatibilityInfo.call(displayAdj, compatInfo);
                        }
                    }
                } else if (LoadedApkICS.mCompatibilityInfo != null && CompatibilityInfoHolder.set != null) {
                    CompatibilityInfoHolder.set.call(LoadedApkICS.mCompatibilityInfo.get(mBoundApplication.info), compatInfo);
                }
            }
        } catch (Throwable ignored) {
        }

        boolean conflict = SpecialComponentList.isConflictingInstrumentation(packageName);
        if (!conflict) {
            InvocationStubManager.getInstance().checkEnv(AppInstrumentation.class);
        }

        try {
            SandXposed.injectXposedModule(context, packageName, processName);
        } catch (Throwable e) {
            Diagnostics.recordForPackage(Diagnostics.XPOSED_FRAMEWORK_INITIALIZATION_FAILED, TAG,
                    packageName, bindUserId,
                    "Xposed module injection failed for " + packageName, e);
        }

        mInitialApplication = createInitialApplication(data.info, context);

        if (mainThread != null && mirror.android.app.ActivityThread.mInitialApplication != null) {
            mirror.android.app.ActivityThread.mInitialApplication.set(mainThread, mInitialApplication);
        }
        ContextFixer.fixContext(mInitialApplication);
        if (Build.VERSION.SDK_INT >= 24 && "com.tencent.mm:recovery".equals(processName)) {
            fixWeChatRecovery(mInitialApplication);
        }
        if (data.providers != null) {
            installContentProviders(mInitialApplication, data.providers);
        }
        if (lock != null) {
            lock.open();
            mTempLock = null;
        }
        VirtualCore.get().getComponentDelegate().beforeApplicationCreate(mInitialApplication);

        Throwable appCreateError = null;
        try {
            if (mInitialApplication != null) {
                mInstrumentation.callApplicationOnCreate(mInitialApplication);
            }
            InvocationStubManager.getInstance().checkEnv(HCallbackStub.class);
            if (conflict) {
                InvocationStubManager.getInstance().checkEnv(AppInstrumentation.class);
            }
            Application createdApp = (mainThread != null && ActivityThread.mInitialApplication != null)
                    ? ActivityThread.mInitialApplication.get(mainThread) : null;
            if (createdApp != null) {
                mInitialApplication = createdApp;
            }
        } catch (Throwable e) {
            appCreateError = e;
            String summary = "callApplicationOnCreate failed for " + (mInitialApplication != null ? mInitialApplication.getClass().getName() : packageName);
            Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                    Diagnostics.APPLICATION_BIND_FAILED, TAG, packageName, bindUserId, summary, e);
            Diagnostics.recordLaunchStage(packageName, bindUserId, Diagnostics.LaunchStage.LAUNCH_FAILED, TAG, rec.toString());
            Diagnostics.forwardLaunchDiagnosticToServer(packageName, bindUserId, rec.code, rec.toString());
            if (mInitialApplication != null && e instanceof Exception) {
                try {
                    mInstrumentation.onException(mInitialApplication, e);
                } catch (Throwable ignored) {
                }
            }
        }
        if (appCreateError == null) {
            VActivityManager.get().appDoneExecuting();
        }
        VirtualCore.get().getComponentDelegate().afterApplicationCreate(mInitialApplication);
        VLog.i(TAG, "Bound %s cleanly; canLaunchStandardClonedApps=%s, xposedOperational=%s",
                packageName, SubsystemState.canLaunchStandardClonedApps(), SubsystemState.isXposedOperational());
    }

    private void fixWeChatRecovery(Application app) {
        try {
            Field field = app.getClassLoader().loadClass("com.tencent.recovery.Recovery").getField("context");
            field.setAccessible(true);
            if (field.get(null) != null) {
                return;
            }
            field.set(null, app.getBaseContext());
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private void setupUncaughtHandler() {
        ThreadGroup root = Thread.currentThread().getThreadGroup();
        while (root.getParent() != null) {
            root = root.getParent();
        }
        ThreadGroup newRoot = new RootThreadGroup(root);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            final List<ThreadGroup> groups = mirror.java.lang.ThreadGroup.groups.get(root);
            //noinspection SynchronizationOnLocalVariableOrMethodParameter
            synchronized (groups) {
                List<ThreadGroup> newGroups = new ArrayList<>(groups);
                newGroups.remove(newRoot);
                mirror.java.lang.ThreadGroup.groups.set(newRoot, newGroups);
                groups.clear();
                groups.add(newRoot);
                mirror.java.lang.ThreadGroup.groups.set(root, groups);
                for (ThreadGroup group : newGroups) {
                    if (group == newRoot) continue;
                    mirror.java.lang.ThreadGroup.parent.set(group, newRoot);
                }
            }
        } else if (ThreadGroupN.groups != null && ThreadGroupN.parent != null && ThreadGroupN.ngroups != null) {
            final ThreadGroup[] groups = ThreadGroupN.groups.get(root);
            if (groups != null) {
                //noinspection SynchronizationOnLocalVariableOrMethodParameter
                synchronized (groups) {
                    ThreadGroup[] newGroups = groups.clone();
                    ThreadGroupN.groups.set(newRoot, newGroups);
                    ThreadGroupN.groups.set(root, new ThreadGroup[]{newRoot});
                    for (Object group : newGroups) {
                        if (group == newRoot) continue;
                        ThreadGroupN.parent.set(group, newRoot);
                    }
                    ThreadGroupN.ngroups.set(root, 1);
                }
            }
        }
    }

    @SuppressLint("SdCardPath")
    private void startIOUniformer() {
        ApplicationInfo info = mBoundApplication.appInfo;
        int userId = VUserHandle.myUserId();
        String wifiMacAddressFile = deviceInfo.getWifiFile(userId).getPath();
        NativeEngine.redirectDirectory("/sys/class/net/wlan0/address", wifiMacAddressFile);
        NativeEngine.redirectDirectory("/sys/class/net/eth0/address", wifiMacAddressFile);
        NativeEngine.redirectDirectory("/sys/class/net/wifi/address", wifiMacAddressFile);

        String libPath = VEnvironment.getAppLibDirectory(info.packageName).getAbsolutePath();
        String userLibPath = new File(VEnvironment.getUserSystemDirectory(userId), info.packageName + "/lib").getAbsolutePath();
        // Register /lib/ prefixes BEFORE parent package data directories because relocate_path() returns first match.
        for (String[] rule : buildIoRedirectRules(info.packageName, info.dataDir, libPath, userLibPath, Build.VERSION.SDK_INT)) {
            NativeEngine.redirectDirectory(rule[0], rule[1]);
        }

        VirtualStorageManager vsManager = VirtualStorageManager.get();
        String vsPath = vsManager.getVirtualStorage(info.packageName, userId);
        boolean enable = vsManager.isVirtualStorageEnable(info.packageName, userId);
        if (enable && vsPath != null) {
            File vsDirectory = new File(vsPath);
            if (vsDirectory.exists() || vsDirectory.mkdirs()) {
                HashSet<String> mountPoints = getMountPoints();
                for (String mountPoint : mountPoints) {
                    NativeEngine.redirectDirectory(mountPoint, vsPath);
                }
            }
        }
        NativeEngine.enableIORedirect();
    }

    public static List<String[]> buildIoRedirectRules(String packageName, String dataDir, String libPath,
                                                      String userLibPath, int sdkInt) {
        List<String[]> rules = new ArrayList<>();
        if (userLibPath != null && libPath != null) {
            rules.add(new String[]{userLibPath, libPath});
        }
        if (packageName != null && libPath != null) {
            rules.add(new String[]{"/data/data/" + packageName + "/lib/", libPath});
            rules.add(new String[]{"/data/user/0/" + packageName + "/lib/", libPath});
            if (sdkInt >= Build.VERSION_CODES.N) {
                rules.add(new String[]{"/data/user_de/0/" + packageName + "/lib/", libPath});
            }
        }
        if (packageName != null && dataDir != null) {
            rules.add(new String[]{"/data/data/" + packageName, dataDir});
            rules.add(new String[]{"/data/user/0/" + packageName, dataDir});
            if (sdkInt >= Build.VERSION_CODES.N) {
                rules.add(new String[]{"/data/user_de/0/" + packageName, dataDir});
            }
        }
        return rules;
    }

    @SuppressLint("SdCardPath")
    private HashSet<String> getMountPoints() {
        HashSet<String> mountPoints = new HashSet<>(3);
        mountPoints.add("/mnt/sdcard/");
        mountPoints.add("/sdcard/");
        String[] points = StorageManagerCompat.getAllPoints(VirtualCore.get().getContext());
        if (points != null) {
            Collections.addAll(mountPoints, points);
        }
        return mountPoints;

    }

    private Object createLoadedApkLocked(Object mainThread, ApplicationInfo appInfo) {
        if (mainThread == null || appInfo == null) {
            return null;
        }
        Object compatInfo = CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO != null
                ? CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO.get() : null;
        try {
            Object loadedApk = com.lody.virtual.helper.utils.Reflect.on(mainThread)
                    .call("getPackageInfoNoCheck", appInfo, compatInfo).get();
            if (loadedApk != null) {
                return loadedApk;
            }
        } catch (Throwable t1) {
            try {
                Object loadedApk = com.lody.virtual.helper.utils.Reflect.on(mainThread)
                        .call("getPackageInfo", appInfo, compatInfo, null, false, true, false).get();
                if (loadedApk != null) {
                    return loadedApk;
                }
            } catch (Throwable t2) {
                Diagnostics.record(Diagnostics.APPLICATION_BIND_FAILED, TAG,
                        "Unable to build LoadedApk for " + appInfo.packageName, t2);
            }
        }
        return null;
    }

    private Context createPackageContext(String packageName) {
        Context hostContext = VirtualCore.get().getContext();
        // Skip host createPackageContext for virtual-only apps that do not exist on host PM
        if (VirtualCore.get().isOutsideInstalled(packageName)) {
            try {
                Context ctx = hostContext.createPackageContext(packageName,
                        Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
                if (ctx != null) {
                    return ctx;
                }
            } catch (Throwable e) {
                VLog.w(TAG, "Standard createPackageContext with code failed for %s: %s", packageName, e.getMessage());
            }
            try {
                Context ctx = hostContext.createPackageContext(packageName, Context.CONTEXT_IGNORE_SECURITY);
                if (ctx != null) {
                    return ctx;
                }
            } catch (Throwable e) {
                VLog.w(TAG, "createPackageContext without code failed for %s: %s", packageName, e.getMessage());
            }
        }

        // Construct isolated Context via ActivityThread.getPackageInfoNoCheck + ContextImpl.createAppContext
        try {
            Object mainThread = VirtualCore.mainThread();
            ApplicationInfo appInfo = (mBoundApplication != null && mBoundApplication.appInfo != null)
                    ? mBoundApplication.appInfo
                    : VPackageManager.get().getApplicationInfo(packageName, 0, VUserHandle.myUserId());
            Object loadedApk = createLoadedApkLocked(mainThread, appInfo);
            if (loadedApk != null) {
                try {
                    Context ctx = com.lody.virtual.helper.utils.Reflect.on("android.app.ContextImpl")
                            .call("createAppContext", mainThread, loadedApk)
                            .get();
                    if (ctx != null) {
                        return ctx;
                    }
                } catch (Throwable t2) {
                    try {
                        Context ctx = com.lody.virtual.helper.utils.Reflect.on("android.app.ContextImpl")
                                .call("createAppContext", mainThread, loadedApk, hostContext.getOpPackageName())
                                .get();
                        if (ctx != null) {
                            return ctx;
                        }
                    } catch (Throwable t3) {
                        VLog.w(TAG, "ContextImpl.createAppContext failed for %s: %s", packageName, t3.getMessage());
                    }
                }
            }
        } catch (Throwable t) {
            Diagnostics.record(Diagnostics.APPLICATION_BIND_FAILED, TAG,
                    "Failed creating virtual Context for " + packageName, t);
        }

        VLog.w(TAG, "Using hostContext fallback cleanly for non-isolated lookups on %s", packageName);
        return hostContext;
    }

    private Object fixBoundApp(AppBindData data) {
        Object thread = VirtualCore.mainThread();
        if (thread == null || mirror.android.app.ActivityThread.mBoundApplication == null) {
            return null;
        }
        Object boundApp = mirror.android.app.ActivityThread.mBoundApplication.get(thread);
        if (boundApp == null) {
            return null;
        }
        if (mirror.android.app.ActivityThread.AppBindData.appInfo != null) {
            mirror.android.app.ActivityThread.AppBindData.appInfo.set(boundApp, data.appInfo);
        }
        if (mirror.android.app.ActivityThread.AppBindData.processName != null) {
            mirror.android.app.ActivityThread.AppBindData.processName.set(boundApp, data.processName);
        }
        if (mirror.android.app.ActivityThread.AppBindData.instrumentationName != null) {
            mirror.android.app.ActivityThread.AppBindData.instrumentationName.set(
                    boundApp,
                    new ComponentName(data.appInfo.packageName, Instrumentation.class.getName())
            );
        }
        if (ActivityThread.AppBindData.providers != null) {
            ActivityThread.AppBindData.providers.set(boundApp, data.providers);
        }
        return boundApp;
    }

    private void installContentProviders(Context app, List<ProviderInfo> providers) {
        long origId = Binder.clearCallingIdentity();
        Object mainThread = VirtualCore.mainThread();
        try {
            for (ProviderInfo cpi : providers) {
                try {
                    ActivityThread.installProvider(mainThread, app, cpi, null);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        } finally {
            Binder.restoreCallingIdentity(origId);
        }
    }

    @Override
    public IBinder acquireProviderClient(ProviderInfo info) {
        if (mTempLock != null) {
            mTempLock.block();
        }
        if (info == null || info.authority == null) {
            return null;
        }
        if (!isBound()) {
            VClientImpl.get().bindApplication(info.packageName, info.processName);
        }
        IInterface provider = null;
        String[] authorities = info.authority.split(";");
        String authority = authorities.length == 0 ? info.authority : authorities[0];
        Context hostCtx = VirtualCore.get().getContext();
        ContentResolver resolver = hostCtx != null ? hostCtx.getContentResolver() : null;
        if (resolver == null) {
            return null;
        }
        ContentProviderClient client = null;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                client = resolver.acquireUnstableContentProviderClient(authority);
            } else {
                client = resolver.acquireContentProviderClient(authority);
            }
            if (client != null && mirror.android.content.ContentProviderClient.mContentProvider != null) {
                provider = mirror.android.content.ContentProviderClient.mContentProvider.get(client);
            }
        } catch (Throwable e) {
            e.printStackTrace();
        } finally {
            if (client != null) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        client.close();
                    } else {
                        client.release();
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return provider != null ? provider.asBinder() : null;
    }

    private void fixInstalledProviders() {
        clearSettingProvider();
        Object thread = VirtualCore.mainThread();
        if (thread == null || ActivityThread.mProviderMap == null) {
            return;
        }
        Map clientMap = ActivityThread.mProviderMap.get(thread);
        if (clientMap == null) {
            return;
        }
        for (Object clientRecord : clientMap.values()) {
            if (clientRecord == null) {
                continue;
            }
            if (BuildCompat.isOreo()) {
                if (ActivityThread.ProviderClientRecordJB.mProvider == null
                        || ActivityThread.ProviderClientRecordJB.mHolder == null
                        || ContentProviderHolderOreo.info == null
                        || ContentProviderHolderOreo.provider == null) {
                    continue;
                }
                IInterface provider = ActivityThread.ProviderClientRecordJB.mProvider.get(clientRecord);
                Object holder = ActivityThread.ProviderClientRecordJB.mHolder.get(clientRecord);
                if (holder == null || provider == null) {
                    continue;
                }
                ProviderInfo info = ContentProviderHolderOreo.info.get(holder);
                if (info != null && info.authority != null && !info.authority.startsWith(VASettings.STUB_CP_AUTHORITY)) {
                    provider = ProviderHook.createProxy(true, info.authority, provider);
                    ActivityThread.ProviderClientRecordJB.mProvider.set(clientRecord, provider);
                    ContentProviderHolderOreo.provider.set(holder, provider);
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                if (ActivityThread.ProviderClientRecordJB.mProvider == null
                        || ActivityThread.ProviderClientRecordJB.mHolder == null
                        || IActivityManager.ContentProviderHolder.info == null
                        || IActivityManager.ContentProviderHolder.provider == null) {
                    continue;
                }
                IInterface provider = ActivityThread.ProviderClientRecordJB.mProvider.get(clientRecord);
                Object holder = ActivityThread.ProviderClientRecordJB.mHolder.get(clientRecord);
                if (holder == null || provider == null) {
                    continue;
                }
                ProviderInfo info = IActivityManager.ContentProviderHolder.info.get(holder);
                if (info != null && info.authority != null && !info.authority.startsWith(VASettings.STUB_CP_AUTHORITY)) {
                    provider = ProviderHook.createProxy(true, info.authority, provider);
                    ActivityThread.ProviderClientRecordJB.mProvider.set(clientRecord, provider);
                    IActivityManager.ContentProviderHolder.provider.set(holder, provider);
                }
            } else {
                if (ActivityThread.ProviderClientRecord.mName == null
                        || ActivityThread.ProviderClientRecord.mProvider == null) {
                    continue;
                }
                String authority = ActivityThread.ProviderClientRecord.mName.get(clientRecord);
                IInterface provider = ActivityThread.ProviderClientRecord.mProvider.get(clientRecord);
                if (provider != null && authority != null && !authority.startsWith(VASettings.STUB_CP_AUTHORITY)) {
                    provider = ProviderHook.createProxy(true, authority, provider);
                    ActivityThread.ProviderClientRecord.mProvider.set(clientRecord, provider);
                }
            }
        }

    }

    private Application createInitialApplication(Object loadedApk, Context fallbackPkgContext) {
        Application app = null;
        if (loadedApk != null) {
            if (LoadedApk.makeApplication != null) {
                try {
                    app = LoadedApk.makeApplication.call(loadedApk, false, null);
                } catch (Throwable ignored) {
                }
            }
            if (app == null && LoadedApk.makeApplicationInner != null) {
                try {
                    app = LoadedApk.makeApplicationInner.call(loadedApk, false, null);
                } catch (Throwable ignored) {
                }
            }
            if (app == null) {
                try {
                    app = com.lody.virtual.helper.utils.Reflect.on(loadedApk)
                            .call("makeApplicationInner", false, (Instrumentation) null, false)
                            .get();
                } catch (Throwable ignored) {
                }
            }
            if (app == null) {
                try {
                    app = com.lody.virtual.helper.utils.Reflect.on(loadedApk)
                            .call("makeApplication", false, (Instrumentation) null)
                            .get();
                } catch (Throwable ignored) {
                }
            }
            if (app == null) {
                try {
                    app = com.lody.virtual.helper.utils.Reflect.on(loadedApk).field("mApplication").get();
                } catch (Throwable ignored) {
                }
            }
        }
        if (app == null && mBoundApplication != null && mBoundApplication.appInfo != null) {
            Context pkgCtx = fallbackPkgContext != null
                    ? fallbackPkgContext
                    : createPackageContext(mBoundApplication.appInfo.packageName);
            try {
                ClassLoader cl = getClassLoader(mBoundApplication.appInfo);
                String appClass = mBoundApplication.appInfo.className;
                if (appClass != null && !appClass.isEmpty()) {
                    try {
                        app = mInstrumentation.newApplication(cl, appClass, pkgCtx);
                    } catch (Throwable t) {
                        Diagnostics.record(Diagnostics.APPLICATION_BIND_FAILED, TAG,
                                "Failed instantiating custom Application " + appClass, t);
                    }
                }
                if (app == null) {
                    app = Instrumentation.newApplication(Application.class, pkgCtx);
                }
            } catch (Throwable e) {
                Diagnostics.record(Diagnostics.APPLICATION_BIND_FAILED, TAG,
                        "Failed attaching fallback Application context for " + mBoundApplication.appInfo.packageName, e);
                app = new Application();
                if (pkgCtx != null) {
                    try {
                        com.lody.virtual.helper.utils.Reflect.on(app).call("attach", pkgCtx);
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (loadedApk != null && app != null) {
                try {
                    com.lody.virtual.helper.utils.Reflect.on(loadedApk).set("mApplication", app);
                } catch (Throwable ignored) {
                }
            }
        }
        if (app == null) {
            app = new Application();
            if (fallbackPkgContext != null) {
                try {
                    com.lody.virtual.helper.utils.Reflect.on(app).call("attach", fallbackPkgContext);
                } catch (Throwable ignored) {
                }
            }
        }
        return app;
    }

    private void clearSettingProvider() {
        try {
            Object cache = Settings.System.sNameValueCache != null ? Settings.System.sNameValueCache.get() : null;
            if (cache != null) {
                clearContentProvider(cache);
            }
            cache = Settings.Secure.sNameValueCache != null ? Settings.Secure.sNameValueCache.get() : null;
            if (cache != null) {
                clearContentProvider(cache);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1
                    && Settings.Global.TYPE != null
                    && Settings.Global.sNameValueCache != null) {
                cache = Settings.Global.sNameValueCache.get();
                if (cache != null) {
                    clearContentProvider(cache);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void clearContentProvider(Object cache) {
        try {
            if (BuildCompat.isOreo()) {
                if (Settings.NameValueCacheOreo.mProviderHolder != null) {
                    Object holder = Settings.NameValueCacheOreo.mProviderHolder.get(cache);
                    if (holder != null && Settings.ContentProviderHolder.mContentProvider != null) {
                        Settings.ContentProviderHolder.mContentProvider.set(holder, null);
                    }
                }
            } else if (Settings.NameValueCache.mContentProvider != null) {
                Settings.NameValueCache.mContentProvider.set(cache, null);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void finishActivity(IBinder token) {
        VActivityManager.get().finishActivity(token);
    }

    @Override
    public void scheduleNewIntent(String creator, IBinder token, Intent intent) {
        NewIntentData data = new NewIntentData();
        data.creator = creator;
        data.token = token;
        data.intent = intent;
        sendMessage(NEW_INTENT, data);
    }

    @Override
    public void scheduleReceiver(String processName, ComponentName component, Intent intent, PendingResultData resultData) {
        ReceiverData receiverData = new ReceiverData();
        receiverData.resultData = resultData;
        receiverData.intent = intent;
        receiverData.component = component;
        receiverData.processName = processName;
        sendMessage(RECEIVER, receiverData);
    }

    private void handleReceiver(ReceiverData data) {
        if (data == null || data.resultData == null || data.component == null || data.intent == null) {
            return;
        }
        BroadcastReceiver.PendingResult result = data.resultData.build();
        try {
            if (!isBound()) {
                bindApplication(data.component.getPackageName(), data.processName);
            }
            if (mInitialApplication == null) {
                return;
            }
            Context context = mInitialApplication.getBaseContext();
            Context receiverContext = ContextImpl.getReceiverRestrictedContext != null
                    ? ContextImpl.getReceiverRestrictedContext.call(context)
                    : context;
            if (receiverContext == null) {
                receiverContext = context;
            }
            String className = data.component.getClassName();
            BroadcastReceiver receiver = (BroadcastReceiver) context.getClassLoader().loadClass(className).newInstance();
            if (result != null && mirror.android.content.BroadcastReceiver.setPendingResult != null) {
                mirror.android.content.BroadcastReceiver.setPendingResult.call(receiver, result);
            }
            data.intent.setExtrasClassLoader(context.getClassLoader());
            if (data.intent.getComponent() == null) {
                data.intent.setComponent(data.component);
            }
            receiver.onReceive(receiverContext, data.intent);
            BroadcastReceiver.PendingResult activeResult =
                    mirror.android.content.BroadcastReceiver.getPendingResult != null
                            ? mirror.android.content.BroadcastReceiver.getPendingResult.call(receiver)
                            : result;
            if (activeResult != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.HONEYCOMB) {
                    data.resultData.mResultCode = activeResult.getResultCode();
                    data.resultData.mResultData = activeResult.getResultData();
                    data.resultData.mResultExtras = activeResult.getResultExtras(false);
                    data.resultData.mAbortBroadcast = activeResult.getAbortBroadcast();
                }
                activeResult.finish();
            }
        } catch (Exception e) {
            e.printStackTrace();
            throw new RuntimeException(
                    "Unable to start receiver " + data.component
                            + ": " + e.toString(), e);
        }
        VActivityManager.get().broadcastFinish(data.resultData);
    }

    @Override
    public IBinder createProxyService(ComponentName component, IBinder binder) {
        return ProxyServiceFactory.getProxyService(getCurrentApplication(), component, binder);
    }

    @Override
    public String getDebugInfo() {
        return "process : " + VirtualRuntime.getProcessName() + "\n" +
                "initialPkg : " + VirtualRuntime.getInitialPackageName() + "\n" +
                "vuid : " + vuid;
    }

    private static class RootThreadGroup extends ThreadGroup {

        RootThreadGroup(ThreadGroup parent) {
            super(parent, "VA-Root");
        }

        @Override
        public void uncaughtException(Thread t, Throwable e) {
            String pkg = VClientImpl.gClient.getCurrentPackage();
            int uid = getUserId(VClientImpl.gClient.vuid);
            String threadName = t != null ? t.getName() : "unknown";
            Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                    Diagnostics.VIRTUAL_PROCESS_START_FAILED,
                    "RootThreadGroup",
                    pkg,
                    uid,
                    "Uncaught exception on thread " + threadName,
                    e
            );
            Diagnostics.forwardLaunchDiagnosticToServer(pkg, uid, rec.code, rec.toString());
            CrashHandler handler = VClientImpl.gClient.crashHandler;
            if (handler != null) {
                handler.handleUncaughtException(t, e);
            } else {
                VLog.e("uncaught", e);
                System.exit(0);
            }
        }
    }

    private final class NewIntentData {
        String creator;
        IBinder token;
        Intent intent;
    }

    private final class AppBindData {
        String processName;
        ApplicationInfo appInfo;
        List<ProviderInfo> providers;
        Object info;
    }

    private final class ReceiverData {
        PendingResultData resultData;
        Intent intent;
        ComponentName component;
        String processName;
    }

    private class H extends Handler {

        private H() {
            super(Looper.getMainLooper());
        }

        @Override
        public void handleMessage(Message msg) {
            switch (msg.what) {
                case NEW_INTENT: {
                    handleNewIntent((NewIntentData) msg.obj);
                }
                break;
                case RECEIVER: {
                    handleReceiver((ReceiverData) msg.obj);
                }
            }
        }
    }
}
