package com.lody.virtual.client.hook.proxies.am;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Message;

import com.lody.virtual.client.VClientImpl;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.interfaces.IInjector;
import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.utils.ComponentUtils;
import com.lody.virtual.helper.utils.Reflect;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.remote.InstalledAppInfo;
import com.lody.virtual.remote.StubActivityRecord;

import java.util.List;

import mirror.android.app.ActivityManagerNative;
import mirror.android.app.ActivityThread;
import mirror.android.app.IActivityManager;

/**
 * @author Lody
 * @see Handler.Callback
 */
public class HCallbackStub implements Handler.Callback, IInjector {


    private static int LAUNCH_ACTIVITY = 100;
    private static int EXECUTE_TRANSACTION = 159;

    static {
        try {
            if (ActivityThread.H.LAUNCH_ACTIVITY != null) {
                LAUNCH_ACTIVITY = ActivityThread.H.LAUNCH_ACTIVITY.get();
            }

            if (ActivityThread.H.EXECUTE_TRANSACTION != null) {
                EXECUTE_TRANSACTION = ActivityThread.H.EXECUTE_TRANSACTION.get();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }


    private static final int CREATE_SERVICE =
            ActivityThread.H.CREATE_SERVICE != null ? ActivityThread.H.CREATE_SERVICE.get() : -1;
    private static final int SCHEDULE_CRASH =
            ActivityThread.H.SCHEDULE_CRASH != null ? ActivityThread.H.SCHEDULE_CRASH.get() : -1;

    private static final String TAG = HCallbackStub.class.getSimpleName();
    private static final HCallbackStub sCallback = new HCallbackStub();

    private boolean mCalling = false;


    private Handler.Callback otherCallback;

    private HCallbackStub() {
    }

    public static HCallbackStub getDefault() {
        return sCallback;
    }

    private static Handler getH() {
        Object thread = VirtualCore.mainThread();
        if (thread == null || ActivityThread.mH == null) {
            return null;
        }
        return ActivityThread.mH.get(thread);
    }

    private static Handler.Callback getHCallback() {
        try {
            Handler handler = getH();
            if (handler == null || mirror.android.os.Handler.mCallback == null) {
                return null;
            }
            return mirror.android.os.Handler.mCallback.get(handler);
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return null;
    }

    @Override
    public boolean handleMessage(Message msg) {
        if (!mCalling) {
            mCalling = true;
            try {
                if (LAUNCH_ACTIVITY == msg.what) {
                    if (!handleLaunchActivity(msg)) {
                        return true;
                    }
                } else if(msg.what == EXECUTE_TRANSACTION) {
                    if (!handleExecuteTransaction(msg)) {
                        return true;
                    }
                } else if (CREATE_SERVICE == msg.what) {
                    if (!VClientImpl.get().isBound()) {
                        ServiceInfo info = Reflect.on(msg.obj).get("info");
                        if (info != null) {
                            VClientImpl.get().bindApplication(info.packageName, info.processName);
                        } else {
                            Diagnostics.record(Diagnostics.APPLICATION_BIND_FAILED, TAG,
                                    "CREATE_SERVICE missing ServiceInfo", (String) null);
                        }
                    }
                } else if (SCHEDULE_CRASH == msg.what) {
                    // to avoid the exception send from System.
                    return true;
                }
                if (otherCallback != null) {
                    boolean desired = otherCallback.handleMessage(msg);
                    mCalling = false;
                    return desired;
                } else {
                    mCalling = false;
                }
            } finally {
                mCalling = false;
            }
        }
        return false;
    }

    private boolean handleLaunchActivity(Message msg) {
        Object r = msg.obj;
        if (r == null || ActivityThread.ActivityClientRecord.intent == null) {
            return true;
        }
        Intent stubIntent = ActivityThread.ActivityClientRecord.intent.get(r);
        StubActivityRecord saveInstance = new StubActivityRecord(stubIntent);
        if (saveInstance.intent == null) {
            return true;
        }
        Intent intent = saveInstance.intent;
        ComponentName caller = saveInstance.caller;
        IBinder token = ActivityThread.ActivityClientRecord.token != null
                ? ActivityThread.ActivityClientRecord.token.get(r)
                : null;
        ActivityInfo info = saveInstance.info;
        if (info == null) {
            Diagnostics.reportLaunchFailure(intent, intent.getPackage(), saveInstance.userId,
                    Diagnostics.STUB_ACTIVITY_FAILED, TAG,
                    "ActivityClientRecord missing ActivityInfo in StubActivityRecord", (String) null);
            return false;
        }
        if (VClientImpl.get().getToken() == null) {
            InstalledAppInfo installedAppInfo = VirtualCore.get().getInstalledAppInfo(info.packageName, 0);
            if (installedAppInfo == null) {
                Diagnostics.reportLaunchFailure(intent, info.packageName, saveInstance.userId,
                        Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG,
                        "InstalledAppInfo missing during launch for " + info.packageName, (String) null);
                return false;
            }
            VActivityManager.get().processRestarted(info.packageName, info.processName, saveInstance.userId);
            if (VClientImpl.get().getToken() == null) {
                Diagnostics.reportLaunchFailure(intent, info.packageName, saveInstance.userId,
                        Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG,
                        "processRestarted failed to initialize client token for " + info.packageName, (String) null);
                return false;
            }
            Handler h = getH();
            if (h == null) {
                Diagnostics.reportLaunchFailure(intent, info.packageName, saveInstance.userId,
                        Diagnostics.FRAMEWORK_HOOK_FAILED, TAG,
                        "ActivityThread Handler unavailable to re-dispatch launch for " + info.packageName, (String) null);
                return false;
            }
            h.sendMessageAtFrontOfQueue(Message.obtain(msg));
            return false;
        }
        if (!VClientImpl.get().isBound()) {
            VClientImpl.get().bindApplication(info.packageName, info.processName);
            if (!VClientImpl.get().isBound()) {
                Diagnostics.reportLaunchFailure(intent, info.packageName, saveInstance.userId,
                        Diagnostics.APPLICATION_BIND_FAILED, TAG,
                        "bindApplication failed to bind " + info.packageName, (String) null);
                return false;
            }
            Handler h = getH();
            if (h == null) {
                Diagnostics.reportLaunchFailure(intent, info.packageName, saveInstance.userId,
                        Diagnostics.FRAMEWORK_HOOK_FAILED, TAG,
                        "ActivityThread Handler unavailable after binding " + info.packageName, (String) null);
                return false;
            }
            h.sendMessageAtFrontOfQueue(Message.obtain(msg));
            return false;
        }
        int taskId = getTaskForActivity(token);
        Diagnostics.recordLaunchStage(info.packageName, saveInstance.userId,
                Diagnostics.LaunchStage.HCALLBACK_INTERCEPT, TAG,
                "Launching activity " + info.name);
        VActivityManager.get().onActivityCreate(ComponentUtils.toComponentName(info), caller, token, info, intent, ComponentUtils.getTaskAffinity(info), taskId, info.launchMode, info.flags);
        ClassLoader appClassLoader = VClientImpl.get().getClassLoader(info.applicationInfo);
        if (appClassLoader != null) {
            intent.setExtrasClassLoader(appClassLoader);
        }
        ActivityThread.ActivityClientRecord.intent.set(r, intent);
        if (ActivityThread.ActivityClientRecord.activityInfo != null) {
            ActivityThread.ActivityClientRecord.activityInfo.set(r, info);
        }
        return true;
    }

    private int getTaskForActivity(IBinder token) {
        if (token == null) {
            return 0;
        }
        if (IActivityManager.getTaskForActivity != null) {
            try {
                Integer id = IActivityManager.getTaskForActivity.call(
                        ActivityManagerNative.getDefault.call(),
                        token,
                        false
                );
                if (id != null) {
                    return id;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            Object atm = Reflect.on("android.app.ActivityTaskManager").call("getService").get();
            if (atm != null) {
                Integer id = Reflect.on(atm).call("getTaskForActivity", token, false).get();
                if (id != null) {
                    return id;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Object client = Reflect.on("android.app.ActivityClient").call("getInstance").get();
            if (client != null) {
                Integer id = Reflect.on(client).call("getTaskForActivity", token, false).get();
                if (id != null) {
                    return id;
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    @Override
    public void inject() throws Throwable {
        Handler handler = getH();
        if (handler == null || mirror.android.os.Handler.mCallback == null) {
            Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED, TAG,
                    "Unable to inject HCallbackStub: mainThread Handler unavailable", (String) null);
            return;
        }
        otherCallback = getHCallback();
        mirror.android.os.Handler.mCallback.set(handler, this);
    }

    @Override
    public boolean isEnvBad() {
        Handler handler = getH();
        if (handler == null || mirror.android.os.Handler.mCallback == null) {
            return false;
        }
        Handler.Callback callback = getHCallback();
        boolean envBad = callback != this;
        if (callback != null && envBad) {
            VLog.d(TAG, "HCallback has bad, other callback = " + callback);
        }
        return envBad;
    }



    private List<Object> getTransactionItems(Object clientTransaction) {
        try {
            List<Object> items = Reflect.on(clientTransaction).call("getTransactionItems").get();
            if (items != null && !items.isEmpty()) {
                return items;
            }
        } catch (Throwable ignored) {
        }
        try {
            List<Object> items = Reflect.on(clientTransaction).field("mTransactionItems").get();
            if (items != null && !items.isEmpty()) {
                return items;
            }
        } catch (Throwable ignored) {
        }
        try {
            List<Object> items = Reflect.on(clientTransaction).call("getCallbacks").get();
            if (items != null && !items.isEmpty()) {
                return items;
            }
        } catch (Throwable ignored) {
        }
        try {
            return Reflect.on(clientTransaction).field("mActivityCallbacks").get();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private IBinder resolveActivityToken(Object clientTransaction, Object launchItem) {
        try {
            IBinder token = Reflect.on(launchItem).call("getActivityToken").get();
            if (token != null) {
                return token;
            }
        } catch (Throwable ignored) {
        }
        try {
            IBinder token = Reflect.on(launchItem).field("mActivityToken").get();
            if (token != null) {
                return token;
            }
        } catch (Throwable ignored) {
        }
        try {
            IBinder token = Reflect.on(clientTransaction).call("getActivityToken").get();
            if (token != null) {
                return token;
            }
        } catch (Throwable ignored) {
        }
        try {
            return Reflect.on(clientTransaction).field("mActivityToken").get();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private Intent extractLaunchItemIntent(Object launchItem) {
        try {
            return Reflect.on(launchItem).field("mIntent").get();
        } catch (Throwable ignored) {
        }
        try {
            return Reflect.on(launchItem).call("getIntent").get();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private boolean writeLaunchItemFields(Object launchItem, Intent intent, ActivityInfo info,
                                          String packageName, int userId) {
        boolean intentWritten = false;
        boolean infoWritten = false;
        try {
            Reflect.on(launchItem).set("mIntent", intent);
            intentWritten = true;
        } catch (Throwable t) {
            try {
                Reflect.on(launchItem).call("setIntent", intent);
                intentWritten = true;
            } catch (Throwable ignored) {
            }
        }
        try {
            Reflect.on(launchItem).set("mInfo", info);
            infoWritten = true;
        } catch (Throwable t) {
            try {
                Reflect.on(launchItem).call("setActivityInfo", info);
                infoWritten = true;
            } catch (Throwable ignored) {
            }
        }
        if (!intentWritten || !infoWritten) {
            Diagnostics.reportLaunchFailure(intent, packageName, userId,
                    Diagnostics.FRAMEWORK_HOOK_FAILED, TAG,
                    "Failed to rewrite LaunchActivityItem fields (intentWritten=" + intentWritten + ", infoWritten=" + infoWritten + ")",
                    (String) null);
            return false;
        }
        return true;
    }

    private boolean handleLaunchActivity2(Message msg) {
        Object clientTransaction = msg.obj;
        List<Object> clientTransactionItemCallBacks = getTransactionItems(clientTransaction);
        if (clientTransactionItemCallBacks != null && !clientTransactionItemCallBacks.isEmpty()) {
            for (Object callBacks : clientTransactionItemCallBacks) {
                Intent resolvedIntent = null;
                String resolvedPkg = null;
                int resolvedUserId = -1;
                try {
                    if (callBacks != null && callBacks.getClass().getName().contains("LaunchActivityItem")) {
                        Intent stubIntent = extractLaunchItemIntent(callBacks);
                        final StubActivityRecord saveInstance = new StubActivityRecord(stubIntent);
                        if (saveInstance.intent == null) {
                            return true;
                        }

                        Intent intent = saveInstance.intent;
                        resolvedIntent = intent;
                        resolvedUserId = saveInstance.userId;
                        resolvedPkg = intent.getPackage();
                        if (resolvedPkg == null && intent.getComponent() != null) {
                            resolvedPkg = intent.getComponent().getPackageName();
                        }

                        ComponentName caller = saveInstance.caller;
                        IBinder token = resolveActivityToken(clientTransaction, callBacks);
                        if (token == null) {
                            VLog.w(TAG, "Unable to resolve ActivityToken from ClientTransaction or LaunchActivityItem for %s",
                                    intent.getComponent());
                        }
                        ActivityInfo info = saveInstance.info;
                        if (info == null) {
                            Diagnostics.reportLaunchFailure(intent, resolvedPkg, resolvedUserId,
                                    Diagnostics.STUB_ACTIVITY_FAILED, TAG,
                                    "LaunchActivityItem missing ActivityInfo in StubActivityRecord", (String) null);
                            return false;
                        }
                        resolvedPkg = info.packageName;
                        if (VClientImpl.get().getToken() == null) {
                            InstalledAppInfo installedAppInfo = VirtualCore.get().getInstalledAppInfo(info.packageName, 0);
                            if (installedAppInfo == null) {
                                Diagnostics.reportLaunchFailure(intent, info.packageName, saveInstance.userId,
                                        Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG,
                                        "InstalledAppInfo missing for " + info.packageName, (String) null);
                                return false;
                            }
                            VActivityManager.get().processRestarted(info.packageName, info.processName, saveInstance.userId);
                            if (VClientImpl.get().getToken() == null) {
                                Diagnostics.reportLaunchFailure(intent, info.packageName, saveInstance.userId,
                                        Diagnostics.VIRTUAL_PROCESS_START_FAILED, TAG,
                                        "processRestarted failed to assign client token for " + info.packageName, (String) null);
                                return false;
                            }
                            Handler h = getH();
                            if (h == null) {
                                Diagnostics.reportLaunchFailure(intent, info.packageName, saveInstance.userId,
                                        Diagnostics.FRAMEWORK_HOOK_FAILED, TAG,
                                        "ActivityThread Handler unavailable to re-dispatch transaction for " + info.packageName, (String) null);
                                return false;
                            }
                            h.sendMessageAtFrontOfQueue(Message.obtain(msg));
                            return false;
                        }
                        if (!VClientImpl.get().isBound()) {
                            VClientImpl.get().bindApplication(info.packageName, info.processName);
                            if (!VClientImpl.get().isBound()) {
                                Diagnostics.reportLaunchFailure(intent, info.packageName, saveInstance.userId,
                                        Diagnostics.APPLICATION_BIND_FAILED, TAG,
                                        "bindApplication failed for " + info.packageName, (String) null);
                                return false;
                            }
                            Handler h = getH();
                            if (h == null) {
                                Diagnostics.reportLaunchFailure(intent, info.packageName, saveInstance.userId,
                                        Diagnostics.FRAMEWORK_HOOK_FAILED, TAG,
                                        "ActivityThread Handler unavailable after binding " + info.packageName, (String) null);
                                return false;
                            }
                            h.sendMessageAtFrontOfQueue(Message.obtain(msg));
                            return false;
                        }
                        int taskId = getTaskForActivity(token);
                        Diagnostics.recordLaunchStage(info.packageName, saveInstance.userId,
                                Diagnostics.LaunchStage.HCALLBACK_INTERCEPT, TAG,
                                "ClientTransaction LaunchActivityItem " + info.name);
                        VActivityManager.get().onActivityCreate(ComponentUtils.toComponentName(info), caller, token, info, intent, ComponentUtils.getTaskAffinity(info), taskId, info.launchMode, info.flags);
                        ClassLoader appClassLoader = VClientImpl.get().getClassLoader(info.applicationInfo);
                        if (appClassLoader != null) {
                            intent.setExtrasClassLoader(appClassLoader);
                        }
                        if (!writeLaunchItemFields(callBacks, saveInstance.intent, saveInstance.info, info.packageName, saveInstance.userId)) {
                            return false;
                        }

                        return true;
                    }
                } catch (Throwable e) {
                    Diagnostics.reportLaunchFailure(resolvedIntent, resolvedPkg, resolvedUserId,
                            Diagnostics.STUB_ACTIVITY_FAILED, TAG,
                            "handleLaunchActivity2 threw exception", e);
                    return false;
                }
            }
        }
        return true;
    }

    private boolean handleExecuteTransaction(Message msg) {
        Object clientTransaction = msg.obj;
        if (clientTransaction == null) {
            return true;
        }
        List<Object> clientTransactionItemCallBacks = getTransactionItems(clientTransaction);
        if (clientTransactionItemCallBacks != null && !clientTransactionItemCallBacks.isEmpty()) {
            for (Object callBacks : clientTransactionItemCallBacks) {
                if (callBacks != null && callBacks.getClass().getName().contains("LaunchActivityItem")) {
                    return handleLaunchActivity2(msg);
                }
            }
        }
        return true;
    }

}
