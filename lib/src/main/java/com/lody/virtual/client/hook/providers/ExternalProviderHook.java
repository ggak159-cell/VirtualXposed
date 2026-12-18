package com.lody.virtual.client.hook.providers;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.fixer.AttributionSourceUtils;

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
        super.processArgs(method, args);
        if (args != null) {
            String hostPkg = VirtualCore.get().getHostPkg();
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (arg instanceof String) {
                    String pkg = (String) arg;
                    if (VirtualCore.get().isAppInstalled(pkg)) {
                        args[i] = hostPkg;
                    }
                } else if (AttributionSourceUtils.isAttributionSource(arg)
                        || AttributionSourceUtils.isAttributionSourceState(arg)) {
                    AttributionSourceUtils.rewriteAttributionSource(arg);
                }
            }
        }
    }
}
