package com.lody.virtual.helper.compat;

import android.os.IBinder;
import android.os.IInterface;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import mirror.android.app.ApplicationThreadNative;
import mirror.android.app.IApplicationThreadOreo;

/**
 * @author Lody
 */

public class ApplicationThreadCompat {

    public static IInterface asInterface(IBinder binder) {
        if (binder == null) {
            return null;
        }
        if (!HiddenApiCompat.isExempted()) {
            HiddenApiCompat.exemptAll();
        }
        if (BuildCompat.isOreo() && IApplicationThreadOreo.Stub.asInterface != null) {
            try {
                IInterface res = IApplicationThreadOreo.Stub.asInterface.call(binder);
                if (res != null) {
                    return res;
                }
            } catch (Throwable ignored) {
            }
        }
        if (BuildCompat.isOreo()) {
            try {
                Class<?> stubClass = Class.forName("android.app.IApplicationThread$Stub");
                Method asInterfaceMethod = stubClass.getMethod("asInterface", IBinder.class);
                asInterfaceMethod.setAccessible(true);
                IInterface res = (IInterface) asInterfaceMethod.invoke(null, binder);
                if (res != null) {
                    return res;
                }
            } catch (Throwable ignored) {
            }
            try {
                Class<?> proxyClass = Class.forName("android.app.IApplicationThread$Stub$Proxy");
                Constructor<?> proxyCtor = proxyClass.getDeclaredConstructor(IBinder.class);
                proxyCtor.setAccessible(true);
                Object proxy = proxyCtor.newInstance(binder);
                if (proxy instanceof IInterface) {
                    return (IInterface) proxy;
                }
            } catch (Throwable ignored) {
            }
            try {
                Class<?> ifaceClass = Class.forName("android.app.IApplicationThread");
                Method asInterfaceMethod = ifaceClass.getMethod("asInterface", IBinder.class);
                asInterfaceMethod.setAccessible(true);
                IInterface res = (IInterface) asInterfaceMethod.invoke(null, binder);
                if (res != null) {
                    return res;
                }
            } catch (Throwable ignored) {
            }
        }
        if (ApplicationThreadNative.asInterface != null) {
            try {
                IInterface res = ApplicationThreadNative.asInterface.call(binder);
                if (res != null) {
                    return res;
                }
            } catch (Throwable ignored) {
            }
        }
        if (binder instanceof IInterface) {
            return (IInterface) binder;
        }
        try {
            IInterface query = binder.queryLocalInterface("android.app.IApplicationThread");
            if (query != null) {
                return query;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static String describeResolutionFailure(IBinder binder) {
        StringBuilder sb = new StringBuilder();
        sb.append("binder=").append(binder != null ? binder.getClass().getSimpleName() : "null");
        if (binder != null) {
            try {
                sb.append(", desc=").append(binder.getInterfaceDescriptor());
            } catch (Throwable t) {
                sb.append(", descErr=").append(t.getClass().getSimpleName());
            }
        }
        sb.append(", hiddenApi=").append(HiddenApiCompat.getMethodUsed());
        String err = HiddenApiCompat.getLastError();
        if (err != null && !err.isEmpty()) {
            sb.append(" (").append(err).append(")");
        }
        return sb.toString();
    }
}
