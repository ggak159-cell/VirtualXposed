package com.lody.virtual.helper.compat;

import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;

import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.utils.Reflect;

import java.util.ArrayList;
import java.util.List;

import mirror.android.app.IApplicationThread;
import mirror.android.app.IApplicationThreadICSMR1;
import mirror.android.app.IApplicationThreadKitkat;
import mirror.android.app.IApplicationThreadOreo;
import mirror.android.app.IApplicationThreadU;
import mirror.android.app.ServiceStartArgs;
import mirror.android.content.res.CompatibilityInfo;

/**
 * @author Lody
 */

public class IApplicationThreadCompat {

    private static final String TAG = "IApplicationThreadCompat";

    private static Object defaultCompatInfo() {
        return CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO != null
                ? CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO.get()
                : null;
    }

    public static void scheduleCreateService(IInterface appThread, IBinder token, ServiceInfo info,
                                             int processState) throws RemoteException {
        if (appThread == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT && IApplicationThreadKitkat.scheduleCreateService != null) {
            IApplicationThreadKitkat.scheduleCreateService.call(appThread, token, info, defaultCompatInfo(),
                    processState);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.ICE_CREAM_SANDWICH_MR1
                && IApplicationThreadICSMR1.scheduleCreateService != null) {
            IApplicationThreadICSMR1.scheduleCreateService.call(appThread, token, info, defaultCompatInfo());
        } else if (IApplicationThread.scheduleCreateService != null) {
            IApplicationThread.scheduleCreateService.call(appThread, token, info);
        } else {
            Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED, TAG,
                    "scheduleCreateService unavailable on API " + Build.VERSION.SDK_INT, (String) null);
        }
    }

    public static void scheduleBindService(IInterface appThread, IBinder token, Intent intent, boolean rebind,
                                           int processState) throws RemoteException {
        if (appThread == null) {
            return;
        }
        if (IApplicationThreadU.scheduleBindService != null) {
            IApplicationThreadU.scheduleBindService.call(appThread, token, intent, rebind, processState, 0L);
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT && IApplicationThreadKitkat.scheduleBindService != null) {
            IApplicationThreadKitkat.scheduleBindService.call(appThread, token, intent, rebind, processState);
            return;
        }
        if (IApplicationThread.scheduleBindService != null) {
            IApplicationThread.scheduleBindService.call(appThread, token, intent, rebind);
            return;
        }
        try {
            Reflect.on(appThread).call("scheduleBindService", token, intent, rebind, processState, 0L);
        } catch (Throwable t1) {
            try {
                Reflect.on(appThread).call("scheduleBindService", token, intent, rebind, processState);
            } catch (Throwable t2) {
                Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED, TAG,
                        "scheduleBindService unavailable on API " + Build.VERSION.SDK_INT, t2);
            }
        }
    }

    public static void scheduleUnbindService(IInterface appThread, IBinder token, Intent intent) throws RemoteException {
        if (appThread != null && IApplicationThread.scheduleUnbindService != null) {
            IApplicationThread.scheduleUnbindService.call(appThread, token, intent);
        }
    }

    public static void scheduleServiceArgs(IInterface appThread, IBinder token, boolean taskRemoved,
                                           int startId, int flags, Intent args) throws RemoteException {
        if (appThread == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 26
                && ServiceStartArgs.ctor != null
                && IApplicationThreadOreo.scheduleServiceArgs != null) {
            List<Object> list = new ArrayList<>(1);
            Object serviceStartArg = ServiceStartArgs.ctor.newInstance(taskRemoved, startId, flags, args);
            if (serviceStartArg != null) {
                list.add(serviceStartArg);
                IApplicationThreadOreo.scheduleServiceArgs.call(appThread, token, ParceledListSliceCompat.create(list));
                return;
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.ICE_CREAM_SANDWICH_MR1
                && IApplicationThreadICSMR1.scheduleServiceArgs != null) {
            IApplicationThreadICSMR1.scheduleServiceArgs.call(appThread, token, taskRemoved, startId, flags, args);
        } else if (IApplicationThread.scheduleServiceArgs != null) {
            IApplicationThread.scheduleServiceArgs.call(appThread, token, startId, flags, args);
        } else {
            Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED, TAG,
                    "scheduleServiceArgs unavailable on API " + Build.VERSION.SDK_INT, (String) null);
        }
    }

    public static void scheduleStopService(IInterface appThread, IBinder token) throws RemoteException {
        if (appThread != null && IApplicationThread.scheduleStopService != null) {
            IApplicationThread.scheduleStopService.call(appThread, token);
        }
    }

}
