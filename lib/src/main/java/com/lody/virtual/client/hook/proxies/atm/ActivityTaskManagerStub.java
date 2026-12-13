package com.lody.virtual.client.hook.proxies.atm;

import android.annotation.TargetApi;

import com.lody.virtual.client.hook.base.BinderInvocationProxy;
import com.lody.virtual.client.hook.base.Inject;
import com.lody.virtual.helper.utils.Reflect;

import mirror.android.app.IActivityTaskManager;
import mirror.android.util.Singleton;

//
// Created by Swift Gan on 2019/3/18.
//

//Android Q Task Manager
@Inject(MethodProxies.class)
@TargetApi(29)
public class ActivityTaskManagerStub extends BinderInvocationProxy {

    public ActivityTaskManagerStub() {
        super(IActivityTaskManager.Stub.asInterface, "activity_task");
    }

    @Override
    public void inject() throws Throwable {
        super.inject();
        try {
            Object singleton = Reflect.on("android.app.ActivityTaskManager").field("IActivityTaskManagerSingleton").get();
            if (singleton != null && Singleton.mInstance != null) {
                Reflect.on("android.app.ActivityTaskManager").call("getService");
                Singleton.mInstance.set(singleton, getInvocationStub().getProxyInterface());
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public boolean isEnvBad() {
        if (super.isEnvBad()) {
            return true;
        }
        try {
            Object current = Reflect.on("android.app.ActivityTaskManager").call("getService").get();
            return current != null && current != getInvocationStub().getProxyInterface();
        } catch (Throwable ignored) {
            return false;
        }
    }
}
