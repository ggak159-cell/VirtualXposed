package mirror.android.app;

import android.content.Intent;
import android.os.IBinder;

import mirror.MethodParams;
import mirror.RefClass;
import mirror.RefMethod;

/**
 * Mirror for android.app.IApplicationThread on Android 14+ (API 34+), where
 * scheduleBindService gained a trailing long flags parameter.
 */
public class IApplicationThreadU {
    public static Class<?> TYPE = RefClass.load(IApplicationThreadU.class, "android.app.IApplicationThread");

    @MethodParams({IBinder.class, Intent.class, boolean.class, int.class, long.class})
    public static RefMethod<Void> scheduleBindService;
}
