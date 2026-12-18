package mirror.android.view;

import android.os.IInterface;

import mirror.RefClass;
import mirror.RefStaticMethod;
import mirror.RefStaticObject;

public class WindowManagerGlobal {
    public static Class<?> TYPE = RefClass.load(WindowManagerGlobal.class, "android.view.WindowManagerGlobal");
    public static RefStaticObject<IInterface> sWindowManagerService;
    public static RefStaticObject<IInterface> sWindowSession;
    public static RefStaticMethod<IInterface> getWindowSession;
}
