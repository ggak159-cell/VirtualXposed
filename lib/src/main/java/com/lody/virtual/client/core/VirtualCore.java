package com.lody.virtual.client.core;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.ConditionVariable;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.RemoteException;

import com.lody.virtual.R;
import com.lody.virtual.client.VClientImpl;
import com.lody.virtual.client.env.Constants;
import com.lody.virtual.client.env.VirtualRuntime;
import com.lody.virtual.client.fixer.ContextFixer;
import com.lody.virtual.client.hook.delegate.ComponentDelegate;
import com.lody.virtual.client.hook.delegate.PhoneInfoDelegate;
import com.lody.virtual.client.hook.delegate.TaskDescriptionDelegate;
import com.lody.virtual.client.ipc.ServiceManagerNative;
import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.client.ipc.VPackageManager;
import com.lody.virtual.client.stub.VASettings;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.compat.BundleCompat;
import com.lody.virtual.helper.ipcbus.IPCBus;
import com.lody.virtual.helper.ipcbus.IPCSingleton;
import com.lody.virtual.helper.ipcbus.IServerCache;
import com.lody.virtual.helper.utils.BitmapUtils;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.os.VUserHandle;
import com.lody.virtual.remote.InstallResult;
import com.lody.virtual.remote.InstalledAppInfo;
import com.lody.virtual.server.interfaces.IAppManager;
import com.lody.virtual.server.ServiceCache;
import com.lody.virtual.server.interfaces.IAppRequestListener;
import com.lody.virtual.server.interfaces.IPackageObserver;
import com.lody.virtual.server.interfaces.IUiCallback;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dalvik.system.DexFile;
import mirror.android.app.ActivityThread;

/**
 * @author Lody
 * @version 3.5
 */
public final class VirtualCore {

    public static final int GET_HIDDEN_APP = 0x00000001;

    @SuppressLint("StaticFieldLeak")
    private static VirtualCore gCore = new VirtualCore();
    private final int myUid = Process.myUid();
    /**
     * Client Package Manager
     */
    private PackageManager unHookPackageManager;
    /**
     * Host package name
     */
    private String hostPkgName;
    /**
     * ActivityThread instance
     */
    private Object mainThread;
    private Context context;
    /**
     * Main ProcessName
     */
    private String mainProcessName;
    /**
     * Real Process Name
     */
    private String processName;
    private ProcessType processType;
    private IPCSingleton<IAppManager> singleton = new IPCSingleton<>(IAppManager.class);
    private boolean isStartUp;
    private volatile String startupFailureReason;
    private PackageInfo hostPkgInfo;
    private int systemPid;
    private ConditionVariable initLock = new ConditionVariable();
    private PhoneInfoDelegate phoneInfoDelegate;
    private ComponentDelegate componentDelegate;
    private TaskDescriptionDelegate taskDescriptionDelegate;

    private VirtualCore() {
    }

    public static VirtualCore get() {
        return gCore;
    }

    public static PackageManager getPM() {
        return get().getPackageManager();
    }

    public static Object mainThread() {
        return get().mainThread;
    }

    public ConditionVariable getInitLock() {
        return initLock;
    }

    public int myUid() {
        return myUid;
    }

    public int myUserId() {
        return VUserHandle.getUserId(myUid);
    }

    public ComponentDelegate getComponentDelegate() {
        return componentDelegate == null ? ComponentDelegate.EMPTY : componentDelegate;
    }

    public void setComponentDelegate(ComponentDelegate delegate) {
        this.componentDelegate = delegate;
    }

    public PhoneInfoDelegate getPhoneInfoDelegate() {
        return phoneInfoDelegate;
    }

    public void setPhoneInfoDelegate(PhoneInfoDelegate phoneInfoDelegate) {
        this.phoneInfoDelegate = phoneInfoDelegate;
    }

    public void setCrashHandler(CrashHandler handler) {
        VClientImpl.get().setCrashHandler(handler);
    }

    public TaskDescriptionDelegate getTaskDescriptionDelegate() {
        return taskDescriptionDelegate;
    }

    public void setTaskDescriptionDelegate(TaskDescriptionDelegate taskDescriptionDelegate) {
        this.taskDescriptionDelegate = taskDescriptionDelegate;
    }

    public int[] getGids() {
        return hostPkgInfo.gids;
    }

    public Context getContext() {
        return context;
    }

    public PackageManager getPackageManager() {
        return context.getPackageManager();
    }

    public String getHostPkg() {
        return hostPkgName;
    }

    public PackageManager getUnHookPackageManager() {
        return unHookPackageManager;
    }


    public String getStartupFailureReason() {
        return startupFailureReason;
    }

    public void startup(Context context) throws Throwable {
        if (!isStartUp) {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                throw new IllegalStateException("VirtualCore.startup() must called in main thread.");
            }
            startupFailureReason = null;
            try {
                com.lody.virtual.helper.compat.HiddenApiCompat.exemptAll();
                VASettings.ensureAuthoritiesInitialized(context);
                this.context = context;
                if (ActivityThread.currentActivityThread != null) {
                    mainThread = ActivityThread.currentActivityThread.call();
                }
                unHookPackageManager = context.getPackageManager();
                if (unHookPackageManager != null) {
                    hostPkgInfo = unHookPackageManager.getPackageInfo(context.getPackageName(), PackageManager.GET_PROVIDERS);
                    VASettings.ProviderValidationResult providerCheck =
                            VASettings.validateProviderDeclarations(context.getPackageName(), hostPkgInfo);
                    if (providerCheck.manifestInspected && !providerCheck.valid) {
                        String summary = providerCheck.formatSummary();
                        Diagnostics.record(Diagnostics.PROVIDER_INITIALIZATION_FAILED, "VirtualCore",
                                summary, (String) null);
                        com.lody.virtual.helper.SubsystemState.markFailed(
                                com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_PROCESS_MANAGER,
                                "VirtualCore", summary);
                    }
                }
                IPCBus.initialize(new IServerCache() {
                    @Override
                    public void join(String serverName, IBinder binder) {
                        ServiceCache.addService(serverName, binder);
                    }

                    @Override
                    public IBinder query(String serverName) {
                        return ServiceManagerNative.getService(serverName);
                    }
                });
                detectProcessType();
                InvocationStubManager invocationStubManager = InvocationStubManager.getInstance();
                invocationStubManager.init();
                invocationStubManager.injectAll();
                ContextFixer.fixContext(context);
                isStartUp = true;
            } catch (Throwable t) {
                startupFailureReason = t.getClass().getSimpleName()
                        + (t.getMessage() != null ? ": " + t.getMessage() : "");
                throw t;
            } finally {
                if (initLock != null) {
                    initLock.open();
                    initLock = null;
                }
            }
        }
    }

    public void waitForEngine() {
        ServiceManagerNative.ensureServerStarted();
    }

    public boolean isEngineLaunched() {
        String engineProcessName = getEngineProcessName();
        ActivityManager am = context != null ? (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE) : null;
        List<ActivityManager.RunningAppProcessInfo> processes = am != null ? am.getRunningAppProcesses() : null;
        if (processes != null) {
            for (ActivityManager.RunningAppProcessInfo info : processes) {
                if (info.processName != null && info.processName.endsWith(engineProcessName)) {
                    return true;
                }
            }
        }
        return false;
    }

    public String getEngineProcessName() {
        return context.getString(R.string.engine_process_name);
    }

    public void initialize(VirtualInitializer initializer) {
        if (initializer == null) {
            throw new IllegalStateException("Initializer = NULL");
        }
        if (processType == null) {
            initializer.onMainProcess();
            return;
        }
        switch (processType) {
            case Main:
                initializer.onMainProcess();
                break;
            case VAppClient:
                initializer.onVirtualProcess();
                break;
            case Server:
                initializer.onServerProcess();
                break;
            case CHILD:
                initializer.onChildProcess();
                break;
        }
    }

    private String resolveProcessName() {
        String name = null;
        if (mainThread != null && ActivityThread.getProcessName != null) {
            name = ActivityThread.getProcessName.call(mainThread);
        }
        if (name == null && android.os.Build.VERSION.SDK_INT >= 28) {
            try {
                name = android.app.Application.getProcessName();
            } catch (Throwable ignored) {
            }
        }
        if (name == null) {
            java.io.BufferedReader reader = null;
            try {
                reader = new java.io.BufferedReader(new java.io.FileReader("/proc/self/cmdline"));
                String line = reader.readLine();
                if (line != null) {
                    name = line.trim();
                }
            } catch (Throwable ignored) {
            } finally {
                if (reader != null) {
                    try {
                        reader.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
        return name != null ? name : mainProcessName;
    }

    private void detectProcessType() {
        // Host package name
        hostPkgName = context.getApplicationInfo().packageName;
        // Main process name
        mainProcessName = context.getApplicationInfo().processName;
        if (mainProcessName == null) {
            mainProcessName = hostPkgName;
        }
        // Current process name
        processName = resolveProcessName();
        if (processName.equals(mainProcessName)) {
            processType = ProcessType.Main;
        } else if (processName.endsWith(Constants.SERVER_PROCESS_NAME)) {
            processType = ProcessType.Server;
        } else if (VActivityManager.get().isAppProcess(processName)) {
            processType = ProcessType.VAppClient;
        } else {
            processType = ProcessType.CHILD;
        }
        if (isVAppProcess()) {
            systemPid = VActivityManager.get().getSystemPid();
        }
    }

    private interface AppRemoteCall<T> {
        T call(IAppManager service) throws RemoteException;
    }

    private IAppManager reconnectAndGetService() {
        singleton.invalidate();
        ServiceManagerNative.reconnect();
        return getService();
    }

    private <T> T callWithReconnect(String opName, AppRemoteCall<T> call, boolean crashOnFailure, T fallbackValue) {
        IAppManager service = getService();
        if (service == null) {
            service = reconnectAndGetService();
        }
        if (service == null) {
            return fallbackValue;
        }
        try {
            return call.call(service);
        } catch (RemoteException firstError) {
            VLog.w("VirtualCore", "%s hit %s; invalidating proxy and reconnecting.", opName, firstError.getClass().getSimpleName());
            IAppManager recovered = reconnectAndGetService();
            if (recovered != null) {
                try {
                    return call.call(recovered);
                } catch (RemoteException secondError) {
                    if (crashOnFailure) {
                        return VirtualRuntime.crash(secondError);
                    }
                    return fallbackValue;
                }
            }
            if (crashOnFailure) {
                return VirtualRuntime.crash(firstError);
            }
            return fallbackValue;
        }
    }

    private IAppManager getService() {
        IAppManager service = singleton.get();
        if (service == null || !IPCBus.isAlive(service)) {
            singleton.invalidate();
            ServiceManagerNative.reconnect();
            service = singleton.get();
            for (int retry = 0; retry < 10 && service == null; retry++) {
                android.os.SystemClock.sleep(150);
                service = singleton.get();
            }
        }
        return service;
    }

    /**
     * @return If the current process is used to VA.
     */
    public boolean isVAppProcess() {
        return ProcessType.VAppClient == processType;
    }

    /**
     * @return If the current process is the main.
     */
    public boolean isMainProcess() {
        return ProcessType.Main == processType;
    }

    /**
     * @return If the current process is the child.
     */
    public boolean isChildProcess() {
        return ProcessType.CHILD == processType;
    }

    /**
     * @return If the current process is the server.
     */
    public boolean isServerProcess() {
        return ProcessType.Server == processType;
    }

    /**
     * @return the <em>actual</em> process name
     */
    public String getProcessName() {
        return processName;
    }

    /**
     * @return the <em>Main</em> process name
     */
    public String getMainProcessName() {
        return mainProcessName;
    }

    /**
     * Optimize the Dalvik-Cache for the specified package.
     *
     * @param pkg package name
     * @throws IOException
     */
    @Deprecated
    public void preOpt(String pkg) throws IOException {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            return;
        }
        InstalledAppInfo info = getInstalledAppInfo(pkg, 0);
        if (info != null && !info.dependSystem) {
            DexFile.loadDex(info.apkPath, info.getOdexFile().getPath(), 0).close();
        }
    }

    /**
     * Is the specified app running in foreground / background?
     *
     * @param packageName package name
     * @param userId      user id
     * @return if the specified app running in foreground / background.
     */
    public boolean isAppRunning(String packageName, int userId) {
        return VActivityManager.get().isAppRunning(packageName, userId);
    }

    public InstallResult installPackage(String apkPath, int flags) {
        return callWithReconnect("installPackage",
                service -> service.installPackage(apkPath, flags),
                true, InstallResult.makeFailure("Service not ready"));
    }

    public void addVisibleOutsidePackage(String pkg) {
        callWithReconnect("addVisibleOutsidePackage", service -> {
            service.addVisibleOutsidePackage(pkg);
            return null;
        }, true, null);
    }

    public void removeVisibleOutsidePackage(String pkg) {
        callWithReconnect("removeVisibleOutsidePackage", service -> {
            service.removeVisibleOutsidePackage(pkg);
            return null;
        }, true, null);
    }

    public boolean isOutsidePackageVisible(String pkg) {
        return Boolean.TRUE.equals(callWithReconnect("isOutsidePackageVisible",
                service -> service.isOutsidePackageVisible(pkg),
                true, false));
    }

    public boolean isAppInstalled(String pkg) {
        return Boolean.TRUE.equals(callWithReconnect("isAppInstalled",
                service -> service.isAppInstalled(pkg),
                true, false));
    }

    public boolean isPackageLaunchable(String packageName) {
        InstalledAppInfo info = getInstalledAppInfo(packageName, 0);
        if (info == null) {
            return false;
        }
        int[] users = info.getInstalledUsers();
        int userId = (users != null && users.length > 0) ? users[0] : 0;
        List<ResolveInfo> launchActivities = getLaunchActivities(packageName, userId);
        return launchActivities != null && !launchActivities.isEmpty();
    }

    public List<ResolveInfo> getLaunchActivities(String packageName, int userId) {
        if (packageName == null) {
            return Collections.emptyList();
        }
        VPackageManager pm = VPackageManager.get();
        Map<ComponentName, ResolveInfo> unique = new LinkedHashMap<>();

        Intent infoIntent = new Intent(Intent.ACTION_MAIN);
        infoIntent.addCategory(Intent.CATEGORY_INFO);
        infoIntent.setPackage(packageName);
        collectResolveInfos(pm.queryIntentActivities(infoIntent, null, 0, userId), unique);

        Intent launcherIntent = new Intent(Intent.ACTION_MAIN);
        launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        launcherIntent.setPackage(packageName);
        collectResolveInfos(pm.queryIntentActivities(launcherIntent, null, 0, userId), unique);

        if (unique.isEmpty()) {
            Intent mainOnlyIntent = new Intent(Intent.ACTION_MAIN);
            mainOnlyIntent.setPackage(packageName);
            collectResolveInfos(pm.queryIntentActivities(mainOnlyIntent, null, 0, userId), unique);
        }

        return new ArrayList<>(unique.values());
    }

    private static void collectResolveInfos(List<ResolveInfo> list, Map<ComponentName, ResolveInfo> out) {
        if (list == null) {
            return;
        }
        for (ResolveInfo ri : list) {
            if (ri == null || ri.activityInfo == null) {
                continue;
            }
            ComponentName cn = new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name);
            if (!out.containsKey(cn)) {
                out.put(cn, ri);
            }
        }
    }

    public Intent buildLaunchIntent(ResolveInfo resolveInfo) {
        if (resolveInfo == null || resolveInfo.activityInfo == null) {
            return null;
        }
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_LAUNCHER);
        intent.setPackage(resolveInfo.activityInfo.packageName);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.setClassName(resolveInfo.activityInfo.packageName, resolveInfo.activityInfo.name);
        return intent;
    }

    public Intent getLaunchIntent(String packageName, int userId) {
        List<ResolveInfo> ris = getLaunchActivities(packageName, userId);
        if (ris.isEmpty()) {
            Diagnostics.recordForPackage(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, "VirtualCore",
                    packageName, userId,
                    "No virtual launcher activity found for package=" + packageName + " userId=" + userId,
                    (String) null);
            return null;
        }
        return buildLaunchIntent(ris.get(0));
    }

    public boolean createShortcut(int userId, String packageName, OnEmitShortcutListener listener) {
        return createShortcut(userId, packageName, null, listener);
    }

    public boolean createShortcut(int userId, String packageName, Intent splash, OnEmitShortcutListener listener) {
        InstalledAppInfo setting = getInstalledAppInfo(packageName, 0);
        if (setting == null) {
            return false;
        }
        ApplicationInfo appInfo = setting.getApplicationInfo(userId);
        PackageManager pm = context.getPackageManager();
        String name;
        Bitmap icon;
        try {
            CharSequence sequence = appInfo.loadLabel(pm);
            name = sequence.toString();
            icon = BitmapUtils.drawableToBitmap(appInfo.loadIcon(pm));
        } catch (Throwable e) {
            return false;
        }
        if (listener != null) {
            String newName = listener.getName(name);
            if (newName != null) {
                name = newName;
            }
            Bitmap newIcon = listener.getIcon(icon);
            if (newIcon != null) {
                icon = newIcon;
            }
        }
        Intent targetIntent = getLaunchIntent(packageName, userId);
        if (targetIntent == null) {
            return false;
        }
        Intent shortcutIntent = new Intent();
        shortcutIntent.setClassName(getHostPkg(), Constants.SHORTCUT_PROXY_ACTIVITY_NAME);
        shortcutIntent.addCategory(Intent.CATEGORY_DEFAULT);
        if (splash != null) {
            shortcutIntent.putExtra("_VA_|_splash_", splash.toUri(0));
        }
        shortcutIntent.putExtra("_VA_|_intent_", targetIntent);
        shortcutIntent.putExtra("_VA_|_uri_", targetIntent.toUri(0));
        shortcutIntent.putExtra("_VA_|_user_id_", userId);

        Intent addIntent = new Intent();
        addIntent.putExtra(Intent.EXTRA_SHORTCUT_INTENT, shortcutIntent);
        addIntent.putExtra(Intent.EXTRA_SHORTCUT_NAME, name);
        addIntent.putExtra(Intent.EXTRA_SHORTCUT_ICON, icon);
        addIntent.setAction("com.android.launcher.action.INSTALL_SHORTCUT");
        context.sendBroadcast(addIntent);
        return true;
    }

    public boolean removeShortcut(int userId, String packageName, Intent splash, OnEmitShortcutListener listener) {
        InstalledAppInfo setting = getInstalledAppInfo(packageName, 0);
        if (setting == null) {
            return false;
        }
        ApplicationInfo appInfo = setting.getApplicationInfo(userId);
        PackageManager pm = context.getPackageManager();
        String name;
        try {
            CharSequence sequence = appInfo.loadLabel(pm);
            name = sequence.toString();
        } catch (Throwable e) {
            return false;
        }
        if (listener != null) {
            String newName = listener.getName(name);
            if (newName != null) {
                name = newName;
            }
        }
        Intent targetIntent = getLaunchIntent(packageName, userId);
        if (targetIntent == null) {
            return false;
        }
        Intent shortcutIntent = new Intent();
        shortcutIntent.setClassName(getHostPkg(), Constants.SHORTCUT_PROXY_ACTIVITY_NAME);
        shortcutIntent.addCategory(Intent.CATEGORY_DEFAULT);
        if (splash != null) {
            shortcutIntent.putExtra("_VA_|_splash_", splash.toUri(0));
        }
        shortcutIntent.putExtra("_VA_|_intent_", targetIntent);
        shortcutIntent.putExtra("_VA_|_uri_", targetIntent.toUri(0));
        shortcutIntent.putExtra("_VA_|_user_id_", VUserHandle.myUserId());

        Intent addIntent = new Intent();
        addIntent.putExtra(Intent.EXTRA_SHORTCUT_INTENT, shortcutIntent);
        addIntent.putExtra(Intent.EXTRA_SHORTCUT_NAME, name);
        addIntent.setAction("com.android.launcher.action.UNINSTALL_SHORTCUT");
        context.sendBroadcast(addIntent);
        return true;
    }

    public abstract static class UiCallback extends IUiCallback.Stub {
        @Override
        public void onAppLaunchFailed(String packageName, int userId, String errorCode, String detail) throws RemoteException {
            // Optional override for callers displaying launch errors.
        }
    }

    public void setUiCallback(Intent intent, IUiCallback callback) {
        if (callback != null) {
            Bundle bundle = new Bundle();
            BundleCompat.putBinder(bundle, "_VA_|_ui_callback_", callback.asBinder());
            intent.putExtra("_VA_|_sender_", bundle);
        }
    }

    public InstalledAppInfo getInstalledAppInfo(String pkg, int flags) {
        return callWithReconnect("getInstalledAppInfo",
                service -> service.getInstalledAppInfo(pkg, flags),
                true, null);
    }

    public int getInstalledAppCount() {
        return callWithReconnect("getInstalledAppCount",
                IAppManager::getInstalledAppCount,
                true, 0);
    }

    public boolean isStartup() {
        return isStartUp;
    }

    public boolean uninstallPackageAsUser(String pkgName, int userId) {
        return Boolean.TRUE.equals(callWithReconnect("uninstallPackageAsUser",
                service -> service.uninstallPackageAsUser(pkgName, userId),
                false, false));
    }

    public boolean uninstallPackage(String pkgName) {
        return Boolean.TRUE.equals(callWithReconnect("uninstallPackage",
                service -> service.uninstallPackage(pkgName),
                false, false));
    }

    public Resources getResources(String pkg) throws Resources.NotFoundException {
        InstalledAppInfo installedAppInfo = getInstalledAppInfo(pkg, 0);
        if (installedAppInfo != null && context != null
                && mirror.android.content.res.AssetManager.ctor != null) {
            AssetManager assets = mirror.android.content.res.AssetManager.ctor.newInstance();
            if (assets != null && mirror.android.content.res.AssetManager.addAssetPath != null) {
                mirror.android.content.res.AssetManager.addAssetPath.call(assets, installedAppInfo.apkPath);
                Resources hostRes = context.getResources();
                return new Resources(assets, hostRes.getDisplayMetrics(), hostRes.getConfiguration());
            }
        }
        throw new Resources.NotFoundException(pkg);
    }

    public synchronized ActivityInfo resolveActivityInfo(Intent intent, int userId) {
        ActivityInfo activityInfo = null;
        if (intent.getComponent() == null) {
            ResolveInfo resolveInfo = VPackageManager.get().resolveIntent(intent, intent.getType(), 0, userId);
            if (resolveInfo != null && resolveInfo.activityInfo != null) {
                activityInfo = resolveInfo.activityInfo;
                intent.setClassName(activityInfo.packageName, activityInfo.name);
            }
        } else {
            activityInfo = resolveActivityInfo(intent.getComponent(), userId);
        }
        if (activityInfo != null) {
            if (activityInfo.targetActivity != null) {
                ComponentName componentName = new ComponentName(activityInfo.packageName, activityInfo.targetActivity);
                activityInfo = VPackageManager.get().getActivityInfo(componentName, 0, userId);
                intent.setComponent(componentName);
            }
        }
        return activityInfo;
    }

    public ActivityInfo resolveActivityInfo(ComponentName componentName, int userId) {
        return VPackageManager.get().getActivityInfo(componentName, 0, userId);
    }

    public ServiceInfo resolveServiceInfo(Intent intent, int userId) {
        ServiceInfo serviceInfo = null;
        ResolveInfo resolveInfo = VPackageManager.get().resolveService(intent, intent.getType(), 0, userId);
        if (resolveInfo != null) {
            serviceInfo = resolveInfo.serviceInfo;
        }
        return serviceInfo;
    }

    public void killApp(String pkg, int userId) {
        VActivityManager.get().killAppByPkg(pkg, userId);
    }

    public void killAllApps() {
        VActivityManager.get().killAllApps();
    }

    public List<InstalledAppInfo> getInstalledApps(int flags) {
        return callWithReconnect("getInstalledApps",
                service -> service.getInstalledApps(flags),
                true, Collections.emptyList());
    }

    public List<InstalledAppInfo> getInstalledAppsAsUser(int userId, int flags) {
        return callWithReconnect("getInstalledAppsAsUser",
                service -> service.getInstalledAppsAsUser(userId, flags),
                true, Collections.emptyList());
    }

    public void clearAppRequestListener() {
        callWithReconnect("clearAppRequestListener", service -> {
            service.clearAppRequestListener();
            return null;
        }, false, null);
    }

    public void scanApps() {
        callWithReconnect("scanApps", service -> {
            service.scanApps();
            return null;
        }, false, null);
    }

    public IAppRequestListener getAppRequestListener() {
        return callWithReconnect("getAppRequestListener",
                IAppManager::getAppRequestListener,
                true, null);
    }

    public void setAppRequestListener(final AppRequestListener listener) {
        final IAppRequestListener inner = new IAppRequestListener.Stub() {
            @Override
            public void onRequestInstall(final String path) {
                VirtualRuntime.getUIHandler().post(new Runnable() {
                    @Override
                    public void run() {
                        listener.onRequestInstall(path);
                    }
                });
            }

            @Override
            public void onRequestUninstall(final String pkg) {
                VirtualRuntime.getUIHandler().post(new Runnable() {
                    @Override
                    public void run() {
                        listener.onRequestUninstall(pkg);
                    }
                });
            }
        };
        callWithReconnect("setAppRequestListener", service -> {
            service.setAppRequestListener(inner);
            return null;
        }, false, null);
    }

    public boolean isPackageLaunched(int userId, String packageName) {
        return Boolean.TRUE.equals(callWithReconnect("isPackageLaunched",
                service -> service.isPackageLaunched(userId, packageName),
                true, false));
    }

    public void setPackageHidden(int userId, String packageName, boolean hidden) {
        callWithReconnect("setPackageHidden", service -> {
            service.setPackageHidden(userId, packageName, hidden);
            return null;
        }, false, null);
    }

    public boolean installPackageAsUser(int userId, String packageName) {
        return Boolean.TRUE.equals(callWithReconnect("installPackageAsUser",
                service -> service.installPackageAsUser(userId, packageName),
                true, false));
    }

    public boolean isAppInstalledAsUser(int userId, String packageName) {
        return Boolean.TRUE.equals(callWithReconnect("isAppInstalledAsUser",
                service -> service.isAppInstalledAsUser(userId, packageName),
                true, false));
    }

    public int[] getPackageInstalledUsers(String packageName) {
        return callWithReconnect("getPackageInstalledUsers",
                service -> service.getPackageInstalledUsers(packageName),
                true, new int[0]);
    }

    public abstract static class PackageObserver extends IPackageObserver.Stub {
    }

    public void registerObserver(IPackageObserver observer) {
        callWithReconnect("registerObserver", service -> {
            service.registerObserver(observer);
            return null;
        }, true, null);
    }

    public void unregisterObserver(IPackageObserver observer) {
        callWithReconnect("unregisterObserver", service -> {
            service.unregisterObserver(observer);
            return null;
        }, true, null);
    }

    public boolean isOutsideInstalled(String packageName) {
        try {
            return unHookPackageManager.getApplicationInfo(packageName, 0) != null;
        } catch (PackageManager.NameNotFoundException e) {
            // Ignore
        }
        return false;
    }


    public int getSystemPid() {
        return systemPid;
    }

    /**
     * Process type
     */
    private enum ProcessType {
        /**
         * Server process
         */
        Server,
        /**
         * Virtual app process
         */
        VAppClient,
        /**
         * Main process
         */
        Main,
        /**
         * Child process
         */
        CHILD
    }

    public interface AppRequestListener {
        void onRequestInstall(String path);

        void onRequestUninstall(String pkg);
    }

    public interface OnEmitShortcutListener {
        Bitmap getIcon(Bitmap originIcon);

        String getName(String originName);
    }

    public static abstract class VirtualInitializer {
        public void onMainProcess() {
        }

        public void onVirtualProcess() {
        }

        public void onServerProcess() {
        }

        public void onChildProcess() {
        }
    }
}
