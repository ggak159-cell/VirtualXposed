package com.lody.virtual.server;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.stub.DaemonService;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.compat.BundleCompat;
import com.lody.virtual.helper.ipcbus.IPCBus;
import com.lody.virtual.server.accounts.VAccountManagerService;
import com.lody.virtual.server.am.BroadcastSystem;
import com.lody.virtual.server.am.VActivityManagerService;
import com.lody.virtual.server.device.VDeviceManagerService;
import com.lody.virtual.server.interfaces.IAccountManager;
import com.lody.virtual.server.interfaces.IActivityManager;
import com.lody.virtual.server.interfaces.IAppManager;
import com.lody.virtual.server.interfaces.IDeviceInfoManager;
import com.lody.virtual.server.interfaces.IJobService;
import com.lody.virtual.server.interfaces.INotificationManager;
import com.lody.virtual.server.interfaces.IPackageManager;
import com.lody.virtual.server.interfaces.IServiceFetcher;
import com.lody.virtual.server.interfaces.IUserManager;
import com.lody.virtual.server.interfaces.IVirtualLocationManager;
import com.lody.virtual.server.interfaces.IVirtualStorageService;
import com.lody.virtual.server.job.VJobSchedulerService;
import com.lody.virtual.server.location.VirtualLocationService;
import com.lody.virtual.server.notification.VNotificationManagerService;
import com.lody.virtual.server.pm.VAppManagerService;
import com.lody.virtual.server.pm.VPackageManagerService;
import com.lody.virtual.server.pm.VUserManagerService;
import com.lody.virtual.server.vs.VirtualStorageService;

/**
 * @author Lody
 */
public final class BinderProvider extends ContentProvider {

    private final ServiceFetcher mServiceFetcher = new ServiceFetcher();
    private static boolean sServerInitialized = false;

    @Override
    public boolean onCreate() {
        Context context = getContext();
        try {
            DaemonService.startup(context);
        } catch (Throwable e) {
            e.printStackTrace();
        }
        initServer(context);
        return true;
    }

    private synchronized void initServer(Context context) {
        if (context == null) {
            context = getContext();
        }
        if (sServerInitialized) {
            // Ensure late/recovered VAccountManagerService is still initialized and registered.
            try {
                VAccountManagerService accountService = VAccountManagerService.get();
                if (accountService != null && ServiceCache.getService(IAccountManager.class.getName()) == null) {
                    IPCBus.register(IAccountManager.class, accountService);
                }
            } catch (Throwable t) {
                Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "BinderProvider",
                        "Failed ensuring VAccountManagerService on subsequent provider call.", t);
            }
            return;
        }
        if (!VirtualCore.get().isStartup() && context != null) {
            try {
                VirtualCore.get().startup(context);
            } catch (Throwable e) {
                Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "BinderProvider",
                        "VirtualCore.startup failed in BinderProvider.initServer.", e);
            }
        }
        try {
            VPackageManagerService.systemReady();
            IPCBus.register(IPackageManager.class, VPackageManagerService.get());
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "BinderProvider",
                    "VPackageManagerService.systemReady failed.", e);
        }
        try {
            VActivityManagerService.systemReady(context);
            IPCBus.register(IActivityManager.class, VActivityManagerService.get());
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "BinderProvider",
                    "VActivityManagerService.systemReady failed.", e);
        }
        try {
            if (VUserManagerService.get() == null) {
                VUserManagerService.systemReady(context != null ? context : VirtualCore.get().getContext(),
                        VPackageManagerService.get());
            }
            IPCBus.register(IUserManager.class, VUserManagerService.get());
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "BinderProvider",
                    "VUserManagerService.systemReady failed.", e);
        }
        try {
            VAppManagerService.systemReady();
            IPCBus.register(IAppManager.class, VAppManagerService.get());
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "BinderProvider",
                    "VAppManagerService.systemReady failed.", e);
        }
        try {
            BroadcastSystem.attach(VActivityManagerService.get(), VAppManagerService.get());
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "BinderProvider",
                    "BroadcastSystem.attach failed.", e);
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                IPCBus.register(IJobService.class, VJobSchedulerService.get());
            }
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "BinderProvider",
                    "VJobSchedulerService registration failed.", e);
        }
        try {
            VNotificationManagerService.systemReady(context);
            IPCBus.register(INotificationManager.class, VNotificationManagerService.get());
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "BinderProvider",
                    "VNotificationManagerService.systemReady failed.", e);
        }
        try {
            VAccountManagerService.systemReady();
            IPCBus.register(IAccountManager.class, VAccountManagerService.get());
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "BinderProvider",
                    "VAccountManagerService.systemReady failed in BinderProvider.", e);
        }
        try {
            VAppManagerService.get().scanApps();
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.APP_INSTALL_FAILED, "BinderProvider",
                    "VAppManagerService.scanApps failed in BinderProvider.", e);
        }
        try {
            IPCBus.register(IVirtualStorageService.class, VirtualStorageService.get());
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "BinderProvider",
                    "VirtualStorageService registration failed.", e);
        }
        try {
            IPCBus.register(IDeviceInfoManager.class, VDeviceManagerService.get());
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "BinderProvider",
                    "VDeviceManagerService registration failed.", e);
        }
        try {
            IPCBus.register(IVirtualLocationManager.class, VirtualLocationService.get());
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "BinderProvider",
                    "VirtualLocationService registration failed.", e);
        }
        sServerInitialized = true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if ("@".equals(method) || "ensure_created".equals(method)) {
            initServer(getContext());
            Bundle bundle = new Bundle();
            BundleCompat.putBinder(bundle, "_VA_|_binder_", mServiceFetcher);
            return bundle;
        }
        return null;
    }

    @Override
    public Bundle call(String authority, String method, String arg, Bundle extras) {
        return call(method, arg, extras);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    private class ServiceFetcher extends IServiceFetcher.Stub {
        @Override
        public IBinder getService(String name) throws RemoteException {
            if (name != null) {
                return com.lody.virtual.server.ServiceCache.getService(name);
            }
            return null;
        }

        @Override
        public void addService(String name, IBinder service) throws RemoteException {
            if (name != null && service != null) {
                com.lody.virtual.server.ServiceCache.addService(name, service);
            }
        }

        @Override
        public void removeService(String name) throws RemoteException {
            if (name != null) {
                com.lody.virtual.server.ServiceCache.removeService(name);
            }
        }
    }
}
