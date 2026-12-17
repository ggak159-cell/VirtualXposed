package mirror.android.app;

import android.app.IServiceConnection;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.Handler;

import mirror.MethodParams;
import mirror.RefClass;
import mirror.RefMethod;

/**
 * Mirror for android.app.LoadedApk on Android 14+ (API 34+), where
 * getServiceDispatcher changed its 4th parameter from int flags to long flags.
 */
public class LoadedApkU {
    public static Class<?> TYPE = RefClass.load(LoadedApkU.class, "android.app.LoadedApk");

    @MethodParams({ServiceConnection.class, Context.class, Handler.class, long.class})
    public static RefMethod<IServiceConnection> getServiceDispatcher;
}
