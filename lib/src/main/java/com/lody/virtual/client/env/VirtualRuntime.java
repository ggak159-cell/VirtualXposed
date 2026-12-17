package com.lody.virtual.client.env;

import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.RemoteException;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.utils.VLog;

import mirror.android.ddm.DdmHandleAppName;
import mirror.android.ddm.DdmHandleAppNameJBMR1;

/**
 * @author Lody
 *         <p>
 *         <p/>
 *         Runtime Environment for App.
 */
public class VirtualRuntime {

    private static final Handler sUIHandler = new Handler(Looper.getMainLooper());

    private static String sInitialPackageName;
    private static String sProcessName;

    public static Handler getUIHandler() {
        return sUIHandler;
    }

    public static String getProcessName() {
        return sProcessName;
    }

    public static String getInitialPackageName() {
        return sInitialPackageName;
    }

    public static void setupRuntime(String processName, ApplicationInfo appInfo) {
        if (sProcessName != null) {
            return;
        }
        sInitialPackageName = appInfo != null ? appInfo.packageName : null;
        sProcessName = processName;
        if (processName == null) {
            return;
        }
        try {
            if (mirror.android.os.Process.setArgV0 != null) {
                mirror.android.os.Process.setArgV0.call(processName);
            }
        } catch (Throwable t) {
            VLog.w("VirtualRuntime", "setArgV0 failed: %s", t.getMessage());
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                if (DdmHandleAppNameJBMR1.setAppName != null) {
                    DdmHandleAppNameJBMR1.setAppName.call(processName, 0);
                }
            } else {
                if (DdmHandleAppName.setAppName != null) {
                    DdmHandleAppName.setAppName.call(processName);
                }
            }
        } catch (Throwable t) {
            VLog.w("VirtualRuntime", "DdmHandleAppName.setAppName failed: %s", t.getMessage());
        }
    }

    public static <T> T crash(RemoteException e) throws RuntimeException {
        e.printStackTrace();
        if (VirtualCore.get().isVAppProcess()) {
            Process.killProcess(Process.myPid());
            System.exit(0);
        }
        throw new DeadServerException(e);
    }


    public static boolean isArt() {
        return System.getProperty("java.vm.version").startsWith("2");
    }
}
