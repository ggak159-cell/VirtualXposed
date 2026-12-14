package com.lody.virtual.client.hook.proxies.pm;

import android.content.Context;
import android.os.Build;
import android.os.IInterface;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.hook.base.BinderInvocationStub;
import com.lody.virtual.client.hook.base.Inject;
import com.lody.virtual.client.hook.base.MethodInvocationProxy;
import com.lody.virtual.client.hook.base.MethodInvocationStub;
import com.lody.virtual.client.hook.base.ResultStaticMethodProxy;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.compat.BuildCompat;
import com.lody.virtual.helper.utils.Reflect;

import mirror.android.app.ActivityThread;

/**
 * @author Lody
 */
@Inject(MethodProxies.class)
public final class PackageManagerStub extends MethodInvocationProxy<MethodInvocationStub<IInterface>> {

    public PackageManagerStub() {
        super(new MethodInvocationStub<>(ActivityThread.sPackageManager != null ? ActivityThread.sPackageManager.get() : null));
    }

    @Override
    protected void onBindMethods() {
        super.onBindMethods();
        addMethodProxy(new ResultStaticMethodProxy("addPermissionAsync", true));
        addMethodProxy(new ResultStaticMethodProxy("addPermission", true));
        addMethodProxy(new ResultStaticMethodProxy("performDexOpt", true));
        addMethodProxy(new ResultStaticMethodProxy("performDexOptIfNeeded", false));
        addMethodProxy(new ResultStaticMethodProxy("performDexOptSecondary", true));
        addMethodProxy(new ResultStaticMethodProxy("addOnPermissionsChangeListener", 0));
        addMethodProxy(new ResultStaticMethodProxy("removeOnPermissionsChangeListener", 0));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            addMethodProxy(new ResultStaticMethodProxy("checkPackageStartable", 0));
        }
        if (BuildCompat.isOreo()) {
            addMethodProxy(new ResultStaticMethodProxy("notifyDexLoad", 0));
            addMethodProxy(new ResultStaticMethodProxy("notifyPackageUse", 0));
            addMethodProxy(new ResultStaticMethodProxy("setInstantAppCookie", false));
            addMethodProxy(new ResultStaticMethodProxy("isInstantApp", false));
        }

    }

    @Override
    public void inject() throws Throwable {
        final IInterface hookedPM = getInvocationStub().getProxyInterface();
        if (hookedPM == null || ActivityThread.sPackageManager == null) {
            Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED,
                    "PackageManagerStub cannot inject (hookedPM or sPackageManager is null)", null);
            return;
        }
        ActivityThread.sPackageManager.set(hookedPM);

        try {
            Object thread = ActivityThread.currentActivityThread != null ? ActivityThread.currentActivityThread.call() : null;
            if (thread != null) {
                Context systemContext = Reflect.on(thread).call("getSystemContext").get();
                Object systemContextPm = systemContext != null ? Reflect.on(systemContext).field("mPackageManager").get() : null;
                if (systemContextPm != null) {
                    Reflect.on(systemContextPm).set("mPM", hookedPM);
                }
            }
            Context hostContext = VirtualCore.get().getContext();
            if (hostContext != null && hostContext.getPackageManager() != null) {
                Reflect.on(hostContext.getPackageManager()).set("mPM", hookedPM);
            }
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED,
                    "PackageManagerStub failed updating cached mPM", e);
        }

        BinderInvocationStub pmHookBinder = new BinderInvocationStub(getInvocationStub().getBaseInterface());
        pmHookBinder.copyMethodProxies(getInvocationStub());
        pmHookBinder.replaceService("package");
    }

    @Override
    public boolean isEnvBad() {
        if (ActivityThread.sPackageManager == null) {
            return false;
        }
        return getInvocationStub().getProxyInterface() != ActivityThread.sPackageManager.get();
    }
}
