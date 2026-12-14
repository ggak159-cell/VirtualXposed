package mirror.android.app;

import android.os.IInterface;

import mirror.RefClass;
import mirror.RefStaticMethod;
import mirror.RefStaticObject;

public class ActivityTaskManager {
    public static Class<?> TYPE = RefClass.load(ActivityTaskManager.class, "android.app.ActivityTaskManager");
    public static RefStaticObject<Object> IActivityTaskManagerSingleton;
    public static RefStaticMethod<IInterface> getService;
}
