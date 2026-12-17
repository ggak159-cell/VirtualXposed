package com.lody.virtual.client.hook.secondary;

import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import com.lody.virtual.client.VClientImpl;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.collection.ArrayMap;
import com.lody.virtual.helper.utils.Reflect;
import com.lody.virtual.server.IBinderDelegateService;

import mirror.android.app.ActivityThread;
import mirror.android.app.ContextImpl;
import mirror.android.app.IServiceConnectionO;
import mirror.android.app.LoadedApk;
import mirror.android.app.LoadedApkU;

/**
 * @author Lody
 */

public class ServiceConnectionDelegate extends IServiceConnection.Stub {
    private final static ArrayMap<IBinder, ServiceConnectionDelegate> DELEGATE_MAP = new ArrayMap<>();
    private IServiceConnection mConn;

    private ServiceConnectionDelegate(IServiceConnection mConn) {
        this.mConn = mConn;
    }

    public static IServiceConnection getDelegate(Context context, ServiceConnection connection, int flags) {
        IServiceConnection sd = null;
        if (connection == null) {
            throw new IllegalArgumentException("connection is null");
        }
        try {
            Object activityThread = ActivityThread.currentActivityThread != null
                    ? ActivityThread.currentActivityThread.call()
                    : VirtualCore.mainThread();
            Context appCtx = VirtualCore.get().getContext();
            Object loadApk = (appCtx != null && ContextImpl.mPackageInfo != null)
                    ? ContextImpl.mPackageInfo.get(appCtx)
                    : null;
            Handler handler = (activityThread != null && ActivityThread.getHandler != null)
                    ? ActivityThread.getHandler.call(activityThread)
                    : null;
            if (loadApk != null) {
                if (LoadedApkU.getServiceDispatcher != null) {
                    sd = LoadedApkU.getServiceDispatcher.call(loadApk, connection, context, handler, (long) flags);
                } else if (LoadedApk.getServiceDispatcher != null) {
                    sd = LoadedApk.getServiceDispatcher.call(loadApk, connection, context, handler, flags);
                } else {
                    try {
                        sd = Reflect.on(loadApk).call("getServiceDispatcher", connection, context, handler, (long) flags).get();
                    } catch (Throwable ignored) {
                        sd = Reflect.on(loadApk).call("getServiceDispatcher", connection, context, handler, flags).get();
                    }
                }
            }
        } catch (Throwable e) {
            Log.e("ConnectionDelegate", "getServiceDispatcher", e);
            Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED, "ConnectionDelegate",
                    "getServiceDispatcher failed", e);
        }
        if (sd == null) {
            throw new RuntimeException("Not supported in system context");
        }
        return getDelegate(sd);
    }

    public static IServiceConnection removeDelegate(Context context, ServiceConnection conn) {
        IServiceConnection connection = null;
        try {
            Context appCtx = VirtualCore.get().getContext();
            Object loadApk = (appCtx != null && ContextImpl.mPackageInfo != null)
                    ? ContextImpl.mPackageInfo.get(appCtx)
                    : null;
            if (loadApk != null) {
                if (LoadedApk.forgetServiceDispatcher != null) {
                    connection = LoadedApk.forgetServiceDispatcher.call(loadApk, context, conn);
                } else {
                    connection = Reflect.on(loadApk).call("forgetServiceDispatcher", context, conn).get();
                }
            }
        } catch (Throwable e) {
            Log.e("ConnectionDelegate", "forgetServiceDispatcher", e);
        }
        if (connection == null) {
            return null;
        }
        return ServiceConnectionDelegate.removeDelegate(connection);
    }

    public static ServiceConnectionDelegate getDelegate(IServiceConnection conn) {
        if (conn instanceof ServiceConnectionDelegate) {
            return (ServiceConnectionDelegate) conn;
        }
        IBinder binder = conn.asBinder();
        ServiceConnectionDelegate delegate = DELEGATE_MAP.get(binder);
        if (delegate == null) {
            delegate = new ServiceConnectionDelegate(conn);
            DELEGATE_MAP.put(binder, delegate);
        }
        return delegate;
    }

    public static ServiceConnectionDelegate removeDelegate(IServiceConnection conn) {
        return DELEGATE_MAP.remove(conn.asBinder());
    }

    @Override
    public void connected(ComponentName name, IBinder service) throws RemoteException {
        connected(name, service, false);
    }

    public void connected(ComponentName name, IBinder service, boolean dead) throws RemoteException {
        IBinderDelegateService delegateService = IBinderDelegateService.Stub.asInterface(service);
        if (delegateService != null) {
            name = delegateService.getComponent();
            service = delegateService.getService();
            IBinder proxy = ProxyServiceFactory.getProxyService(VClientImpl.get().getCurrentApplication(), name, service);
            if (proxy != null) {
                service = proxy;
            }
        }

        if (mConn == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 26) {
            if (IServiceConnectionO.connected != null) {
                IServiceConnectionO.connected.call(mConn, name, service, dead);
            } else {
                try {
                    Reflect.on(mConn).call("connected", name, service, dead);
                } catch (Throwable t) {
                    mConn.connected(name, service);
                }
            }
        } else {
            mConn.connected(name, service);
        }
    }
}
