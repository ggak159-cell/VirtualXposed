package com.lody.virtual.client.ipc;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PermissionGroupInfo;
import android.content.pm.PermissionInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.DeadObjectException;
import android.os.RemoteException;

import com.lody.virtual.client.env.VirtualRuntime;
import com.lody.virtual.helper.ipcbus.IPCSingleton;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.server.IPackageInstaller;
import com.lody.virtual.server.interfaces.IPackageManager;

import java.util.List;

/**
 * @author Lody
 */
public class VPackageManager {

    private static final String TAG = VPackageManager.class.getSimpleName();
    private static final VPackageManager sMgr = new VPackageManager();
    private volatile IPCSingleton<IPackageManager> singleton = new IPCSingleton<>(IPackageManager.class);

    public static VPackageManager get() {
        return sMgr;
    }

    public IPackageManager getService() {
        return singleton.get();
    }

    public void setSingletonForTesting(IPCSingleton<IPackageManager> customSingleton) {
        singleton = customSingleton != null ? customSingleton : new IPCSingleton<>(IPackageManager.class);
    }

    public void resetSingleton() {
        singleton = new IPCSingleton<>(IPackageManager.class);
    }

    private interface RemoteCall<T> {
        T call(IPackageManager service) throws RemoteException;
    }

    private IPackageManager reconnectAndGetService() {
        singleton.invalidate();
        ServiceManagerNative.reconnect();
        return singleton.get();
    }

    private <T> T callWithReconnect(String opName, RemoteCall<T> call) {
        IPackageManager service = getService();
        if (service == null) {
            service = reconnectAndGetService();
        }
        if (service == null) {
            return VirtualRuntime.crash(new DeadObjectException("Virtual PackageManager (" + opName + ") unavailable"));
        }
        try {
            return call.call(service);
        } catch (RemoteException firstError) {
            VLog.w(TAG, "%s hit %s; invalidating proxy and reconnecting.", opName, firstError.getClass().getSimpleName());
            IPackageManager recovered = reconnectAndGetService();
            if (recovered != null) {
                try {
                    return call.call(recovered);
                } catch (RemoteException secondError) {
                    return VirtualRuntime.crash(secondError);
                }
            }
            return VirtualRuntime.crash(firstError);
        }
    }

    public int checkPermission(String permName, String pkgName, int userId) {
        return callWithReconnect("checkPermission",
                service -> service.checkPermission(permName, pkgName, userId));
    }

    public ResolveInfo resolveService(Intent intent, String resolvedType, int flags, int userId) {
        return callWithReconnect("resolveService",
                service -> service.resolveService(intent, resolvedType, flags, userId));
    }

    public PermissionGroupInfo getPermissionGroupInfo(String name, int flags) {
        return callWithReconnect("getPermissionGroupInfo",
                service -> service.getPermissionGroupInfo(name, flags));
    }

    public List<ApplicationInfo> getInstalledApplications(int flags, int userId) {
        return callWithReconnect("getInstalledApplications",
                service -> service.getInstalledApplications(flags, userId).getList());
    }

    public PackageInfo getPackageInfo(String packageName, int flags, int userId) {
        return callWithReconnect("getPackageInfo",
                service -> service.getPackageInfo(packageName, flags, userId));
    }

    public ResolveInfo resolveIntent(Intent intent, String resolvedType, int flags, int userId) {
        return callWithReconnect("resolveIntent",
                service -> service.resolveIntent(intent, resolvedType, flags, userId));
    }

    public List<ResolveInfo> queryIntentContentProviders(Intent intent, String resolvedType, int flags, int userId) {
        return callWithReconnect("queryIntentContentProviders",
                service -> service.queryIntentContentProviders(intent, resolvedType, flags, userId));
    }

    public ActivityInfo getReceiverInfo(ComponentName componentName, int flags, int userId) {
        return callWithReconnect("getReceiverInfo",
                service -> service.getReceiverInfo(componentName, flags, userId));
    }

    public List<PackageInfo> getInstalledPackages(int flags, int userId) {
        return callWithReconnect("getInstalledPackages",
                service -> service.getInstalledPackages(flags, userId).getList());
    }

    public List<PermissionInfo> queryPermissionsByGroup(String group, int flags) {
        return callWithReconnect("queryPermissionsByGroup",
                service -> service.queryPermissionsByGroup(group, flags));
    }

    public PermissionInfo getPermissionInfo(String name, int flags) {
        return callWithReconnect("getPermissionInfo",
                service -> service.getPermissionInfo(name, flags));
    }

    public ActivityInfo getActivityInfo(ComponentName componentName, int flags, int userId) {
        return callWithReconnect("getActivityInfo",
                service -> service.getActivityInfo(componentName, flags, userId));
    }

    public List<ResolveInfo> queryIntentReceivers(Intent intent, String resolvedType, int flags, int userId) {
        return callWithReconnect("queryIntentReceivers",
                service -> service.queryIntentReceivers(intent, resolvedType, flags, userId));
    }

    public List<PermissionGroupInfo> getAllPermissionGroups(int flags) {
        return callWithReconnect("getAllPermissionGroups",
                service -> service.getAllPermissionGroups(flags));
    }

    public List<ResolveInfo> queryIntentActivities(Intent intent, String resolvedType, int flags, int userId) {
        return callWithReconnect("queryIntentActivities",
                service -> service.queryIntentActivities(intent, resolvedType, flags, userId));
    }

    public List<ResolveInfo> queryIntentServices(Intent intent, String resolvedType, int flags, int userId) {
        return callWithReconnect("queryIntentServices",
                service -> service.queryIntentServices(intent, resolvedType, flags, userId));
    }

    public ApplicationInfo getApplicationInfo(String packageName, int flags, int userId) {
        ApplicationInfo info = callWithReconnect("getApplicationInfo",
                service -> service.getApplicationInfo(packageName, flags, userId));
        if (info == null) {
            return null;
        }
        final int P = 28;
        final String APACHE_LEGACY = "/system/framework/org.apache.http.legacy.boot.jar";
        if (android.os.Build.VERSION.SDK_INT >= P && info.targetSdkVersion < P) {
            String[] newSharedLibraryFiles;
            if (info.sharedLibraryFiles == null) {
                newSharedLibraryFiles = new String[]{APACHE_LEGACY};
            } else {
                int newLength = info.sharedLibraryFiles.length + 1;
                newSharedLibraryFiles = new String[newLength];
                System.arraycopy(info.sharedLibraryFiles, 0, newSharedLibraryFiles, 0, newLength - 1);
                newSharedLibraryFiles[newLength - 1] = APACHE_LEGACY;
            }
            info.sharedLibraryFiles = newSharedLibraryFiles;
        }
        return info;
    }

    public ProviderInfo resolveContentProvider(String name, int flags, int userId) {
        return callWithReconnect("resolveContentProvider",
                service -> service.resolveContentProvider(name, flags, userId));
    }

    public ServiceInfo getServiceInfo(ComponentName componentName, int flags, int userId) {
        return callWithReconnect("getServiceInfo",
                service -> service.getServiceInfo(componentName, flags, userId));
    }

    public ProviderInfo getProviderInfo(ComponentName componentName, int flags, int userId) {
        return callWithReconnect("getProviderInfo",
                service -> service.getProviderInfo(componentName, flags, userId));
    }

    public boolean activitySupportsIntent(ComponentName component, Intent intent, String resolvedType) {
        return Boolean.TRUE.equals(callWithReconnect("activitySupportsIntent",
                service -> service.activitySupportsIntent(component, intent, resolvedType)));
    }

    public List<ProviderInfo> queryContentProviders(String processName, int uid, int flags) {
        return callWithReconnect("queryContentProviders",
                service -> service.queryContentProviders(processName, uid, flags).getList());
    }

    public List<String> querySharedPackages(String packageName) {
        return callWithReconnect("querySharedPackages",
                service -> service.querySharedPackages(packageName));
    }

    public String[] getPackagesForUid(int uid) {
        return callWithReconnect("getPackagesForUid",
                service -> service.getPackagesForUid(uid));
    }

    public int getPackageUid(String packageName, int userId) {
        return callWithReconnect("getPackageUid",
                service -> service.getPackageUid(packageName, userId));
    }

    public String getNameForUid(int uid) {
        return callWithReconnect("getNameForUid",
                service -> service.getNameForUid(uid));
    }

    public IPackageInstaller getPackageInstaller() {
        return callWithReconnect("getPackageInstaller",
                service -> IPackageInstaller.Stub.asInterface(service.getPackageInstaller()));
    }
}
