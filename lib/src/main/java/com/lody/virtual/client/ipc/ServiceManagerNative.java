package com.lody.virtual.client.ipc;

import android.content.Context;
import android.os.Bundle;
import android.os.DeadObjectException;
import android.os.IBinder;
import android.os.RemoteException;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.compat.BundleCompat;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.server.ServiceCache;
import com.lody.virtual.server.interfaces.IServiceFetcher;

import java.util.concurrent.atomic.AtomicLong;

/**
 * @author Lody
 */
public class ServiceManagerNative {

    public static final String PACKAGE = "package";
    public static final String ACTIVITY = "activity";
    public static final String USER = "user";
    public static final String APP = "app";
    public static final String ACCOUNT = "account";
    public static final String JOB = "job";
    public static final String NOTIFICATION = "notification";
    public static final String VS = "vs";
    public static final String DEVICE = "device";
    public static final String VIRTUAL_LOC = "virtual-loc";

    public static final String SERVICE_DEF_AUTH = "virtual.service.BinderProvider";
    private static final String TAG = ServiceManagerNative.class.getSimpleName();
    public static String SERVICE_CP_AUTH = "virtual.service.BinderProvider";

    private static volatile IServiceFetcher sFetcher;
    private static volatile IBinder sFetcherBinder;
    private static final AtomicLong sServerEpoch = new AtomicLong(0L);

    public static long getServerEpoch() {
        return sServerEpoch.get();
    }

    private static IServiceFetcher getServiceFetcher() {
        IBinder currentBinder = sFetcherBinder;
        if (sFetcher == null || currentBinder == null || !currentBinder.isBinderAlive()) {
            synchronized (ServiceManagerNative.class) {
                currentBinder = sFetcherBinder;
                if (sFetcher == null || currentBinder == null || !currentBinder.isBinderAlive()) {
                    sFetcher = null;
                    sFetcherBinder = null;
                    Context context = VirtualCore.get().getContext();
                    if (context == null) {
                        return null;
                    }
                    com.lody.virtual.client.stub.VASettings.ensureAuthoritiesInitialized(context);
                    com.lody.virtual.helper.compat.ContentProviderCompat.CallResult lastResult = null;
                    for (int retry = 0; retry < 15 && (sFetcher == null || sFetcherBinder == null || !sFetcherBinder.isBinderAlive()); retry++) {
                        try {
                            lastResult = new ProviderCall.Builder(context, SERVICE_CP_AUTH)
                                    .methodName("@")
                                    .callWithResult();
                            Bundle response = lastResult != null ? lastResult.bundle : null;
                            if (lastResult != null && lastResult.hasErrorBundle()) {
                                Diagnostics.record(Diagnostics.PROVIDER_INITIALIZATION_FAILED, TAG,
                                        lastResult.failureReason != null ? lastResult.failureReason
                                                : lastResult.getBundleErrorMessage(),
                                        lastResult.error);
                                break;
                            }
                            if (response != null) {
                                IBinder binder = BundleCompat.getBinder(response, "_VA_|_binder_");
                                if (binder != null && binder.isBinderAlive()) {
                                    linkBinderDied(binder);
                                    sFetcherBinder = binder;
                                    sFetcher = IServiceFetcher.Stub.asInterface(binder);
                                    sServerEpoch.incrementAndGet();
                                    break;
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        if (retry < 14) {
                            android.os.SystemClock.sleep(150);
                        }
                    }
                    if (sFetcher == null && lastResult != null && !lastResult.isSuccess()) {
                        Diagnostics.record(Diagnostics.PROVIDER_INITIALIZATION_FAILED, TAG,
                                "BinderProvider call failed for authority=" + SERVICE_CP_AUTH + ": " + lastResult.failureReason,
                                lastResult.error);
                    }
                }
            }
        }
        return sFetcher;
    }

    public static void ensureServerStarted() {
        Context context = VirtualCore.get().getContext();
        if (context == null) {
            return;
        }
        com.lody.virtual.client.stub.VASettings.ensureAuthoritiesInitialized(context);
        try {
            com.lody.virtual.helper.compat.ContentProviderCompat.CallResult result =
                    new ProviderCall.Builder(context, SERVICE_CP_AUTH)
                            .methodName("ensure_created")
                            .callWithResult();
            if (!result.isSuccess()) {
                VLog.w(TAG, "ensureServerStarted failed: %s", result.failureReason);
                Diagnostics.record(Diagnostics.PROVIDER_INITIALIZATION_FAILED, TAG,
                        "ensureServerStarted failed for authority=" + SERVICE_CP_AUTH + ": " + result.failureReason,
                        result.error);
            }
        } catch (Throwable t) {
            VLog.w(TAG, "ensureServerStarted failed: %s", t.getMessage());
            Diagnostics.record(Diagnostics.PROVIDER_INITIALIZATION_FAILED, TAG,
                    "ensureServerStarted threw for authority=" + SERVICE_CP_AUTH, t);
        }
    }

    public static synchronized void clearServerFetcher() {
        sFetcher = null;
        sFetcherBinder = null;
        sServerEpoch.incrementAndGet();
    }

    public static synchronized void clearServerFetcher(IBinder expectedBinder) {
        if (expectedBinder == null || expectedBinder == sFetcherBinder) {
            sFetcher = null;
            sFetcherBinder = null;
            sServerEpoch.incrementAndGet();
        }
    }

    public static synchronized IServiceFetcher reconnect() {
        clearServerFetcher();
        ensureServerStarted();
        return getServiceFetcher();
    }

    private static void linkBinderDied(final IBinder binder) {
        if (binder == null) {
            return;
        }
        IBinder.DeathRecipient deathRecipient = new IBinder.DeathRecipient() {
            @Override
            public void binderDied() {
                try {
                    binder.unlinkToDeath(this, 0);
                } catch (Throwable ignored) {
                }
                clearServerFetcher(binder);
                VLog.w(TAG, "Server IServiceFetcher binder died; cleared cached fetcher (epoch=%d).",
                        sServerEpoch.get());
            }
        };
        try {
            binder.linkToDeath(deathRecipient, 0);
        } catch (RemoteException e) {
            clearServerFetcher(binder);
            VLog.w(TAG, "linkToDeath failed for server fetcher binder: %s", e.getMessage());
        }
    }

    public static IBinder getService(String name) {
        if (VirtualCore.get().isServerProcess()) {
            return ServiceCache.getService(name);
        }
        IServiceFetcher fetcher = getServiceFetcher();
        if (fetcher != null) {
            try {
                return fetcher.getService(name);
            } catch (RemoteException e) {
                VLog.w(TAG, "getService(%s) hit %s; reconnecting server.", name, e.getClass().getSimpleName());
                if (e instanceof DeadObjectException) {
                    Diagnostics.record(Diagnostics.SERVER_CONNECTION_LOST, TAG,
                            "Server Binder died while querying service " + name + "; reconnecting", e);
                }
                fetcher = reconnect();
                if (fetcher != null) {
                    try {
                        return fetcher.getService(name);
                    } catch (RemoteException retryErr) {
                        VLog.e(TAG, "getService(%s) retry failed: %s", name, retryErr.getMessage());
                    }
                }
            }
        }
        VLog.e(TAG, "GetService(%s) return null.", name);
        return null;
    }

    public static void addService(String name, IBinder service) {
        IServiceFetcher fetcher = getServiceFetcher();
        if (fetcher != null) {
            try {
                fetcher.addService(name, service);
                return;
            } catch (RemoteException e) {
                fetcher = reconnect();
                if (fetcher != null) {
                    try {
                        fetcher.addService(name, service);
                        return;
                    } catch (RemoteException retryErr) {
                        VLog.e(TAG, "addService(%s) retry failed: %s", name, retryErr.getMessage());
                    }
                }
            }
        }
    }

    public static void removeService(String name) {
        IServiceFetcher fetcher = getServiceFetcher();
        if (fetcher != null) {
            try {
                fetcher.removeService(name);
                return;
            } catch (RemoteException e) {
                fetcher = reconnect();
                if (fetcher != null) {
                    try {
                        fetcher.removeService(name);
                        return;
                    } catch (RemoteException retryErr) {
                        VLog.e(TAG, "removeService(%s) retry failed: %s", name, retryErr.getMessage());
                    }
                }
            }
        }
    }

}
