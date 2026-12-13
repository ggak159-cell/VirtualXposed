package com.lody.virtual.client.hook.providers;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.utils.Reflect;

import java.lang.reflect.Method;

/**
 * @author Lody
 */

public class ExternalProviderHook extends ProviderHook {

    public ExternalProviderHook(Object base) {
        super(base);
    }

    @Override
    protected void processArgs(Method method, Object... args) {
        if (args != null && args.length > 0 && args[0] != null) {
            if (args[0] instanceof String) {
                String pkg = (String) args[0];
                if (VirtualCore.get().isAppInstalled(pkg)) {
                    args[0] = VirtualCore.get().getHostPkg();
                }
            } else if (args[0].getClass().getName().equals("android.content.AttributionSource")) {
                try {
                    Object state = Reflect.on(args[0]).field("mAttributionSourceState").get();
                    if (state != null) {
                        String pkg = Reflect.on(state).field("packageName").get();
                        if (pkg != null && VirtualCore.get().isAppInstalled(pkg)) {
                            Reflect.on(state).set("packageName", VirtualCore.get().getHostPkg());
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
