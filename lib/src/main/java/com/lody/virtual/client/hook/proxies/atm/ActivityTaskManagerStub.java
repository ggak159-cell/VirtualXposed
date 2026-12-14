package com.lody.virtual.client.hook.proxies.atm;

import android.annotation.TargetApi;

import com.lody.virtual.client.hook.base.BinderInvocationProxy;
import com.lody.virtual.client.hook.base.Inject;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.utils.Reflect;
import com.lody.virtual.helper.utils.VLog;

import mirror.android.app.ActivityTaskManager;
import mirror.android.app.IActivityTaskManager;
import mirror.android.util.Singleton;

//
// Created by Swift Gan on 2019/3/18.
//

//Android Q Task Manager
@Inject(MethodProxies.class)
@TargetApi(29)
public class ActivityTaskManagerStub extends BinderInvocationProxy {

    private static final String TAG = "ActivityTaskManagerStub";

    public ActivityTaskManagerStub() {
        super(IActivityTaskManager.Stub.asInterface, "activity_task");
    }

    @Override
    public void inject() throws Throwable {
        super.inject();
        try {
            Object singleton = ActivityTaskManager.IActivityTaskManagerSingleton != null
                    ? ActivityTaskManager.IActivityTaskManagerSingleton.get()
                    : Reflect.on("android.app.ActivityTaskManager").field("IActivityTaskManagerSingleton").get();
            if (singleton != null && Singleton.mInstance != null) {
                if (ActivityTaskManager.getService != null) {
                    ActivityTaskManager.getService.call();
                } else {
                    Reflect.on("android.app.ActivityTaskManager").call("getService");
                }
                Singleton.mInstance.set(singleton, getInvocationStub().getProxyInterface());
            } else {
                Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED,
                        "IActivityTaskManagerSingleton unavailable on API " + android.os.Build.VERSION.SDK_INT, null);
            }
        } catch (Throwable e) {
            VLog.e(TAG, "ActivityTaskManagerStub inject failed: " + e);
            Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED,
                    "ActivityTaskManagerStub singleton injection failed", e);
        }
    }

    @Override
    public boolean isEnvBad() {
        if (super.isEnvBad()) {
            return true;
        }
        try {
            Object current = ActivityTaskManager.getService != null
                    ? ActivityTaskManager.getService.call()
                    : Reflect.on("android.app.ActivityTaskManager").call("getService").get();
            return current != null && current != getInvocationStub().getProxyInterface();
        } catch (Throwable e) {
            VLog.w(TAG, "Unable to inspect ActivityTaskManager.getService(): " + e.getMessage());
            return true;
        }
    }
}
