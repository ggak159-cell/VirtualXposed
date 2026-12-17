package com.lody.virtual.client.ipc;

import android.app.Activity;
import android.app.IServiceConnection;
import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ActivityInfo;
import android.content.pm.ProviderInfo;
import android.os.Bundle;
import android.os.DeadObjectException;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.env.DeadServerException;
import com.lody.virtual.client.env.VirtualRuntime;
import com.lody.virtual.client.hook.secondary.ServiceConnectionDelegate;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.compat.ActivityManagerCompat;
import com.lody.virtual.helper.ipcbus.IPCSingleton;
import com.lody.virtual.helper.utils.ComponentUtils;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.os.VUserHandle;
import com.lody.virtual.remote.AppTaskInfo;
import com.lody.virtual.remote.BadgerInfo;
import com.lody.virtual.remote.PendingIntentData;
import com.lody.virtual.remote.PendingResultData;
import com.lody.virtual.remote.VParceledListSlice;
import com.lody.virtual.server.interfaces.IActivityManager;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import mirror.android.app.ActivityThread;
import mirror.android.content.ContentProviderNative;

/**
 * @author Lody
 */
public class VActivityManager {

    private static final String TAG = VActivityManager.class.getSimpleName();
    private static final VActivityManager sAM = new VActivityManager();
    private final Map<IBinder, ActivityClientRecord> mActivities = new HashMap<IBinder, ActivityClientRecord>(6);
    private volatile IPCSingleton<IActivityManager> singleton = new IPCSingleton<>(IActivityManager.class);

    public static VActivityManager get() {
        return sAM;
    }

    public IActivityManager getService() {
        return singleton.get();
    }

    public void invalidateProxy() {
        singleton.invalidate();
    }

    public void setSingletonForTesting(IPCSingleton<IActivityManager> customSingleton) {
        singleton = customSingleton != null ? customSingleton : new IPCSingleton<>(IActivityManager.class);
    }

    public void resetSingleton() {
        singleton = new IPCSingleton<>(IActivityManager.class);
    }

    private interface RemoteCall<T> {
        T call(IActivityManager service) throws RemoteException;
    }

    private IActivityManager reconnectAndGetService() {
        singleton.invalidate();
        ServiceManagerNative.reconnect();
        return singleton.get();
    }

    private <T> T callWithReconnect(String opName, RemoteCall<T> call, boolean crashOnFailure, T fallbackValue) {
        IActivityManager service = getService();
        if (service == null) {
            service = reconnectAndGetService();
        }
        if (service == null) {
            RemoteException unavailable = new DeadObjectException("Virtual server (" + opName + ") unavailable");
            if (crashOnFailure) {
                return VirtualRuntime.crash(unavailable);
            }
            return fallbackValue;
        }
        try {
            return call.call(service);
        } catch (RemoteException firstError) {
            VLog.w(TAG, "%s hit %s; invalidating proxy and reconnecting.", opName, firstError.getClass().getSimpleName());
            IActivityManager recovered = reconnectAndGetService();
            if (recovered != null) {
                try {
                    return call.call(recovered);
                } catch (RemoteException secondError) {
                    VLog.e(TAG, "%s retry after reconnect failed: %s", opName, secondError.getMessage());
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

    private <T> T callThrowingWithReconnect(String opName, RemoteCall<T> call) throws RemoteException {
        IActivityManager service = getService();
        if (service == null) {
            service = reconnectAndGetService();
        }
        if (service == null) {
            throw new DeadObjectException("Virtual server (" + opName + ") unavailable");
        }
        try {
            return call.call(service);
        } catch (RemoteException firstError) {
            VLog.w(TAG, "%s hit %s; invalidating proxy and reconnecting.", opName, firstError.getClass().getSimpleName());
            IActivityManager recovered = reconnectAndGetService();
            if (recovered != null) {
                return call.call(recovered);
            }
            throw firstError;
        }
    }

    public int startActivity(Intent intent, ActivityInfo info, IBinder resultTo, Bundle options, String resultWho, int requestCode, int userId) {
        return callWithReconnect("startActivity",
                service -> service.startActivity(intent, info, resultTo, options, resultWho, requestCode, userId),
                true, ActivityManagerCompat.START_ABORTED);
    }

    public int startActivities(Intent[] intents, String[] resolvedTypes, IBinder token, Bundle options, int userId) {
        return callWithReconnect("startActivities",
                service -> service.startActivities(intents, resolvedTypes, token, options, userId),
                true, ActivityManagerCompat.START_ABORTED);
    }

    public int startActivity(Intent intent, int userId) {
        if (userId < 0) {
            return ActivityManagerCompat.START_NOT_CURRENT_USER_ACTIVITY;
        }
        ActivityInfo info = VirtualCore.get().resolveActivityInfo(intent, userId);
        if (info == null) {
            return ActivityManagerCompat.START_INTENT_NOT_RESOLVED;
        }
        return startActivity(intent, info, null, null, null, 0, userId);
    }

    public Bundle prepareStartActivity(Intent intent, int userId) {
        String pkg = resolvePackageName(intent);
        if (pkg != null) {
            Diagnostics.beginLaunchTimeline(pkg, userId, TAG, "Preparing virtual launch");
        }
        Bundle res = new Bundle();
        if (userId < 0) {
            String msg = "Invalid virtual userId: " + userId;
            Diagnostics.recordForPackage(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, TAG, pkg, userId, msg, (String) null);
            Diagnostics.recordLaunchStage(pkg, userId, Diagnostics.LaunchStage.LAUNCH_FAILED, TAG, msg);
            Diagnostics.writeErrorToBundle(res, Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, msg);
            res.putInt("result", ActivityManagerCompat.START_NOT_CURRENT_USER_ACTIVITY);
            return res;
        }
        Diagnostics.recordLaunchStage(pkg, userId, Diagnostics.LaunchStage.PM_RESOLVE, TAG, "Resolving launcher ActivityInfo");
        ActivityInfo info;
        try {
            info = intent != null ? VirtualCore.get().resolveActivityInfo(intent, userId) : null;
        } catch (DeadServerException e) {
            Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                    Diagnostics.SERVER_CONNECTION_LOST, TAG, pkg, userId,
                    "Virtual PackageManager connection lost while resolving " + pkg, e);
            Diagnostics.recordLaunchStage(pkg, userId, Diagnostics.LaunchStage.LAUNCH_FAILED, TAG, rec.toString());
            Diagnostics.writeErrorToBundle(res, Diagnostics.SERVER_CONNECTION_LOST, rec.toString());
            res.putInt("result", ActivityManagerCompat.START_ABORTED);
            return res;
        }
        if (info == null) {
            String msg = "Unable to resolve launcher ActivityInfo in virtual PM for package=" + pkg + " (userId=" + userId + ")";
            Diagnostics.recordForPackage(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, TAG, pkg, userId, msg, (String) null);
            Diagnostics.recordLaunchStage(pkg, userId, Diagnostics.LaunchStage.LAUNCH_FAILED, TAG, msg);
            Diagnostics.writeErrorToBundle(res, Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, msg);
            res.putInt("result", ActivityManagerCompat.START_INTENT_NOT_RESOLVED);
            return res;
        }
        String resolvedPkg = info.packageName != null ? info.packageName : pkg;
        try {
            IActivityManager service = getService();
            if (service == null) {
                service = reconnectAndGetService();
            }
            if (service == null) {
                RemoteException unavailable = new DeadObjectException("Virtual ActivityManager service binder unavailable.");
                Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                        Diagnostics.SERVER_CONNECTION_LOST, TAG, resolvedPkg, userId,
                        "Virtual server Binder unavailable while starting " + resolvedPkg,
                        new DeadServerException(unavailable));
                Diagnostics.recordLaunchStage(resolvedPkg, userId, Diagnostics.LaunchStage.LAUNCH_FAILED, TAG, rec.toString());
                Diagnostics.writeErrorToBundle(res, Diagnostics.SERVER_CONNECTION_LOST, rec.toString());
                res.putInt("result", ActivityManagerCompat.START_ABORTED);
                return res;
            }
            Bundle result;
            try {
                result = service.prepareStartActivity(intent, info, null, null, null, 0, userId);
            } catch (RemoteException firstError) {
                VLog.w(TAG, "prepareStartActivity(%s) hit %s; reconnecting server.", resolvedPkg, firstError.getClass().getSimpleName());
                IActivityManager recovered = reconnectAndGetService();
                if (recovered != null) {
                    try {
                        result = recovered.prepareStartActivity(intent, info, null, null, null, 0, userId);
                    } catch (RemoteException secondError) {
                        DeadServerException dse = new DeadServerException(secondError);
                        Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                                Diagnostics.SERVER_CONNECTION_LOST, TAG, resolvedPkg, userId,
                                "Virtual server Binder died again after reconnect while launching " + resolvedPkg, dse);
                        Diagnostics.recordLaunchStage(resolvedPkg, userId, Diagnostics.LaunchStage.LAUNCH_FAILED, TAG, rec.toString());
                        Diagnostics.writeErrorToBundle(res, Diagnostics.SERVER_CONNECTION_LOST, rec.toString());
                        appendTimelineIfPresent(res, resolvedPkg, userId);
                        res.putInt("result", ActivityManagerCompat.START_ABORTED);
                        return res;
                    }
                } else {
                    DeadServerException dse = new DeadServerException(firstError);
                    Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                            Diagnostics.SERVER_CONNECTION_LOST, TAG, resolvedPkg, userId,
                            "Virtual server Binder died and reconnect returned null while launching " + resolvedPkg, dse);
                    Diagnostics.recordLaunchStage(resolvedPkg, userId, Diagnostics.LaunchStage.LAUNCH_FAILED, TAG, rec.toString());
                    Diagnostics.writeErrorToBundle(res, Diagnostics.SERVER_CONNECTION_LOST, rec.toString());
                    appendTimelineIfPresent(res, resolvedPkg, userId);
                    res.putInt("result", ActivityManagerCompat.START_ABORTED);
                    return res;
                }
            }
            if (result != null) {
                appendTimelineIfPresent(result, resolvedPkg, userId);
            }
            return result;
        } catch (DeadServerException dse) {
            Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                    Diagnostics.SERVER_CONNECTION_LOST, TAG, resolvedPkg, userId,
                    "Virtual server connection lost while preparing launch for " + resolvedPkg, dse);
            Diagnostics.recordLaunchStage(resolvedPkg, userId, Diagnostics.LaunchStage.LAUNCH_FAILED, TAG, rec.toString());
            Diagnostics.writeErrorToBundle(res, Diagnostics.SERVER_CONNECTION_LOST, rec.toString());
            appendTimelineIfPresent(res, resolvedPkg, userId);
            res.putInt("result", ActivityManagerCompat.START_ABORTED);
            return res;
        }
    }

    private static void appendTimelineIfPresent(Bundle bundle, String pkg, int userId) {
        if (bundle == null) {
            return;
        }
        String localTimeline = Diagnostics.formatLaunchTimelineSummary(pkg, userId);
        String remoteTimeline = bundle.getString(Diagnostics.EXTRA_TIMELINE);
        String combined = Diagnostics.mergeTimelineSummaries(localTimeline, remoteTimeline);
        if (combined != null && !combined.isEmpty()) {
            bundle.putString(Diagnostics.EXTRA_TIMELINE, combined);
        }
    }

    private static String resolvePackageName(Intent intent) {
        if (intent == null) {
            return null;
        }
        if (intent.getPackage() != null && !intent.getPackage().isEmpty()) {
            return intent.getPackage();
        }
        if (intent.getComponent() != null) {
            return intent.getComponent().getPackageName();
        }
        return null;
    }

    public ActivityClientRecord onActivityCreate(ComponentName component, ComponentName caller, IBinder token, ActivityInfo info, Intent intent, String affinity, int taskId, int launchMode, int flags) {
        ActivityClientRecord r = new ActivityClientRecord();
        r.info = info;
        if (token != null) {
            synchronized (mActivities) {
                mActivities.put(token, r);
            }
        }
        callWithReconnect("onActivityCreated", service -> {
            service.onActivityCreated(component, caller, token, intent, affinity, taskId, launchMode, flags);
            return null;
        }, false, null);
        return r;
    }

    public ActivityClientRecord getActivityRecord(IBinder token) {
        synchronized (mActivities) {
            return token == null ? null : mActivities.get(token);
        }
    }

    public void onActivityResumed(Activity activity) {
        final IBinder token = mirror.android.app.Activity.mToken != null ? mirror.android.app.Activity.mToken.get(activity) : null;
        callWithReconnect("onActivityResumed", service -> {
            service.onActivityResumed(VUserHandle.myUserId(), token);
            return null;
        }, false, null);
    }

    public boolean onActivityDestroy(IBinder token) {
        if (token != null) {
            synchronized (mActivities) {
                mActivities.remove(token);
            }
        }
        return Boolean.TRUE.equals(callWithReconnect("onActivityDestroyed",
                service -> service.onActivityDestroyed(VUserHandle.myUserId(), token),
                true, false));
    }

    public AppTaskInfo getTaskInfo(int taskId) {
        return callWithReconnect("getTaskInfo",
                service -> service.getTaskInfo(taskId),
                true, null);
    }

    public ComponentName getCallingActivity(IBinder token) {
        return callWithReconnect("getCallingActivity",
                service -> service.getCallingActivity(VUserHandle.myUserId(), token),
                true, null);
    }

    public String getCallingPackage(IBinder token) {
        return callWithReconnect("getCallingPackage",
                service -> service.getCallingPackage(VUserHandle.myUserId(), token),
                true, null);
    }

    public String getPackageForToken(IBinder token) {
        return callWithReconnect("getPackageForToken",
                service -> service.getPackageForToken(VUserHandle.myUserId(), token),
                true, null);
    }

    public ComponentName getActivityForToken(IBinder token) {
        return callWithReconnect("getActivityClassForToken",
                service -> service.getActivityClassForToken(VUserHandle.myUserId(), token),
                true, null);
    }

    public ComponentName startService(IInterface caller, Intent serviceIntent, String resolvedType, int userId) {
        final IBinder callerBinder = caller != null ? caller.asBinder() : null;
        return callWithReconnect("startService",
                service -> service.startService(callerBinder, serviceIntent, resolvedType, userId),
                true, null);
    }

    public int stopService(IInterface caller, Intent serviceIntent, String resolvedType) {
        final IBinder callerBinder = caller != null ? caller.asBinder() : null;
        return callWithReconnect("stopService",
                service -> service.stopService(callerBinder, serviceIntent, resolvedType, VUserHandle.myUserId()),
                true, 0);
    }

    public boolean stopServiceToken(ComponentName className, IBinder token, int startId) {
        return Boolean.TRUE.equals(callWithReconnect("stopServiceToken",
                service -> service.stopServiceToken(className, token, startId, VUserHandle.myUserId()),
                true, false));
    }

    public void setServiceForeground(ComponentName className, IBinder token, int id, Notification notification, boolean removeNotification) {
        callWithReconnect("setServiceForeground", service -> {
            service.setServiceForeground(className, token, id, notification, removeNotification, VUserHandle.myUserId());
            return null;
        }, false, null);
    }

    public int bindService(Context context, Intent serviceIntent, ServiceConnection connection, int flags) {
        final IServiceConnection conn = ServiceConnectionDelegate.getDelegate(context, connection, flags);
        return callWithReconnect("bindService",
                service -> service.bindService(null, null, serviceIntent, null, conn, flags, 0),
                true, 0);
    }

    public boolean unbindService(Context context, ServiceConnection connection) {
        final IServiceConnection conn = ServiceConnectionDelegate.removeDelegate(context, connection);
        return Boolean.TRUE.equals(callWithReconnect("unbindService",
                service -> service.unbindService(conn, VUserHandle.myUserId()),
                true, false));
    }

    public int bindService(IBinder caller, IBinder token, Intent serviceIntent, String resolvedType, IServiceConnection connection, int flags, int userId) {
        return callWithReconnect("bindService",
                service -> service.bindService(caller, token, serviceIntent, resolvedType, connection, flags, userId),
                true, 0);
    }

    public boolean unbindService(IServiceConnection connection) {
        return Boolean.TRUE.equals(callWithReconnect("unbindService",
                service -> service.unbindService(connection, VUserHandle.myUserId()),
                true, false));
    }

    public void unbindFinished(IBinder token, Intent serviceIntent, boolean doRebind) {
        callWithReconnect("unbindFinished", service -> {
            service.unbindFinished(token, serviceIntent, doRebind, VUserHandle.myUserId());
            return null;
        }, false, null);
    }

    public void serviceDoneExecuting(IBinder token, int type, int startId, int res) {
        callWithReconnect("serviceDoneExecuting", service -> {
            service.serviceDoneExecuting(token, type, startId, res, VUserHandle.myUserId());
            return null;
        }, false, null);
    }

    public IBinder peekService(Intent serviceIntent, String resolvedType) {
        return callWithReconnect("peekService",
                service -> service.peekService(serviceIntent, resolvedType, VUserHandle.myUserId()),
                true, null);
    }

    public void publishService(IBinder token, Intent intent, IBinder serviceBinder) {
        callWithReconnect("publishService", service -> {
            service.publishService(token, intent, serviceBinder, VUserHandle.myUserId());
            return null;
        }, false, null);
    }

    public VParceledListSlice getServices(int maxNum, int flags) {
        return callWithReconnect("getServices",
                service -> service.getServices(maxNum, flags, VUserHandle.myUserId()),
                true, null);
    }

    public void processRestarted(String packageName, String processName, int userId) {
        callWithReconnect("processRestarted", service -> {
            service.processRestarted(packageName, processName, userId);
            return null;
        }, false, null);
    }

    public String getAppProcessName(int pid) {
        return callWithReconnect("getAppProcessName",
                service -> service.getAppProcessName(pid),
                true, null);
    }

    public String getInitialPackage(int pid) {
        return callWithReconnect("getInitialPackage",
                service -> service.getInitialPackage(pid),
                true, null);
    }

    public boolean isAppProcess(String processName) {
        return Boolean.TRUE.equals(callWithReconnect("isAppProcess",
                service -> service.isAppProcess(processName),
                true, false));
    }

    public void handleApplicationCrash() {
        callWithReconnect("handleApplicationCrash", service -> {
            service.handleApplicationCrash();
            return null;
        }, false, null);
    }

    public void killAllApps() {
        callWithReconnect("killAllApps", service -> {
            service.killAllApps();
            return null;
        }, false, null);
    }

    public void killApplicationProcess(String procName, int uid) {
        callWithReconnect("killApplicationProcess", service -> {
            service.killApplicationProcess(procName, uid);
            return null;
        }, false, null);
    }

    public void killAppByPkg(String pkg, int userId) {
        callWithReconnect("killAppByPkg", service -> {
            service.killAppByPkg(pkg, userId);
            return null;
        }, false, null);
    }

    public void appDoneExecuting() {
        callWithReconnect("appDoneExecuting", service -> {
            service.appDoneExecuting();
            return null;
        }, false, null);
    }

    public List<String> getProcessPkgList(int pid) {
        return callWithReconnect("getProcessPkgList",
                service -> service.getProcessPkgList(pid),
                true, null);
    }

    public boolean isAppPid(int pid) {
        return Boolean.TRUE.equals(callWithReconnect("isAppPid",
                service -> service.isAppPid(pid),
                true, false));
    }

    public int getUidByPid(int pid) {
        return callWithReconnect("getUidByPid",
                service -> service.getUidByPid(pid),
                true, android.os.Process.myUid());
    }

    public int getSystemPid() {
        return callWithReconnect("getSystemPid",
                IActivityManager::getSystemPid,
                true, 0);
    }

    public void sendActivityResult(IBinder resultTo, String resultWho, int requestCode) {
        ActivityClientRecord r = mActivities.get(resultTo);
        if (r != null && r.activity != null && ActivityThread.sendActivityResult != null) {
            Object mainThread = VirtualCore.mainThread();
            if (mainThread != null) {
                ActivityThread.sendActivityResult.call(mainThread, resultTo, resultWho, requestCode, 0, null);
            }
        }
    }

    public IInterface acquireProviderClient(int userId, ProviderInfo info) throws RemoteException {
        IBinder binder = callThrowingWithReconnect("acquireProviderClient",
                service -> service.acquireProviderClient(userId, info));
        if (binder == null || ContentProviderNative.asInterface == null) {
            return null;
        }
        return ContentProviderNative.asInterface.call(binder);
    }

    public PendingIntentData getPendingIntent(IBinder binder) throws RemoteException {
        return callThrowingWithReconnect("getPendingIntent", service -> service.getPendingIntent(binder));
    }

    public void addPendingIntent(IBinder binder, String creator) throws RemoteException {
        callThrowingWithReconnect("addPendingIntent", service -> {
            service.addPendingIntent(binder, creator);
            return null;
        });
    }

    public void removePendingIntent(IBinder binder) throws RemoteException {
        callThrowingWithReconnect("removePendingIntent", service -> {
            service.removePendingIntent(binder);
            return null;
        });
    }

    public void finishActivity(IBinder token) {
        ActivityClientRecord r = getActivityRecord(token);
        if (r != null && r.activity != null) {
            Activity activity = r.activity;
            while (true) {
                Activity parent = mirror.android.app.Activity.mParent != null
                        ? mirror.android.app.Activity.mParent.get(activity) : null;
                if (parent == null) {
                    break;
                }
                activity = parent;
            }
            if (mirror.android.app.Activity.mFinished != null && !mirror.android.app.Activity.mFinished.get(activity)) {
                int resultCode = mirror.android.app.Activity.mResultCode != null
                        ? mirror.android.app.Activity.mResultCode.get(activity) : 0;
                Intent resultData = mirror.android.app.Activity.mResultData != null
                        ? mirror.android.app.Activity.mResultData.get(activity) : null;
                ActivityManagerCompat.finishActivity(token, resultCode, resultData);
                mirror.android.app.Activity.mFinished.set(activity, true);
            }
        }
    }

    public boolean isAppRunning(String packageName, int userId) {
        return Boolean.TRUE.equals(callWithReconnect("isAppRunning",
                service -> service.isAppRunning(packageName, userId),
                true, false));
    }

    public int initProcess(String packageName, String processName, int userId) {
        return callWithReconnect("initProcess",
                service -> service.initProcess(packageName, processName, userId),
                true, -1);
    }

    public void sendBroadcast(Intent intent, int userId) {
        Intent newIntent = ComponentUtils.redirectBroadcastIntent(intent, userId);
        if (newIntent != null) {
            VirtualCore.get().getContext().sendBroadcast(newIntent);
        }
    }

    public boolean isVAServiceToken(IBinder token) {
        return Boolean.TRUE.equals(callWithReconnect("isVAServiceToken",
                service -> service.isVAServiceToken(token),
                true, false));
    }

    public void broadcastFinish(PendingResultData res) {
        callWithReconnect("broadcastFinish", service -> {
            service.broadcastFinish(res);
            return null;
        }, true, null);
    }

    public String getPackageForIntentSender(IBinder binder) {
        return callWithReconnect("getPackageForIntentSender",
                service -> service.getPackageForIntentSender(binder),
                true, null);
    }

    public void notifyBadgerChange(BadgerInfo info) {
        callWithReconnect("notifyBadgerChange", service -> {
            service.notifyBadgerChange(info);
            return null;
        }, true, null);
    }

    public void reportLaunchDiagnostic(String packageName, int userId, String code, String message) {
        callWithReconnect("reportLaunchDiagnostic", service -> {
            service.reportLaunchDiagnostic(packageName, userId, code, message);
            return null;
        }, false, null);
    }

    public Bundle getLastLaunchDiagnostic(String packageName, int userId) {
        return callWithReconnect("getLastLaunchDiagnostic",
                service -> service.getLastLaunchDiagnostic(packageName, userId),
                false, null);
    }
}
