package com.lody.virtual.client.hook.proxies.window.session;

import android.view.WindowManager;

import com.lody.virtual.client.fixer.AttributionSourceUtils;
import com.lody.virtual.client.hook.base.StaticMethodProxy;

import java.lang.reflect.Method;

/**
 * @author Lody
 */
/*package*/ class BaseMethodProxy extends StaticMethodProxy {

    public BaseMethodProxy(String name) {
        super(name);
    }

    @Override
    public Object call(Object who, Method method, Object... args) throws Throwable {
        if (args != null) {
            String hostPkg = getHostPkg();
            String appPkg = getAppPkg();
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (arg == null) {
                    continue;
                }
                if (arg instanceof WindowManager.LayoutParams) {
                    WindowManager.LayoutParams attrs = (WindowManager.LayoutParams) arg;
                    attrs.packageName = hostPkg;
                } else if (AttributionSourceUtils.isAttributionSource(arg)
                        || AttributionSourceUtils.isAttributionSourceState(arg)) {
                    AttributionSourceUtils.rewriteAttributionSource(arg);
                } else if (arg instanceof String && appPkg != null && appPkg.equals(arg)) {
                    args[i] = hostPkg;
                }
            }
        }
        return method.invoke(who, args);
    }
}
