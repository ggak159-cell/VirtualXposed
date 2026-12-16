package com.lody.virtual.helper.compat;

import android.os.Build;

import com.lody.virtual.helper.utils.VLog;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Exempts all non-SDK framework APIs via meta-reflection on Android 9+ (API 28+)
 * so mirror/RefClass and Reflect calls succeed in UI, :x, and :pN processes.
 */
public final class HiddenApiCompat {

    private static final String TAG = "HiddenApiCompat";
    private static final AtomicBoolean sExempted = new AtomicBoolean(false);
    private static volatile boolean sAttempted = false;

    private HiddenApiCompat() {
    }

    public static boolean exemptAll() {
        if (sExempted.get()) {
            return true;
        }
        if (Build.VERSION.SDK_INT < 28) {
            sAttempted = true;
            sExempted.set(true);
            return true;
        }
        synchronized (HiddenApiCompat.class) {
            if (sExempted.get()) {
                return true;
            }
            sAttempted = true;
            try {
                Method forName = Class.class.getDeclaredMethod("forName", String.class);
                Method getDeclaredMethod = Class.class.getDeclaredMethod("getDeclaredMethod", String.class, Class[].class);
                Class<?> vmRuntimeClass = (Class<?>) forName.invoke(null, "dalvik.system.VMRuntime");
                if (vmRuntimeClass == null) {
                    return false;
                }
                Method getRuntime = (Method) getDeclaredMethod.invoke(vmRuntimeClass, "getRuntime", null);
                Method setHiddenApiExemptions = (Method) getDeclaredMethod.invoke(
                        vmRuntimeClass,
                        "setHiddenApiExemptions",
                        new Class[]{String[].class}
                );
                if (getRuntime == null || setHiddenApiExemptions == null) {
                    return false;
                }
                Object vmRuntime = getRuntime.invoke(null);
                if (vmRuntime == null) {
                    return false;
                }
                setHiddenApiExemptions.invoke(vmRuntime, new Object[]{new String[]{"L"}});
                sExempted.set(true);
                return true;
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                if (cause instanceof ClassNotFoundException || cause instanceof NoSuchMethodException) {
                    VLog.d(TAG, "Hidden API exemption not applicable: %s", cause.getMessage());
                } else {
                    VLog.w(TAG, "Failed applying hidden API exemptions: %s", cause.getMessage());
                }
                return false;
            }
        }
    }

    public static boolean isExempted() {
        return sExempted.get();
    }

    public static boolean isAttempted() {
        return sAttempted;
    }

    public static void resetForTests() {
        sAttempted = false;
        sExempted.set(false);
    }
}
