package com.lody.virtual.client.fixer;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.utils.Reflect;

import java.lang.reflect.Array;

/**
 * Utility for sanitizing android.content.AttributionSource and AttributionSourceState
 * instances on Android 12+ (API 31-35).
 *
 * Ensures that whenever AttributionSource is passed to system services, content providers,
 * or window sessions over Binder IPC, its calling UID matches Binder.getCallingUid()
 * (the process Linux UID, Process.myUid()), its PID matches Process.myPid(), and its
 * package name matches the host package (VirtualCore.get().getHostPkg()).
 *
 * This prevents AttributionSource.enforceCallingUid() from throwing:
 * "SecurityException: Calling uid: X doesn't match source uid: Y".
 */
public class AttributionSourceUtils {

    public static final String ATTRIBUTION_SOURCE_CLASS = "android.content.AttributionSource";
    public static final String ATTRIBUTION_SOURCE_STATE_CLASS = "android.content.AttributionSourceState";

    public static boolean isAttributionSource(Object obj) {
        if (obj == null) {
            return false;
        }
        return ATTRIBUTION_SOURCE_CLASS.equals(obj.getClass().getName());
    }

    public static boolean isAttributionSourceState(Object obj) {
        if (obj == null) {
            return false;
        }
        return ATTRIBUTION_SOURCE_STATE_CLASS.equals(obj.getClass().getName());
    }

    public static void rewriteAllAttributionSources(Object[] args) {
        if (args == null || args.length == 0) {
            return;
        }
        String hostPkg = VirtualCore.get().getHostPkg();
        int hostUid = VirtualCore.get().myUid();
        int hostPid = Process.myPid();
        rewriteAllAttributionSources(args, hostPkg, hostUid, hostPid);
    }

    public static void rewriteAllAttributionSources(Object[] args, String hostPkg, int hostUid, int hostPid) {
        if (args == null || args.length == 0) {
            return;
        }
        for (int i = 0; i < args.length; i++) {
            rewriteObject(args[i], hostPkg, hostUid, hostPid);
        }
    }

    public static void rewriteObject(Object obj, String hostPkg, int hostUid, int hostPid) {
        if (obj == null) {
            return;
        }
        if (isAttributionSource(obj) || isAttributionSourceState(obj)) {
            rewriteAttributionSource(obj, hostPkg, hostUid, hostPid);
        } else if (obj.getClass().isArray() && !obj.getClass().getComponentType().isPrimitive()) {
            int length = Array.getLength(obj);
            for (int j = 0; j < length; j++) {
                rewriteObject(Array.get(obj, j), hostPkg, hostUid, hostPid);
            }
        } else if (obj instanceof Bundle) {
            Bundle bundle = (Bundle) obj;
            try {
                ClassLoader cl = VirtualCore.get().getContext() != null
                        ? VirtualCore.get().getContext().getClassLoader()
                        : AttributionSourceUtils.class.getClassLoader();
                bundle.setClassLoader(cl);
                for (String key : bundle.keySet()) {
                    Object val = bundle.get(key);
                    if (val != null) {
                        rewriteObject(val, hostPkg, hostUid, hostPid);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    public static void rewriteAttributionSource(Object attributionSource) {
        if (attributionSource == null) {
            return;
        }
        String hostPkg = VirtualCore.get().getHostPkg();
        int hostUid = VirtualCore.get().myUid();
        int hostPid = Process.myPid();
        rewriteAttributionSource(attributionSource, hostPkg, hostUid, hostPid);
    }

    public static void rewriteAttributionSource(Object attributionSource, String hostPkg, int hostUid, int hostPid) {
        if (attributionSource == null) {
            return;
        }
        if (isAttributionSourceState(attributionSource)) {
            rewriteAttributionSourceState(attributionSource, hostPkg, hostUid, hostPid, 0);
            return;
        }
        Object current = attributionSource;
        int depth = 0;
        while (current != null && depth < 8) {
            try {
                Object state = Reflect.on(current).field("mAttributionSourceState").get();
                if (state != null) {
                    rewriteAttributionSourceState(state, hostPkg, hostUid, hostPid, 0);
                }
            } catch (Throwable ignored) {
            }
            Object next = null;
            try {
                next = Reflect.on(current).call("getNext").get();
            } catch (Throwable ignored) {
            }
            current = next;
            depth++;
        }
    }

    private static void rewriteAttributionSourceState(Object state, String hostPkg, int hostUid, int hostPid, int depth) {
        if (state == null || depth > 8) {
            return;
        }
        try {
            Reflect r = Reflect.on(state);
            try {
                r.set("uid", hostUid);
            } catch (Throwable ignored) {
            }
            try {
                r.set("pid", hostPid);
            } catch (Throwable ignored) {
            }
            try {
                String pkg = r.field("packageName").get();
                if (pkg == null || !hostPkg.equals(pkg)) {
                    r.set("packageName", hostPkg);
                }
            } catch (Throwable ignored) {
            }
            try {
                Object nextArray = r.field("next").get();
                if (nextArray != null && nextArray.getClass().isArray()) {
                    int len = Array.getLength(nextArray);
                    for (int i = 0; i < len; i++) {
                        Object nextState = Array.get(nextArray, i);
                        if (nextState != null) {
                            rewriteAttributionSourceState(nextState, hostPkg, hostUid, hostPid, depth + 1);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    public static void fixContext(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 31) {
            return;
        }
        String hostPkg = VirtualCore.get().getHostPkg();
        int hostUid = VirtualCore.get().myUid();
        int hostPid = Process.myPid();
        fixContext(context, hostPkg, hostUid, hostPid);
    }

    public static void fixContext(Context context, String hostPkg, int hostUid, int hostPid) {
        if (context == null) {
            return;
        }
        // Fix the immediate context
        Object attrSource = getAttributionSourceField(context);
        if (attrSource != null) {
            rewriteAttributionSource(attrSource, hostPkg, hostUid, hostPid);
        }

        // If context is ContextWrapper, traverse base contexts
        Context curr = context;
        int depth = 0;
        while (curr instanceof ContextWrapper && depth < 10) {
            curr = ((ContextWrapper) curr).getBaseContext();
            if (curr != null) {
                Object baseAttr = getAttributionSourceField(curr);
                if (baseAttr != null) {
                    rewriteAttributionSource(baseAttr, hostPkg, hostUid, hostPid);
                }
            }
            depth++;
        }
    }

    private static Object getAttributionSourceField(Context context) {
        if (context == null) {
            return null;
        }
        try {
            return Reflect.on(context).get("mAttributionSource");
        } catch (Throwable t) {
            Class<?> clazz = context.getClass();
            while (clazz != null && clazz != Object.class) {
                try {
                    java.lang.reflect.Field f = clazz.getDeclaredField("mAttributionSource");
                    f.setAccessible(true);
                    return f.get(context);
                } catch (Throwable ignored) {
                }
                clazz = clazz.getSuperclass();
            }
        }
        return null;
    }
}
