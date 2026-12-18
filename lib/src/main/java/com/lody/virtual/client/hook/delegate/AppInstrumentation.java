package com.lody.virtual.client.hook.delegate;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PersistableBundle;
import android.os.RemoteException;

import com.lody.virtual.client.VClientImpl;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.fixer.ActivityFixer;
import com.lody.virtual.client.fixer.ContextFixer;
import com.lody.virtual.client.interfaces.IInjector;
import com.lody.virtual.client.ipc.ActivityClientRecord;
import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.compat.BundleCompat;
import com.lody.virtual.os.VUserHandle;
import com.lody.virtual.server.interfaces.IUiCallback;

import mirror.android.app.ActivityThread;

/**
 * @author Lody
 */
public final class AppInstrumentation extends InstrumentationDelegate implements IInjector {

    private static final String TAG = AppInstrumentation.class.getSimpleName();

    private static AppInstrumentation gDefault;
    private volatile IBinder mPendingUiCallback;
    private volatile String mPendingCallbackPkg;

    private AppInstrumentation(Instrumentation base) {
        super(base);
    }

    public static AppInstrumentation getDefault() {
        if (gDefault == null) {
            synchronized (AppInstrumentation.class) {
                if (gDefault == null) {
                    gDefault = create();
                }
            }
        }
        return gDefault;
    }

    private static AppInstrumentation create() {
        Object thread = VirtualCore.mainThread();
        Instrumentation instrumentation = (thread != null && ActivityThread.mInstrumentation != null)
                ? ActivityThread.mInstrumentation.get(thread) : null;
        if (instrumentation instanceof AppInstrumentation) {
            return (AppInstrumentation) instrumentation;
        }
        return new AppInstrumentation(instrumentation);
    }


    @Override
    public void inject() throws Throwable {
        Object thread = VirtualCore.mainThread();
        if (thread == null || ActivityThread.mInstrumentation == null) {
            return;
        }
        Instrumentation current = ActivityThread.mInstrumentation.get(thread);
        if (current != null && !(current instanceof AppInstrumentation)) {
            base = current;
        } else if (base == null) {
            base = new Instrumentation();
        }
        ActivityThread.mInstrumentation.set(thread, this);
    }

    @Override
    public boolean isEnvBad() {
        Object thread = VirtualCore.mainThread();
        if (thread == null || ActivityThread.mInstrumentation == null) {
            return false;
        }
        return !(ActivityThread.mInstrumentation.get(thread) instanceof AppInstrumentation);
    }

    @Override
    public Activity newActivity(ClassLoader cl, String className, Intent intent)
            throws InstantiationException, IllegalAccessException, ClassNotFoundException {
        try {
            return super.newActivity(cl, className, intent);
        } catch (ClassNotFoundException e) {
            if (VClientImpl.get().isBound()) {
                android.content.pm.ApplicationInfo appInfo = VClientImpl.get().getCurrentApplicationInfo();
                if (appInfo != null) {
                    ClassLoader appCl = VClientImpl.get().getClassLoader(appInfo);
                    if (appCl != null && appCl != cl) {
                        return super.newActivity(appCl, className, intent);
                    }
                }
            }
            String pkg = VClientImpl.get().getCurrentPackage();
            if (pkg == null && intent != null) {
                pkg = intent.getPackage();
                if (pkg == null && intent.getComponent() != null) {
                    pkg = intent.getComponent().getPackageName();
                }
            }
            Diagnostics.reportLaunchFailure(intent, pkg, VUserHandle.myUserId(),
                    Diagnostics.CLASSLOADER_INITIALIZATION_FAILED, TAG,
                    "Unable to load activity class " + className, e);
            throw e;
        }
    }

    private void prepareVirtualActivityCreate(Activity activity) {
        VirtualCore.get().getComponentDelegate().beforeActivityCreate(activity);
        com.lody.virtual.client.core.InvocationStubManager.getInstance().checkEnv(
                com.lody.virtual.client.hook.proxies.window.WindowManagerStub.class);
        if (activity != null && activity.getIntent() != null) {
            try {
                Bundle senderBundle = activity.getIntent().getBundleExtra("_VA_|_sender_");
                if (senderBundle != null) {
                    IBinder cb = BundleCompat.getBinder(senderBundle, "_VA_|_ui_callback_");
                    if (cb != null) {
                        synchronized (this) {
                            mPendingUiCallback = cb;
                            mPendingCallbackPkg = VClientImpl.get().getCurrentPackage();
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        IBinder token = mirror.android.app.Activity.mToken != null ? mirror.android.app.Activity.mToken.get(activity) : null;
        ActivityClientRecord r = VActivityManager.get().getActivityRecord(token);
        if (r != null) {
            r.activity = activity;
        }
        ContextFixer.fixContext(activity);
        ActivityFixer.fixActivity(activity);
        ActivityInfo info = r != null ? r.info : null;
        if (info != null) {
            if (info.theme != 0) {
                activity.setTheme(info.theme);
            } else {
                activity.setTheme(android.R.style.Theme_DeviceDefault_Light_NoActionBar);
            }
            if (activity.getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    && info.screenOrientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
                activity.setRequestedOrientation(info.screenOrientation);
            }
        } else if (activity != null) {
            activity.setTheme(android.R.style.Theme_DeviceDefault_Light_NoActionBar);
        }
        String pkg = info != null ? info.packageName : VClientImpl.get().getCurrentPackage();
        Diagnostics.recordLaunchStage(pkg, VUserHandle.myUserId(),
                Diagnostics.LaunchStage.ACTIVITY_CREATED, TAG,
                activity != null ? activity.getClass().getName() : null);
    }

    private void reportActivityLifecycleFailure(Activity activity, String stage, Throwable t) {
        Intent intent = activity != null ? activity.getIntent() : null;
        String pkg = VClientImpl.get().getCurrentPackage();
        if (pkg == null && activity != null) {
            pkg = activity.getPackageName();
        }
        int userId = VUserHandle.myUserId();
        String cls = activity != null ? activity.getClass().getName() : "unknown";
        Diagnostics.DiagnosticRecord rec = Diagnostics.reportLaunchFailure(
                intent, pkg, userId, Diagnostics.STUB_ACTIVITY_FAILED, TAG,
                stage + " failed for " + cls, t);
        IBinder cbToken;
        synchronized (this) {
            cbToken = mPendingUiCallback;
        }
        if (cbToken != null) {
            try {
                IUiCallback callback = IUiCallback.Stub.asInterface(cbToken);
                if (callback != null) {
                    callback.onAppLaunchFailed(pkg, userId, Diagnostics.STUB_ACTIVITY_FAILED, rec.toString());
                }
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void callActivityOnCreate(Activity activity, Bundle icicle) {
        if (icicle != null) {
            BundleCompat.clearParcelledData(icicle);
        }
        if (!VirtualCore.get().isVAppProcess()) {
            super.callActivityOnCreate(activity, icicle);
            return;
        }
        try {
            prepareVirtualActivityCreate(activity);
            super.callActivityOnCreate(activity, icicle);
            VirtualCore.get().getComponentDelegate().afterActivityCreate(activity);
        } catch (Throwable t) {
            reportActivityLifecycleFailure(activity, "onCreate", t);
            throw t;
        }
    }

    @Override
    public void callActivityOnCreate(Activity activity, Bundle icicle, PersistableBundle persistentState) {
        if (icicle != null) {
            BundleCompat.clearParcelledData(icicle);
        }
        if (!VirtualCore.get().isVAppProcess()) {
            super.callActivityOnCreate(activity, icicle, persistentState);
            return;
        }
        try {
            prepareVirtualActivityCreate(activity);
            super.callActivityOnCreate(activity, icicle, persistentState);
            VirtualCore.get().getComponentDelegate().afterActivityCreate(activity);
        } catch (Throwable t) {
            reportActivityLifecycleFailure(activity, "onCreate", t);
            throw t;
        }
    }

    @Override
    public void callActivityOnResume(Activity activity) {
        if (!VirtualCore.get().isVAppProcess()) {
            super.callActivityOnResume(activity);
            return;
        }
        String resumedPkg = VClientImpl.get().getCurrentPackage();
        int userId = VUserHandle.myUserId();
        Diagnostics.recordLaunchStage(resumedPkg, userId,
                Diagnostics.LaunchStage.ACTIVITY_RESUMED, TAG,
                activity != null ? activity.getClass().getName() : null);
        try {
            com.lody.virtual.client.core.InvocationStubManager.getInstance().checkEnv(
                    com.lody.virtual.client.hook.proxies.window.WindowManagerStub.class);
            VirtualCore.get().getComponentDelegate().beforeActivityResume(activity);
            VActivityManager.get().onActivityResumed(activity);
            super.callActivityOnResume(activity);
            VirtualCore.get().getComponentDelegate().afterActivityResume(activity);
        } catch (Throwable t) {
            reportActivityLifecycleFailure(activity, "onResume", t);
            throw t;
        }
        IBinder callbackToken = null;
        Intent intent = activity != null ? activity.getIntent() : null;
        if (intent != null) {
            try {
                Bundle bundle = intent.getBundleExtra("_VA_|_sender_");
                if (bundle != null) {
                    callbackToken = BundleCompat.getBinder(bundle, "_VA_|_ui_callback_");
                }
            } catch (Throwable ignored) {
            }
        }
        synchronized (this) {
            if (callbackToken == null) {
                callbackToken = mPendingUiCallback;
            }
            if (callbackToken != null && callbackToken == mPendingUiCallback) {
                mPendingUiCallback = null;
                mPendingCallbackPkg = null;
            } else if (callbackToken == mPendingUiCallback) {
                mPendingUiCallback = null;
            }
        }
        if (callbackToken != null) {
            try {
                IUiCallback callback = IUiCallback.Stub.asInterface(callbackToken);
                if (callback != null) {
                    String pkg = resumedPkg;
                    if (pkg == null) {
                        pkg = mPendingCallbackPkg;
                    }
                    if (pkg == null && activity != null) {
                        pkg = activity.getPackageName();
                    }
                    Diagnostics.recordLaunchStage(pkg, userId,
                            Diagnostics.LaunchStage.CALLBACK_OPENED, TAG, "onAppOpened");
                    callback.onAppOpened(pkg, userId);
                }
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }
    }


    @Override
    public void callActivityOnDestroy(Activity activity) {
        VirtualCore.get().getComponentDelegate().beforeActivityDestroy(activity);
        super.callActivityOnDestroy(activity);
        VirtualCore.get().getComponentDelegate().afterActivityDestroy(activity);
    }

    @Override
    public void callActivityOnPause(Activity activity) {
        VirtualCore.get().getComponentDelegate().beforeActivityPause(activity);
        super.callActivityOnPause(activity);
        VirtualCore.get().getComponentDelegate().afterActivityPause(activity);
    }


    @Override
    public void callApplicationOnCreate(Application app) {
        super.callApplicationOnCreate(app);
    }

}
