package com.lody.virtual.server.am;

import android.app.ActivityManager;
import android.app.IServiceConnection;
import android.app.IStopUserCallback;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;

import com.lody.virtual.GmsSupport;
import com.lody.virtual.client.IVClient;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.env.SpecialComponentList;
import com.lody.virtual.client.ipc.ProviderCall;
import com.lody.virtual.client.ipc.VNotificationManager;
import com.lody.virtual.client.stub.VASettings;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.SystemAppCompatibility;
import com.lody.virtual.helper.collection.ArrayMap;
import com.lody.virtual.helper.collection.SparseArray;
import com.lody.virtual.helper.compat.ActivityManagerCompat;
import com.lody.virtual.helper.compat.ApplicationThreadCompat;
import com.lody.virtual.helper.compat.BundleCompat;
import com.lody.virtual.helper.compat.ContentProviderCompat;
import com.lody.virtual.helper.compat.IApplicationThreadCompat;
import com.lody.virtual.helper.utils.ComponentUtils;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.os.VBinder;
import com.lody.virtual.os.VUserHandle;
import com.lody.virtual.remote.AppTaskInfo;
import com.lody.virtual.remote.BadgerInfo;
import com.lody.virtual.remote.PendingIntentData;
import com.lody.virtual.remote.PendingResultData;
import com.lody.virtual.remote.VParceledListSlice;
import com.lody.virtual.server.interfaces.IActivityManager;
import com.lody.virtual.server.interfaces.IProcessObserver;
import com.lody.virtual.server.interfaces.IUiCallback;
import com.lody.virtual.server.pm.PackageCacheManager;
import com.lody.virtual.server.pm.PackageSetting;
import com.lody.virtual.server.pm.VAppManagerService;
import com.lody.virtual.server.pm.VPackageManagerService;
import com.lody.virtual.server.secondary.BinderDelegateService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import mirror.android.app.IServiceConnectionO;

import static android.os.Process.killProcess;
import static com.lody.virtual.os.VBinder.getCallingPid;
import static com.lody.virtual.os.VUserHandle.getUserId;

/**
 * @author Lody
 */
public class VActivityManagerService implements IActivityManager {

    private static final boolean BROADCAST_NOT_STARTED_PKG = false;

    private static final AtomicReference<VActivityManagerService> sService = new AtomicReference<>();
    private static final String TAG = VActivityManagerService.class.getSimpleName();
    private final SparseArray<ProcessRecord> mPidsSelfLocked = new SparseArray<ProcessRecord>();
    private final ActivityStack mMainStack = new ActivityStack(this);
    private final Set<ServiceRecord> mHistory = new HashSet<ServiceRecord>();
    private final ProcessMap<ProcessRecord> mProcessNames = new ProcessMap<ProcessRecord>();
    private final PendingIntents mPendingIntents = new PendingIntents();
    private final Object mLaunchDiagnosticsLock = new Object();
    private final Map<String, Bundle> mLaunchDiagnostics = new HashMap<>();
    private final Map<String, IUiCallback> mPendingLaunchCallbacks = new HashMap<>();
    private Bundle mLastGlobalLaunchDiagnostic;
    private ActivityManager am = VirtualCore.get().getContext() != null
            ? (ActivityManager) VirtualCore.get().getContext().getSystemService(Context.ACTIVITY_SERVICE)
            : null;
    private NotificationManager nm = VirtualCore.get().getContext() != null
            ? (NotificationManager) VirtualCore.get().getContext().getSystemService(Context.NOTIFICATION_SERVICE)
            : null;

    public static VActivityManagerService get() {
        return sService.get();
    }

    public static void systemReady(Context context) {
        new VActivityManagerService().onCreate(context);
    }

    private static ServiceInfo resolveServiceInfo(Intent service, int userId) {
        if (service != null) {
            ServiceInfo serviceInfo = VirtualCore.get().resolveServiceInfo(service, userId);
            if (serviceInfo == null && service.getComponent() != null) {
                String pkg = service.getComponent().getPackageName();
                if (GmsSupport.isGmsPackage(pkg)) {
                    try {
                        if (!VirtualCore.get().isAppInstalledAsUser(userId, pkg)) {
                            GmsSupport.installGoogleService(userId);
                            serviceInfo = VirtualCore.get().resolveServiceInfo(service, userId);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (serviceInfo != null) {
                return serviceInfo;
            }
        }
        return null;
    }

    public void onCreate(Context context) {
        if (context != null) {
            if (am == null) {
                am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            }
            if (nm == null) {
                nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            }
        }
        AttributeCache.init(context);
        PackageManager pm = context.getPackageManager();
        PackageInfo packageInfo = null;
        try {
            packageInfo = pm.getPackageInfo(context.getPackageName(),
                    PackageManager.GET_ACTIVITIES | PackageManager.GET_PROVIDERS | PackageManager.GET_META_DATA);
        } catch (PackageManager.NameNotFoundException e) {
            e.printStackTrace();
        }

        if (packageInfo == null) {
            com.lody.virtual.helper.SubsystemState.markFailed(
                    com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_PROCESS_MANAGER,
                    "VActivityManagerService",
                    "Unable to find host PackageInfo for " + context.getPackageName());
            throw new RuntimeException("Unable to found PackageInfo : " + context.getPackageName());
        }
        sService.set(this);
        com.lody.virtual.helper.SubsystemState.markInitialized(
                com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_PROCESS_MANAGER,
                "VActivityManagerService",
                "Virtual process manager initialized.");

    }


    @Override
    public int startActivity(Intent intent, ActivityInfo info, IBinder resultTo, Bundle options, String resultWho, int requestCode, int userId) {
        if (intent != null && info != null) {
            registerPendingLaunchCallback(intent, info.packageName, userId);
        }
        synchronized (this) {
            return mMainStack.startActivityLocked(userId, intent, info, resultTo, options, resultWho, requestCode);
        }
    }

    @Override
    public Bundle prepareStartActivity(Intent intent, ActivityInfo info, IBinder resultTo, Bundle options, String resultWho, int requestCode, int userId) {
        if (intent != null && info != null) {
            Diagnostics.beginLaunchTimeline(info.packageName, userId, TAG, "prepareStartActivity");
            registerPendingLaunchCallback(intent, info.packageName, userId);

            Diagnostics.recordLaunchStage(info.packageName, userId,
                    Diagnostics.LaunchStage.COMPATIBILITY_CHECK, TAG, "Checking system-app compatibility");
            PackageInfo pkgInfo = null;
            VPackageManagerService pms = VPackageManagerService.get();
            if (pms != null) {
                try {
                    int flags = PackageManager.GET_ACTIVITIES
                            | PackageManager.GET_PROVIDERS
                            | PackageManager.GET_PERMISSIONS
                            | PackageManager.GET_META_DATA;
                    pkgInfo = pms.getPackageInfo(info.packageName, flags, userId);
                } catch (Throwable ignored) {
                }
            }
            PackageManager hostPm = null;
            try {
                VirtualCore core = VirtualCore.get();
                hostPm = core != null ? core.getUnHookPackageManager() : null;
            } catch (Throwable ignored) {
            }
            SystemAppCompatibility.CompatibilityReport compat =
                    SystemAppCompatibility.evaluate(pkgInfo, info.applicationInfo, hostPm);
            if (compat != null && !compat.supported) {
                String detail = compat.formatDiagnosticMessage();
                Diagnostics.recordForPackage(Diagnostics.SYSTEM_APP_UNSUPPORTED, TAG,
                        info.packageName, userId, compat.summary, detail);
                reportLaunchDiagnostic(info.packageName, userId, Diagnostics.SYSTEM_APP_UNSUPPORTED, detail);
                Bundle aborted = new Bundle();
                Diagnostics.writeErrorToBundle(aborted, Diagnostics.SYSTEM_APP_UNSUPPORTED, detail);
                String timeline = Diagnostics.formatLaunchTimelineSummary(info.packageName, userId);
                if (timeline != null && !timeline.isEmpty()) {
                    aborted.putString(Diagnostics.EXTRA_TIMELINE, timeline);
                }
                aborted.putInt("result", ActivityManagerCompat.START_ABORTED);
                return aborted;
            }
        }
        synchronized (this) {
            Bundle res = mMainStack.prepareStartActivityLocked(userId, intent, info, resultTo, options, resultWho, requestCode);
            if (res != null && info != null && !res.containsKey(Diagnostics.EXTRA_TIMELINE)) {
                String timeline = Diagnostics.formatLaunchTimelineSummary(info.packageName, userId);
                if (timeline != null && !timeline.isEmpty()) {
                    res.putString(Diagnostics.EXTRA_TIMELINE, timeline);
                }
            }
            return res;
        }
    }

    @Override
    public int startActivities(Intent[] intents, String[] resolvedTypes, IBinder token, Bundle options, int userId) {
        if (intents == null || intents.length == 0) {
            return ActivityManagerCompat.START_INTENT_NOT_RESOLVED;
        }
        synchronized (this) {
            ActivityInfo[] infos = new ActivityInfo[intents.length];
            for (int i = 0; i < intents.length; i++) {
                ActivityInfo ai = intents[i] != null ? VirtualCore.get().resolveActivityInfo(intents[i], userId) : null;
                if (ai == null) {
                    Diagnostics.record(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, TAG,
                            "Unable to resolve activity at index " + i + " for user " + userId, (String) null);
                    return ActivityManagerCompat.START_INTENT_NOT_RESOLVED;
                }
                infos[i] = ai;

            }
            return mMainStack.startActivitiesLocked(userId, intents, infos, resolvedTypes, token, options);
        }
    }

    @Override
    public String getPackageForIntentSender(IBinder binder) {
        PendingIntentData data = mPendingIntents.getPendingIntent(binder);
        if (data != null) {
            return data.creator;
        }
        return null;
    }


    @Override
    public PendingIntentData getPendingIntent(IBinder binder) {
        return mPendingIntents.getPendingIntent(binder);
    }

    @Override
    public void addPendingIntent(IBinder binder, String creator) {
        mPendingIntents.addPendingIntent(binder, creator);
    }

    @Override
    public void removePendingIntent(IBinder binder) {
        mPendingIntents.removePendingIntent(binder);
    }

    @Override
    public int getSystemPid() {
        return VirtualCore.get().myUid();
    }

    @Override
    public void onActivityCreated(ComponentName component, ComponentName caller, IBinder token, Intent intent, String affinity, int taskId, int launchMode, int flags) {
        int pid = Binder.getCallingPid();
        ProcessRecord targetApp;
        synchronized (mPidsSelfLocked) {
            targetApp = findProcessLocked(pid);
        }
        if (targetApp != null) {
            String pkg = targetApp.info != null ? targetApp.info.packageName : (component != null ? component.getPackageName() : null);
            Diagnostics.recordLaunchStage(pkg, targetApp.userId, Diagnostics.LaunchStage.ACTIVITY_CREATED,
                    TAG, component != null ? component.getClassName() : null);
            mMainStack.onActivityCreated(targetApp, component, caller, token, intent, affinity, taskId, launchMode, flags);
        }
    }

    @Override
    public void onActivityResumed(int userId, IBinder token) {
        String pkg = mMainStack.getPackageForToken(userId, token);
        mMainStack.onActivityResumed(userId, token);
        if (pkg != null) {
            Diagnostics.recordLaunchStage(pkg, userId, Diagnostics.LaunchStage.ACTIVITY_RESUMED, TAG, pkg);
            notifyPendingLaunchOpened(pkg, userId);
        }
    }

    @Override
    public boolean onActivityDestroyed(int userId, IBinder token) {
        ActivityRecord r = mMainStack.onActivityDestroyed(userId, token);
        return r != null;
    }

    @Override
    public AppTaskInfo getTaskInfo(int taskId) {
        return mMainStack.getTaskInfo(taskId);
    }

    @Override
    public String getPackageForToken(int userId, IBinder token) {
        return mMainStack.getPackageForToken(userId, token);
    }

    @Override
    public ComponentName getActivityClassForToken(int userId, IBinder token) {
        return mMainStack.getActivityClassForToken(userId, token);
    }

    private static boolean isProcessAlive(ProcessRecord app) {
        if (app == null || app.dead || app.client == null) {
            return false;
        }
        try {
            IBinder binder = app.client.asBinder();
            return binder != null && binder.isBinderAlive();
        } catch (Throwable ignored) {
            return false;
        }
    }

    void handleClientDead(ProcessRecord record, Throwable cause) {
        if (record == null) {
            return;
        }
        VLog.w(TAG, "Client Binder failure for process=%s pid=%d: %s",
                record.processName, record.pid, cause != null ? cause.getClass().getSimpleName() : "dead");
        onProcessDead(record);
    }

    private void processDead(ProcessRecord record) {
        synchronized (mHistory) {
            Iterator<ServiceRecord> iterator = mHistory.iterator();
            while (iterator.hasNext()) {
                ServiceRecord r = iterator.next();
                if (r.process != null && (r.process == record || r.process.pid == record.pid)) {
                    iterator.remove();
                }
            }
            mMainStack.processDied(record);
        }
    }


    @Override
    public IBinder acquireProviderClient(int userId, ProviderInfo info) {
        ProcessRecord callerApp;
        synchronized (mPidsSelfLocked) {
            callerApp = findProcessLocked(getCallingPid());
        }
        if (callerApp == null) {
            throw new SecurityException("Who are you?");
        }
        String processName = info.processName;
        for (int attempt = 0; attempt < 2; attempt++) {
            ProcessRecord r;
            synchronized (this) {
                r = startProcessIfNeedLocked(processName, userId, info.packageName);
            }
            if (!isProcessAlive(r)) {
                if (r != null) {
                    onProcessDead(r);
                }
                continue;
            }
            try {
                return r.client.acquireProviderClient(info);
            } catch (RemoteException e) {
                handleClientDead(r, e);
            }
        }
        return null;
    }

    @Override
    public ComponentName getCallingActivity(int userId, IBinder token) {
        return mMainStack.getCallingActivity(userId, token);
    }

    @Override
    public String getCallingPackage(int userId, IBinder token) {
        return mMainStack.getCallingPackage(userId, token);
    }

    private void addRecord(ServiceRecord r) {
        mHistory.add(r);
    }

    private ServiceRecord findRecordLocked(int userId, ServiceInfo serviceInfo) {
        synchronized (mHistory) {
            for (ServiceRecord r : mHistory) {
                // If service is not created, and bindService with the flag that is
                // not BIND_AUTO_CREATE, r.process is null
                if ((r.process == null || r.process.userId == userId)
                        && ComponentUtils.isSameComponent(serviceInfo, r.serviceInfo)) {
                    return r;
                }
            }
            return null;
        }
    }

    private ServiceRecord findRecordLocked(IServiceConnection connection) {
        synchronized (mHistory) {
            for (ServiceRecord r : mHistory) {
                if (r.containConnection(connection)) {
                    return r;
                }
            }
            return null;
        }
    }


    @Override
    public ComponentName startService(IBinder caller, Intent service, String resolvedType, int userId) {
        synchronized (this) {
            return startServiceCommon(service, true, userId);
        }
    }

    private ComponentName startServiceCommon(Intent service,
                                             boolean scheduleServiceArgs, int userId) {
        ServiceInfo serviceInfo = resolveServiceInfo(service, userId);
        if (serviceInfo == null) {
            return null;
        }
        ProcessRecord targetApp = startProcessIfNeedLocked(ComponentUtils.getProcessName(serviceInfo),
                userId,
                serviceInfo.packageName);

        if (!isProcessAlive(targetApp)) {
            if (targetApp != null) {
                onProcessDead(targetApp);
            }
            VLog.e(TAG, "Unable to start new Process for : " + ComponentUtils.toComponentName(serviceInfo));
            return null;
        }
        IInterface appThread = targetApp.appThread;
        ServiceRecord r = findRecordLocked(userId, serviceInfo);
        boolean createdNew = false;
        if (r == null) {
            r = new ServiceRecord();
            r.startId = 0;
            r.activeSince = SystemClock.elapsedRealtime();
            r.process = targetApp;
            r.serviceInfo = serviceInfo;
            try {
                IApplicationThreadCompat.scheduleCreateService(appThread, r, r.serviceInfo, 0);
            } catch (RemoteException e) {
                handleClientDead(targetApp, e);
                return null;
            }
            synchronized (mHistory) {
                addRecord(r);
            }
            createdNew = true;
        }
        r.lastActivityTime = SystemClock.uptimeMillis();
        if (scheduleServiceArgs) {
            r.startId++;
            boolean taskRemoved = serviceInfo.applicationInfo != null
                    && serviceInfo.applicationInfo.targetSdkVersion < Build.VERSION_CODES.ECLAIR;
            try {
                IApplicationThreadCompat.scheduleServiceArgs(appThread, r, taskRemoved, r.startId, 0, service);
            } catch (RemoteException e) {
                if (createdNew) {
                    synchronized (mHistory) {
                        mHistory.remove(r);
                    }
                }
                handleClientDead(targetApp, e);
                return null;
            }
        }
        return ComponentUtils.toComponentName(serviceInfo);
    }

    @Override
    public int stopService(IBinder caller, Intent service, String resolvedType, int userId) {
        synchronized (this) {
            ServiceInfo serviceInfo = resolveServiceInfo(service, userId);
            if (serviceInfo == null) {
                return 0;
            }
            ServiceRecord r = findRecordLocked(userId, serviceInfo);
            if (r == null) {
                return 0;
            }
            stopServiceCommon(r, ComponentUtils.toComponentName(serviceInfo));
            return 1;
        }
    }

    @Override
    public boolean stopServiceToken(ComponentName className, IBinder token, int startId, int userId) {
        synchronized (this) {
            ServiceRecord r = (ServiceRecord) token;
            if (r != null && (r.startId == startId || startId == -1)) {
                stopServiceCommon(r, className);
                return true;
            }

            return false;
        }
    }

    private void stopServiceCommon(ServiceRecord r, ComponentName className) {
        RemoteException clientError = null;
        for (ServiceRecord.IntentBindRecord bindRecord : r.bindings) {
            for (IServiceConnection connection : bindRecord.connections) {
                // Report to all of the connections that the service is no longer
                // available.
                try {
                    if (Build.VERSION.SDK_INT >= 26) {
                        IServiceConnectionO.connected.call(connection, className, null, true);
                    } else {
                        connection.connected(className, null);
                    }
                } catch (RemoteException e) {
                    e.printStackTrace();
                }
            }
            if (r.process != null && r.process.appThread != null) {
                try {
                    IApplicationThreadCompat.scheduleUnbindService(r.process.appThread, r, bindRecord.intent);
                } catch (RemoteException e) {
                    clientError = e;
                }
            }
        }
        if (r.process != null && r.process.appThread != null) {
            try {
                IApplicationThreadCompat.scheduleStopService(r.process.appThread, r);
            } catch (RemoteException e) {
                clientError = e;
            }
        }
        synchronized (mHistory) {
            mHistory.remove(r);
        }
        if (clientError != null && r.process != null) {
            handleClientDead(r.process, clientError);
        }
    }

    @Override
    public int bindService(IBinder caller, IBinder token, Intent service, String resolvedType,
                           IServiceConnection connection, int flags, int userId) {
        synchronized (this) {
            ServiceInfo serviceInfo = resolveServiceInfo(service, userId);
            if (serviceInfo == null) {
                return 0;
            }
            ServiceRecord r = findRecordLocked(userId, serviceInfo);
            boolean firstLaunch = r == null;
            if (firstLaunch) {
                if ((flags & Context.BIND_AUTO_CREATE) != 0) {
                    startServiceCommon(service, false, userId);
                    r = findRecordLocked(userId, serviceInfo);
                }
            }
            if (r == null) {
                return 0;
            }
            ServiceRecord.IntentBindRecord boundRecord = r.peekBinding(service);

            if (boundRecord != null && boundRecord.binder != null && boundRecord.binder.isBinderAlive()) {
                if (boundRecord.doRebind && r.process != null && r.process.appThread != null) {
                    try {
                        IApplicationThreadCompat.scheduleBindService(r.process.appThread, r, service, true, 0);
                    } catch (RemoteException e) {
                        handleClientDead(r.process, e);
                        return 0;
                    }
                }
                ComponentName componentName = new ComponentName(r.serviceInfo.packageName, r.serviceInfo.name);
                connectService(connection, componentName, boundRecord, false);
            } else {
                if (r.process == null || r.process.appThread == null) {
                    return 0;
                }
                try {
                    IApplicationThreadCompat.scheduleBindService(r.process.appThread, r, service, false, 0);
                } catch (RemoteException e) {
                    handleClientDead(r.process, e);
                    return 0;
                }
            }
            r.lastActivityTime = SystemClock.uptimeMillis();
            r.addToBoundIntent(service, connection);
            return 1;
        }
    }


    @Override
    public boolean unbindService(IServiceConnection connection, int userId) {
        synchronized (this) {
            ServiceRecord r = findRecordLocked(connection);
            if (r == null) {
                return false;
            }

            RemoteException clientError = null;
            for (ServiceRecord.IntentBindRecord bindRecord : r.bindings) {
                if (!bindRecord.containConnection(connection)) {
                    continue;
                }
                bindRecord.removeConnection(connection);
                if (r.process != null && r.process.appThread != null) {
                    try {
                        IApplicationThreadCompat.scheduleUnbindService(r.process.appThread, r, bindRecord.intent);
                    } catch (RemoteException e) {
                        clientError = e;
                    }
                }
            }

            if (r.startId <= 0 && r.getConnectionCount() <= 0) {
                if (r.process != null && r.process.appThread != null) {
                    try {
                        IApplicationThreadCompat.scheduleStopService(r.process.appThread, r);
                    } catch (RemoteException e) {
                        clientError = e;
                    }
                }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
                    synchronized (mHistory) {
                        mHistory.remove(r);
                    }
                }
            }
            if (clientError != null && r.process != null) {
                handleClientDead(r.process, clientError);
            }
            return true;
        }
    }

    @Override
    public void unbindFinished(IBinder token, Intent service, boolean doRebind, int userId) {
        synchronized (this) {
            ServiceRecord r = (ServiceRecord) token;
            if (r != null) {
                ServiceRecord.IntentBindRecord boundRecord = r.peekBinding(service);
                if (boundRecord != null) {
                    boundRecord.doRebind = doRebind;
                }
            }
        }
    }


    @Override
    public boolean isVAServiceToken(IBinder token) {
        return token instanceof ServiceRecord;
    }


    @Override
    public void serviceDoneExecuting(IBinder token, int type, int startId, int res, int userId) {
        synchronized (this) {
            ServiceRecord r = (ServiceRecord) token;
            if (r == null) {
                return;
            }
            if (ActivityManagerCompat.SERVICE_DONE_EXECUTING_STOP == type) {
                mHistory.remove(r);
            }
        }
    }

    @Override
    public IBinder peekService(Intent service, String resolvedType, int userId) {
        synchronized (this) {
            ServiceInfo serviceInfo = resolveServiceInfo(service, userId);
            if (serviceInfo == null) {
                return null;
            }
            ServiceRecord r = findRecordLocked(userId, serviceInfo);
            if (r != null) {
                ServiceRecord.IntentBindRecord boundRecord = r.peekBinding(service);
                if (boundRecord != null) {
                    return boundRecord.binder;
                }
            }
            return null;
        }
    }

    @Override
    public void publishService(IBinder token, Intent intent, IBinder service, int userId) {
        synchronized (this) {
            ServiceRecord r = (ServiceRecord) token;
            if (r != null) {
                ServiceRecord.IntentBindRecord boundRecord = r.peekBinding(intent);
                if (boundRecord != null) {
                    boundRecord.binder = service;
                    for (IServiceConnection conn : boundRecord.connections) {
                        ComponentName component = ComponentUtils.toComponentName(r.serviceInfo);
                        connectService(conn, component, boundRecord, false);
                    }
                }
            }
        }
    }

    private void connectService(IServiceConnection conn, ComponentName component, ServiceRecord.IntentBindRecord r, boolean dead) {
        try {
            BinderDelegateService delegateService = new BinderDelegateService(component, r.binder);
            if (Build.VERSION.SDK_INT >= 26) {
                IServiceConnectionO.connected.call(conn, component, delegateService, dead);
            } else {
                conn.connected(component, delegateService);
            }
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    @Override
    public VParceledListSlice<ActivityManager.RunningServiceInfo> getServices(int maxNum, int flags, int userId) {
        synchronized (mHistory) {
            List<ActivityManager.RunningServiceInfo> services = new ArrayList<>(mHistory.size());
            for (ServiceRecord r : mHistory) {
                if (r.process.userId != userId) {
                    continue;
                }
                ActivityManager.RunningServiceInfo info = new ActivityManager.RunningServiceInfo();
                info.uid = r.process.vuid;
                info.pid = r.process.pid;
                ProcessRecord processRecord = findProcessLocked(r.process.pid);
                if (processRecord != null) {
                    info.process = processRecord.processName;
                    info.clientPackage = processRecord.info.packageName;
                }
                info.activeSince = r.activeSince;
                info.lastActivityTime = r.lastActivityTime;
                info.clientCount = r.getClientCount();
                info.service = ComponentUtils.toComponentName(r.serviceInfo);
                info.started = r.startId > 0;
                services.add(info);
            }
            return new VParceledListSlice<>(services);
        }
    }

    @Override
    public void setServiceForeground(ComponentName className, IBinder token, int id, Notification notification,
                                     boolean removeNotification, int userId) {
        ServiceRecord r = (ServiceRecord) token;
        if (r != null) {
            if (id != 0) {
                if (notification == null) {
                    throw new IllegalArgumentException("null notification");
                }
                if (r.foregroundId != id) {
                    if (r.foregroundId != 0) {
                        cancelNotification(userId, r.foregroundId, r.serviceInfo.packageName);
                    }
                    r.foregroundId = id;
                }
                r.foregroundNoti = notification;
                postNotification(userId, id, r.serviceInfo.packageName, notification);
            } else {
                if (removeNotification) {
                    cancelNotification(userId, r.foregroundId, r.serviceInfo.packageName);
                    r.foregroundId = 0;
                    r.foregroundNoti = null;
                }
            }
        }
    }

    private void cancelNotification(int userId, int id, String pkg) {
        id = VNotificationManager.get().dealNotificationId(id, pkg, null, userId);
        String tag = VNotificationManager.get().dealNotificationTag(id, pkg, null, userId);
        nm.cancel(tag, id);
    }

    private void postNotification(int userId, int id, String pkg, Notification notification) {
        id = VNotificationManager.get().dealNotificationId(id, pkg, null, userId);
        String tag = VNotificationManager.get().dealNotificationTag(id, pkg, null, userId);
//        VNotificationManager.get().dealNotification(id, notification, pkg);
        VNotificationManager.get().addNotification(id, tag, pkg, userId);
        try {
            nm.notify(tag, id, notification);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    @Override
    public void processRestarted(String packageName, String processName, int userId) {
        int callingPid = getCallingPid();
        int appId = VAppManagerService.get().getAppId(packageName);
        int uid = VUserHandle.getUid(userId, appId);
        synchronized (this) {
            ProcessRecord app = findProcessLocked(callingPid);
            if (app == null) {
                ApplicationInfo appInfo = VPackageManagerService.get().getApplicationInfo(packageName, 0, userId);
                if (appInfo == null) {
                    String msg = "processRestarted: ApplicationInfo not found for " + packageName + " (userId=" + userId + ")";
                    Diagnostics.recordForPackage(Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG, packageName, userId, msg, (String) null);
                    reportLaunchDiagnostic(packageName, userId, Diagnostics.VIRTUAL_PROCESS_START_FAILED, msg);
                    return;
                }
                appInfo.flags |= ApplicationInfo.FLAG_HAS_CODE;
                String stubProcessName = getProcessName(callingPid);
                int vpid = parseVPid(stubProcessName);
                if (vpid != -1) {
                    performStartProcessLocked(uid, vpid, appInfo, processName);
                } else {
                    String msg = "processRestarted: Unable to resolve vpid for process " + stubProcessName;
                    Diagnostics.recordForPackage(Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG, packageName, userId, msg, (String) null);
                    reportLaunchDiagnostic(packageName, userId, Diagnostics.VIRTUAL_PROCESS_START_FAILED, msg);
                }
            }
        }
    }

    private int parseVPid(String stubProcessName) {
        String prefix = VirtualCore.get().getHostPkg() + ":p";
        if (stubProcessName != null && stubProcessName.startsWith(prefix)) {
            try {
                return Integer.parseInt(stubProcessName.substring(prefix.length()));
            } catch (NumberFormatException e) {
                // ignore
            }
        }
        return -1;
    }


    private String getProcessName(int pid) {
        List<ActivityManager.RunningAppProcessInfo> running = am != null ? am.getRunningAppProcesses() : null;
        if (running == null) {
            return null;
        }
        for (ActivityManager.RunningAppProcessInfo info : running) {
            if (info.pid == pid) {
                return info.processName;
            }
        }
        return null;
    }


    private boolean attachClient(int pid, final IBinder clientBinder) {
        return attachClient(null, pid, clientBinder);
    }

    private boolean attachClient(ProcessRecord targetApp, int pid, final IBinder clientBinder) {
        final IVClient client = IVClient.Stub.asInterface(clientBinder);
        if (client == null) {
            String reason = "attachClient: IVClient binder null for pid=" + pid;
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG, reason, (String) null);
            if (targetApp != null && targetApp.info != null) {
                Diagnostics.recordForPackage(Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG,
                        targetApp.info.packageName, targetApp.userId, reason, (String) null);
            }
            killProcess(pid);
            return false;
        }
        IInterface thread = null;
        Throwable appThreadErr = null;
        IBinder appThreadBinder = null;
        boolean gotAppThreadBinder = false;
        try {
            appThreadBinder = client.getAppThread();
            gotAppThreadBinder = (appThreadBinder != null);
            if (appThreadBinder != null) {
                thread = ApplicationThreadCompat.asInterface(appThreadBinder);
            }
        } catch (RemoteException e) {
            appThreadErr = e;
        }
        if (thread == null) {
            String reason;
            if (appThreadErr != null) {
                reason = "attachClient: client.getAppThread() threw "
                        + appThreadErr.getClass().getSimpleName()
                        + " for pid=" + pid + ": " + appThreadErr.getMessage();
            } else if (!gotAppThreadBinder) {
                reason = "attachClient: client.getAppThread() returned null binder for pid=" + pid
                        + " (stub mainThread/getApplicationThread unavailable)";
            } else {
                reason = "attachClient: ApplicationThreadCompat.asInterface returned null for pid=" + pid
                        + " (" + ApplicationThreadCompat.describeResolutionFailure(appThreadBinder) + ")";
            }
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG, reason, appThreadErr);
            if (targetApp != null && targetApp.info != null) {
                Diagnostics.recordForPackage(Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG,
                        targetApp.info.packageName, targetApp.userId, reason, appThreadErr);
            }
            killProcess(pid);
            return false;
        }
        ProcessRecord app = targetApp;
        if (app == null) {
            try {
                IBinder token = client.getToken();
                if (token instanceof ProcessRecord) {
                    app = (ProcessRecord) token;
                }
            } catch (RemoteException e) {
                Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG,
                        "attachClient: getToken failed for pid=" + pid, e);
            }
        }
        if (app == null) {
            String reason = "attachClient: ProcessRecord could not be resolved for pid=" + pid;
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG, reason, (String) null);
            killProcess(pid);
            return false;
        }
        try {
            final ProcessRecord record = app;
            clientBinder.linkToDeath(new IBinder.DeathRecipient() {
                @Override
                public void binderDied() {
                    clientBinder.unlinkToDeath(this, 0);
                    onProcessDead(record);
                }
            }, 0);
        } catch (RemoteException e) {
            VLog.w(TAG, "linkToDeath failed for pid=%d: %s", pid, e.getMessage());
        }
        ProcessRecord staleByName;
        ProcessRecord staleByPid;
        synchronized (mPidsSelfLocked) {
            synchronized (mProcessNames) {
                staleByName = mProcessNames.get(app.processName, app.vuid);
                staleByPid = mPidsSelfLocked.get(pid);
            }
        }
        if (staleByName != null && staleByName != app) {
            onProcessDead(staleByName);
        }
        if (staleByPid != null && staleByPid != app && staleByPid != staleByName) {
            onProcessDead(staleByPid);
        }
        app.client = client;
        app.appThread = thread;
        app.pid = pid;
        app.dead = false;
        synchronized (mPidsSelfLocked) {
            synchronized (mProcessNames) {
                mProcessNames.put(app.processName, app.vuid, app);
                mPidsSelfLocked.put(app.pid, app);
            }
        }
        if (app.info != null) {
            Diagnostics.recordLaunchStage(app.info.packageName, app.userId,
                    Diagnostics.LaunchStage.CLIENT_ATTACH, TAG,
                    "Attached pid=" + pid + " vpid=" + app.vpid);
        }
        return true;
    }

    void onProcessDead(ProcessRecord record) {
        if (record == null) {
            return;
        }
        synchronized (mPidsSelfLocked) {
            synchronized (mProcessNames) {
                boolean present = false;
                ProcessRecord mapped = mProcessNames.get(record.processName, record.vuid);
                if (mapped == record) {
                    mProcessNames.remove(record.processName, record.vuid);
                    present = true;
                }
                if (record.pid > 0 && mPidsSelfLocked.get(record.pid) == record) {
                    mPidsSelfLocked.remove(record.pid);
                    present = true;
                }
                if (record.dead && !present) {
                    record.lock.open();
                    return;
                }
                record.dead = true;
            }
        }
        processDead(record);
        if (record.info != null && record.info.packageName != null) {
            IUiCallback pending = peekPendingLaunchCallback(record.info.packageName, record.userId);
            if (pending != null) {
                reportLaunchDiagnostic(
                        record.info.packageName,
                        record.userId,
                        Diagnostics.VIRTUAL_PROCESS_START_FAILED,
                        "Virtual process " + record.processName + " terminated before launching " + record.info.packageName
                );
            }
        }
        record.lock.open();
    }

    private void pruneDeadProcessesLocked() {
        List<ProcessRecord> deadRecords = null;
        synchronized (mPidsSelfLocked) {
            synchronized (mProcessNames) {
                for (int i = mPidsSelfLocked.size() - 1; i >= 0; i--) {
                    ProcessRecord r = mPidsSelfLocked.valueAt(i);
                    if (!isProcessAlive(r)) {
                        if (deadRecords == null) {
                            deadRecords = new ArrayList<>();
                        }
                        deadRecords.add(r);
                    }
                }
                ArrayMap<String, SparseArray<ProcessRecord>> map = mProcessNames.getMap();
                for (int i = map.size() - 1; i >= 0; i--) {
                    SparseArray<ProcessRecord> uids = map.valueAt(i);
                    for (int j = uids.size() - 1; j >= 0; j--) {
                        ProcessRecord r = uids.valueAt(j);
                        if (!isProcessAlive(r)) {
                            if (deadRecords == null) {
                                deadRecords = new ArrayList<>();
                            }
                            if (!deadRecords.contains(r)) {
                                deadRecords.add(r);
                            }
                        }
                    }
                }
            }
        }
        if (deadRecords != null) {
            for (ProcessRecord dead : deadRecords) {
                onProcessDead(dead);
            }
        }
    }

    @Override
    public int getFreeStubCount() {
        synchronized (mPidsSelfLocked) {
            return Math.max(0, VASettings.STUB_COUNT - mPidsSelfLocked.size());
        }
    }

    @Override
    public int initProcess(String packageName, String processName, int userId) {
        synchronized (this) {
            ProcessRecord r = startProcessIfNeedLocked(processName, userId, packageName);
            return r != null ? r.vpid : -1;
        }
    }

    ProcessRecord startProcessIfNeedLocked(String processName, int userId, String packageName) {
        pruneDeadProcessesLocked();
        if (getFreeStubCount() < 3) {
            // run GC
            killAllApps();
        }
        PackageSetting ps = PackageCacheManager.getSetting(packageName);
        ApplicationInfo info = VPackageManagerService.get().getApplicationInfo(packageName, 0, userId);
        if (ps == null || info == null) {
            return null;
        }
        if (!ps.isLaunched(userId)) {
            sendFirstLaunchBroadcast(ps, userId);
            ps.setLaunched(userId, true);
            VAppManagerService.get().savePersistenceData();
        }
        int uid = VUserHandle.getUid(userId, ps.appId);
        ProcessRecord app;
        synchronized (mPidsSelfLocked) {
            synchronized (mProcessNames) {
                app = mProcessNames.get(processName, uid);
            }
        }
        if (app != null) {
            if (isProcessAlive(app)) {
                return app;
            }
            onProcessDead(app);
        }
        Set<Integer> failedVpids = null;
        int maxAttempts = Math.min(3, Math.max(1, VASettings.STUB_COUNT));
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            int vpid = queryFreeStubProcessLocked(failedVpids);
            if (vpid == -1) {
                Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                        Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG, packageName, userId,
                        "No free stub process slots left for " + processName, (String) null);
                reportLaunchDiagnostic(packageName, userId, rec.code, rec.toString());
                return null;
            }
            Diagnostics.recordLaunchStage(packageName, userId,
                    Diagnostics.LaunchStage.PROCESS_START, TAG,
                    "Starting process=" + processName + " vpid=" + vpid);
            app = performStartProcessLocked(uid, vpid, info, processName);
            if (app != null) {
                app.pkgList.add(info.packageName);
                return app;
            }
            if (failedVpids == null) {
                failedVpids = new HashSet<>();
            }
            failedVpids.add(vpid);
            Diagnostics.DiagnosticRecord lastPkgErr = Diagnostics.getLastErrorForPackage(packageName);
            if (lastPkgErr != null && lastPkgErr.summary != null
                    && lastPkgErr.summary.contains("not registered in host manifest")) {
                break;
            }
        }
        return null;
    }

    private void sendFirstLaunchBroadcast(PackageSetting ps, int userId) {
        Intent intent = new Intent(Intent.ACTION_PACKAGE_FIRST_LAUNCH, Uri.fromParts("package", ps.packageName, null));
        intent.setPackage(ps.packageName);
        intent.putExtra(Intent.EXTRA_UID, VUserHandle.getUid(userId, ps.appId));
        intent.putExtra("android.intent.extra.user_handle", userId);
        sendBroadcastAsUser(intent, null);
    }


    @Override
    public int getUidByPid(int pid) {
        synchronized (mPidsSelfLocked) {
            ProcessRecord r = findProcessLocked(pid);
            if (r != null) {
                return r.vuid;
            }
        }
        return Process.myUid();
    }

    private ProcessRecord performStartProcessLocked(int vuid, int vpid, ApplicationInfo info, String processName) {
        int userId = getUserId(vuid);
        Context hostContext = VirtualCore.get().getContext();
        VASettings.ensureAuthoritiesInitialized(hostContext);
        String authority = VASettings.getStubAuthority(vpid);
        String manifestError = VASettings.validateStubAuthority(hostContext, authority);
        if (manifestError != null) {
            com.lody.virtual.helper.SubsystemState.markFailed(
                    com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_PROCESS_MANAGER,
                    "VActivityManagerService", manifestError);
            Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                    Diagnostics.PROVIDER_INITIALIZATION_FAILED, TAG, info.packageName, userId,
                    manifestError, (String) null);
            reportLaunchDiagnostic(info.packageName, userId, rec.code, rec.toString());
            return null;
        }

        ProcessRecord app = new ProcessRecord(info, processName, vuid, vpid);
        Bundle extras = new Bundle();
        BundleCompat.putBinder(extras, "_VA_|_binder_", app);
        extras.putInt("_VA_|_vuid_", vuid);
        extras.putString("_VA_|_process_", processName);
        extras.putString("_VA_|_pkg_", info.packageName);

        ContentProviderCompat.CallResult callResult;
        try {
            callResult = ProviderCall.callWithResult(authority, "_VA_|_init_process_", null, extras);
        } catch (Throwable t) {
            app.dead = true;
            app.lock.open();
            com.lody.virtual.helper.SubsystemState.markFailed(
                    com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_PROCESS_MANAGER,
                    "VActivityManagerService",
                    "ProviderCall failed for " + info.packageName + ": " + t.getMessage());
            Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                    Diagnostics.PROVIDER_INITIALIZATION_FAILED, TAG, info.packageName, userId,
                    "ProviderCall failed for authority=" + authority + " pkg=" + info.packageName, t);
            reportLaunchDiagnostic(info.packageName, userId, rec.code, rec.toString());
            return null;
        }
        Bundle res = callResult != null ? callResult.bundle : null;
        if (callResult == null || !callResult.isSuccess() || res == null) {
            app.dead = true;
            app.lock.open();
            String reason = callResult != null && callResult.failureReason != null
                    ? callResult.failureReason
                    : ("ProviderCall returned null for authority=" + authority + " pkg=" + info.packageName);
            Throwable cause = callResult != null ? callResult.error : null;
            com.lody.virtual.helper.SubsystemState.markFailed(
                    com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_PROCESS_MANAGER,
                    "VActivityManagerService", reason);
            Diagnostics.DiagnosticRecord rec = cause != null
                    ? Diagnostics.recordForPackage(Diagnostics.PROVIDER_INITIALIZATION_FAILED, TAG,
                    info.packageName, userId, reason + " pkg=" + info.packageName, cause)
                    : Diagnostics.recordForPackage(Diagnostics.PROVIDER_INITIALIZATION_FAILED, TAG,
                    info.packageName, userId, reason + " pkg=" + info.packageName, (String) null);
            reportLaunchDiagnostic(info.packageName, userId, rec.code, rec.toString());
            return null;
        }
        int pid = res.getInt("_VA_|_pid_", -1);
        IBinder clientBinder = BundleCompat.getBinder(res, "_VA_|_client_");
        if (pid <= 0 || clientBinder == null) {
            app.dead = true;
            app.lock.open();
            String reason = "StubContentProvider returned incomplete init payload (pid=" + pid
                    + ", binder=" + (clientBinder != null) + ") for authority=" + authority
                    + " pkg=" + info.packageName;
            com.lody.virtual.helper.SubsystemState.markFailed(
                    com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_PROCESS_MANAGER,
                    "VActivityManagerService", reason);
            Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                    Diagnostics.PROVIDER_INITIALIZATION_FAILED, TAG, info.packageName, userId,
                    reason, (String) null);
            reportLaunchDiagnostic(info.packageName, userId, rec.code, rec.toString());
            return null;
        }
        if (!attachClient(app, pid, clientBinder)) {
            app.dead = true;
            app.lock.open();
            Diagnostics.DiagnosticRecord lastErr = Diagnostics.getLastErrorForPackage(info.packageName);
            String reason = lastErr != null && lastErr.summary != null
                    ? lastErr.summary
                    : ("attachClient failed for pkg=" + info.packageName + " process=" + processName + " vpid=" + vpid);
            String detail = lastErr != null ? lastErr.detail : null;
            com.lody.virtual.helper.SubsystemState.markFailed(
                    com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_PROCESS_MANAGER,
                    "VActivityManagerService",
                    reason);
            Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                    Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG, info.packageName, userId,
                    reason, detail);
            reportLaunchDiagnostic(info.packageName, userId, rec.code, rec.toString());
            return null;
        }
        com.lody.virtual.helper.SubsystemState.markInitialized(
                com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_PROCESS_MANAGER,
                "VActivityManagerService",
                "Attached virtual process " + processName + " (pid=" + pid + ")");
        return app;
    }

    private int queryFreeStubProcessLocked() {
        return queryFreeStubProcessLocked(null);
    }

    private int queryFreeStubProcessLocked(Set<Integer> excludedVpids) {
        synchronized (mPidsSelfLocked) {
            for (int vpid = 0; vpid < VASettings.STUB_COUNT; vpid++) {
                if (excludedVpids != null && excludedVpids.contains(vpid)) {
                    continue;
                }
                int N = mPidsSelfLocked.size();
                boolean using = false;
                while (N-- > 0) {
                    ProcessRecord r = mPidsSelfLocked.valueAt(N);
                    if (r.vpid == vpid) {
                        using = true;
                        break;
                    }
                }
                if (using) {
                    continue;
                }
                return vpid;
            }
            return -1;
        }
    }

    @Override
    public boolean isAppProcess(String processName) {
        return parseVPid(processName) != -1;
    }

    @Override
    public boolean isAppPid(int pid) {
        synchronized (mPidsSelfLocked) {
            return findProcessLocked(pid) != null;
        }
    }

    @Override
    public String getAppProcessName(int pid) {
        synchronized (mPidsSelfLocked) {
            ProcessRecord r = mPidsSelfLocked.get(pid);
            if (r != null) {
                return r.processName;
            }
        }
        return null;
    }

    @Override
    public List<String> getProcessPkgList(int pid) {
        synchronized (mPidsSelfLocked) {
            ProcessRecord r = mPidsSelfLocked.get(pid);
            if (r != null) {
                return new ArrayList<>(r.pkgList);
            }
        }
        return Collections.emptyList();
    }

    @Override
    public void killAllApps() {
        synchronized (mPidsSelfLocked) {
            for (int i = 0; i < mPidsSelfLocked.size(); i++) {
                ProcessRecord r = mPidsSelfLocked.valueAt(i);
                killProcess(r.pid);
            }
        }
    }

    @Override
    public void killAppByPkg(final String pkg, int userId) {
        synchronized (mPidsSelfLocked) {
            synchronized (mProcessNames) {
                ArrayMap<String, SparseArray<ProcessRecord>> map = mProcessNames.getMap();
                int N = map.size();
                while (N-- > 0) {
                    SparseArray<ProcessRecord> uids = map.valueAt(N);
                    for (int i = 0; i < uids.size(); i++) {
                        ProcessRecord r = uids.valueAt(i);
                        if (userId != VUserHandle.USER_ALL) {
                            if (r.userId != userId) {
                                continue;
                            }
                        }
                        if (r.pkgList.contains(pkg)) {
                            killProcess(r.pid);
                        }
                    }
                }
            }
        }
    }

    @Override
    public boolean isAppRunning(String packageName, int userId) {
        boolean running = false;
        synchronized (mPidsSelfLocked) {
            int N = mPidsSelfLocked.size();
            while (N-- > 0) {
                ProcessRecord r = mPidsSelfLocked.valueAt(N);
                if (r.userId == userId && r.info.packageName.equals(packageName) && isProcessAlive(r)) {
                    running = true;
                    break;
                }
            }
            return running;
        }
    }

    @Override
    public void killApplicationProcess(final String processName, int uid) {
        synchronized (mPidsSelfLocked) {
            synchronized (mProcessNames) {
                ProcessRecord r = mProcessNames.get(processName, uid);
                if (r != null) {
                    killProcess(r.pid);
                }
            }
        }
    }

    @Override
    public void dump() {

    }

    @Override
    public String getInitialPackage(int pid) {
        synchronized (mPidsSelfLocked) {
            ProcessRecord r = mPidsSelfLocked.get(pid);
            if (r != null) {
                return r.info.packageName;
            }
            return null;
        }
    }

    @Override
    public void handleApplicationCrash() {
        // Nothing
    }

    @Override
    public void appDoneExecuting() {
        synchronized (mPidsSelfLocked) {
            ProcessRecord r = mPidsSelfLocked.get(getCallingPid());
            if (r != null) {
                r.doneExecuting = true;
                r.lock.open();
            }
        }
    }


    /**
     * Should guard by {@link VActivityManagerService#mPidsSelfLocked}
     *
     * @param pid pid
     */
    public ProcessRecord findProcessLocked(int pid) {
        return mPidsSelfLocked.get(pid);
    }

    /**
     * Should guard by {@link VActivityManagerService#mProcessNames}
     *
     * @param uid vuid
     */
    public ProcessRecord findProcessLocked(String processName, int uid) {
        return mProcessNames.get(processName, uid);
    }

    public int stopUser(int userHandle, IStopUserCallback.Stub stub) {
        synchronized (mPidsSelfLocked) {
            int N = mPidsSelfLocked.size();
            while (N-- > 0) {
                ProcessRecord r = mPidsSelfLocked.valueAt(N);
                if (r.userId == userHandle) {
                    killProcess(r.pid);
                }
            }
        }
        try {
            stub.userStopped(userHandle);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        return 0;
    }

    public void sendOrderedBroadcastAsUser(Intent intent, VUserHandle user, String receiverPermission,
                                           BroadcastReceiver resultReceiver, Handler scheduler, int initialCode,
                                           String initialData, Bundle initialExtras) {
        Context context = VirtualCore.get().getContext();
        if (user != null) {
            intent.putExtra("_VA_|_user_id_", user.getIdentifier());
        }
        // TODO: checkPermission
        context.sendOrderedBroadcast(intent, null/* permission */, resultReceiver, scheduler, initialCode, initialData,
                initialExtras);
    }

    public void sendBroadcastAsUser(Intent intent, VUserHandle user) {
        SpecialComponentList.protectIntent(intent);
        Context context = VirtualCore.get().getContext();
        if (user != null) {
            intent.putExtra("_VA_|_user_id_", user.getIdentifier());
        }
        context.sendBroadcast(intent);
    }

    public boolean bindServiceAsUser(Intent service, ServiceConnection connection, int flags, VUserHandle user) {
        service = new Intent(service);
        if (user != null) {
            service.putExtra("_VA_|_user_id_", user.getIdentifier());
        }
        return VirtualCore.get().getContext().bindService(service, connection, flags);
    }

    public void sendBroadcastAsUser(Intent intent, VUserHandle user, String permission) {
        SpecialComponentList.protectIntent(intent);
        Context context = VirtualCore.get().getContext();
        if (user != null) {
            intent.putExtra("_VA_|_user_id_", user.getIdentifier());
        }
        // TODO: checkPermission
        context.sendBroadcast(intent);
    }

    boolean handleStaticBroadcast(int appId, ActivityInfo info, Intent intent,
                                  PendingResultData result) {
        Intent realIntent = intent.getParcelableExtra("_VA_|_intent_");
        ComponentName component = intent.getParcelableExtra("_VA_|_component_");
        int userId = intent.getIntExtra("_VA_|_user_id_", VUserHandle.USER_NULL);
        if (realIntent == null) {
            return false;
        }
        if (userId < 0) {
            VLog.w(TAG, "Sent a broadcast without userId " + realIntent);
            return false;
        }
        int vuid = VUserHandle.getUid(userId, appId);
        return handleUserBroadcast(vuid, info, component, realIntent, result);
    }

    private boolean handleUserBroadcast(int vuid, ActivityInfo info, ComponentName component, Intent realIntent, PendingResultData result) {
        if (component != null && !ComponentUtils.toComponentName(info).equals(component)) {
            // Verify the component.
            return false;
        }
        String originAction = SpecialComponentList.unprotectAction(realIntent.getAction());
        if (originAction != null) {
            // restore to origin action.
            realIntent.setAction(originAction);
        }
        handleStaticBroadcastAsUser(vuid, info, realIntent, result);
        return true;
    }

    private void handleStaticBroadcastAsUser(int vuid, ActivityInfo info, Intent intent,
                                             PendingResultData result) {
        synchronized (this) {
            ProcessRecord r;
            synchronized (mPidsSelfLocked) {
                synchronized (mProcessNames) {
                    r = findProcessLocked(info.processName, vuid);
                }
            }
            if (BROADCAST_NOT_STARTED_PKG && !isProcessAlive(r)) {
                if (r != null) {
                    onProcessDead(r);
                }
                r = startProcessIfNeedLocked(info.processName, getUserId(vuid), info.packageName);
            }
            if (isProcessAlive(r) && r.appThread != null) {
                performScheduleReceiver(r, vuid, info, intent, result);
            } else if (result != null) {
                result.finish();
            }
        }
    }

    private void performScheduleReceiver(ProcessRecord record, int vuid, ActivityInfo info, Intent intent,
                                         PendingResultData result) {

        ComponentName componentName = ComponentUtils.toComponentName(info);
        BroadcastSystem.get().broadcastSent(vuid, info, result);
        try {
            record.client.scheduleReceiver(info.processName, componentName, intent, result);
        } catch (RemoteException e) {
            handleClientDead(record, e);
            if (result != null) {
                result.finish();
            }
        } catch (Throwable e) {
            if (result != null) {
                result.finish();
            }
        }
    }

    @Override
    public void broadcastFinish(PendingResultData res) {
        BroadcastSystem.get().broadcastFinish(res);
    }

    @Override
    public void notifyBadgerChange(BadgerInfo info) {
        Intent intent = new Intent(VASettings.ACTION_BADGER_CHANGE);
        intent.putExtra("userId", info.userId);
        intent.putExtra("packageName", info.packageName);
        intent.putExtra("badgerCount", info.badgerCount);
        VirtualCore.get().getContext().sendBroadcast(intent);
    }

    private static String launchKey(String packageName, int userId) {
        return (packageName != null ? packageName : "") + ":" + userId;
    }

    private void registerPendingLaunchCallback(Intent intent, String packageName, int userId) {
        if (packageName == null) {
            return;
        }
        IUiCallback callback = null;
        try {
            Bundle bundle = intent != null ? intent.getBundleExtra("_VA_|_sender_") : null;
            if (bundle != null) {
                IBinder token = BundleCompat.getBinder(bundle, "_VA_|_ui_callback_");
                if (token != null) {
                    callback = IUiCallback.Stub.asInterface(token);
                }
            }
        } catch (Throwable ignored) {
        }
        String key = launchKey(packageName, userId);
        synchronized (mLaunchDiagnosticsLock) {
            mLaunchDiagnostics.remove(key);
            if (callback != null) {
                mPendingLaunchCallbacks.put(key, callback);
            }
        }
    }

    private IUiCallback peekPendingLaunchCallback(String packageName, int userId) {
        if (packageName == null) {
            return null;
        }
        synchronized (mLaunchDiagnosticsLock) {
            return mPendingLaunchCallbacks.get(launchKey(packageName, userId));
        }
    }

    private void notifyPendingLaunchOpened(String packageName, int userId) {
        if (packageName == null) {
            return;
        }
        IUiCallback callback;
        String key = launchKey(packageName, userId);
        synchronized (mLaunchDiagnosticsLock) {
            mLaunchDiagnostics.remove(key);
            callback = mPendingLaunchCallbacks.remove(key);
        }
        Diagnostics.recordLaunchStage(packageName, userId, Diagnostics.LaunchStage.CALLBACK_OPENED, TAG, "onAppOpened");
        if (callback != null) {
            try {
                callback.onAppOpened(packageName, userId);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void reportLaunchDiagnostic(String packageName, int userId, String code, String message) {
        String safeCode = code != null ? code : Diagnostics.VIRTUAL_PROCESS_START_FAILED;
        String safeMsg = message != null ? message : "";
        Bundle entry = new Bundle();
        entry.putString(Diagnostics.EXTRA_ERROR_CODE, safeCode);
        entry.putString(Diagnostics.EXTRA_ERROR_MESSAGE, safeMsg);
        String timeline = null;
        if (packageName != null) {
            entry.putString(Diagnostics.EXTRA_PACKAGE_NAME, packageName);
            Diagnostics.recordLaunchStage(packageName, userId, Diagnostics.LaunchStage.LAUNCH_FAILED, TAG,
                    "[" + safeCode + "] " + safeMsg);
            timeline = Diagnostics.formatLaunchTimelineSummary(packageName, userId);
            if (timeline != null && !timeline.isEmpty()) {
                entry.putString(Diagnostics.EXTRA_TIMELINE, timeline);
            }
        }
        entry.putInt(Diagnostics.EXTRA_USER_ID, userId);
        entry.putLong(Diagnostics.EXTRA_TIMESTAMP_MS, System.currentTimeMillis());

        IUiCallback callback = null;
        synchronized (mLaunchDiagnosticsLock) {
            if (packageName != null && !packageName.isEmpty()) {
                String key = launchKey(packageName, userId);
                mLaunchDiagnostics.put(key, entry);
                callback = mPendingLaunchCallbacks.remove(key);
            } else {
                mLastGlobalLaunchDiagnostic = entry;
            }
        }
        if (callback != null) {
            try {
                String callbackDetail = safeMsg;
                if (timeline != null && !timeline.isEmpty() && !callbackDetail.contains("Timeline:")) {
                    callbackDetail = (callbackDetail.isEmpty() ? "" : callbackDetail + "\n") + "Timeline: " + timeline;
                }
                callback.onAppLaunchFailed(packageName, userId, safeCode, callbackDetail);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public Bundle getLastLaunchDiagnostic(String packageName, int userId) {
        String timeline = Diagnostics.formatLaunchTimelineSummary(packageName, userId);
        synchronized (mLaunchDiagnosticsLock) {
            if (packageName != null && !packageName.isEmpty()) {
                Bundle exact = mLaunchDiagnostics.get(launchKey(packageName, userId));
                if (exact != null) {
                    Bundle copy = new Bundle(exact);
                    if (timeline != null && !copy.containsKey(Diagnostics.EXTRA_TIMELINE)) {
                        copy.putString(Diagnostics.EXTRA_TIMELINE, timeline);
                    }
                    return copy;
                }
                for (Map.Entry<String, Bundle> e : mLaunchDiagnostics.entrySet()) {
                    Bundle candidate = e.getValue();
                    if (candidate != null && packageName.equals(candidate.getString(Diagnostics.EXTRA_PACKAGE_NAME))) {
                        Bundle copy = new Bundle(candidate);
                        if (timeline != null && !copy.containsKey(Diagnostics.EXTRA_TIMELINE)) {
                            copy.putString(Diagnostics.EXTRA_TIMELINE, timeline);
                        }
                        return copy;
                    }
                }
                if (timeline != null) {
                    Bundle timelineOnly = new Bundle();
                    timelineOnly.putString(Diagnostics.EXTRA_PACKAGE_NAME, packageName);
                    timelineOnly.putInt(Diagnostics.EXTRA_USER_ID, userId);
                    timelineOnly.putString(Diagnostics.EXTRA_TIMELINE, timeline);
                    return timelineOnly;
                }
                return null;
            }
            if (mLastGlobalLaunchDiagnostic != null) {
                long ageMs = System.currentTimeMillis() - mLastGlobalLaunchDiagnostic.getLong(Diagnostics.EXTRA_TIMESTAMP_MS, 0L);
                if (ageMs >= 0 && ageMs <= 30_000L) {
                    return new Bundle(mLastGlobalLaunchDiagnostic);
                }
            }
        }
        return null;
    }
}