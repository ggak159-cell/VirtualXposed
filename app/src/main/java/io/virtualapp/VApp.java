package io.virtualapp;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import androidx.multidex.MultiDexApplication;

import com.flurry.android.FlurryAgent;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.stub.VASettings;
import com.lody.virtual.helper.utils.OSUtils;
import com.lody.virtual.sandxposed.SandXposed;
import com.swift.sandhook.SandHook;
import com.swift.sandhook.SandHookConfig;
import com.trend.lazyinject.buildmap.Auto_ComponentBuildMap;
import com.trend.lazyinject.lib.LazyInject;

import io.virtualapp.delegate.MyAppRequestListener;
import io.virtualapp.delegate.MyComponentDelegate;
import io.virtualapp.delegate.MyPhoneInfoDelegate;
import io.virtualapp.delegate.MyTaskDescriptionDelegate;
import jonathanfinerty.once.Once;

/**
 * @author Lody
 */
public class VApp extends MultiDexApplication {

    private static VApp gApp;
    private SharedPreferences mPreferences;

    public static VApp getApp() {
        return gApp;
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        com.lody.virtual.helper.compat.HiddenApiCompat.exemptAll();
        try {
            final Thread.UncaughtExceptionHandler defaultHandler = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, ex) -> {
                android.util.Log.e("VA_CRASH", "Uncaught exception in PID " + android.os.Process.myPid() + " thread [" + thread.getName() + "]: " + ex.getMessage(), ex);
                try {
                    java.io.File crashFile = new java.io.File(base.getFilesDir(), "last_crash.log");
                    java.io.FileWriter fw = new java.io.FileWriter(crashFile, false);
                    java.io.PrintWriter pw = new java.io.PrintWriter(fw);
                    ex.printStackTrace(pw);
                    pw.flush();
                    pw.close();
                } catch (Throwable ignored) {
                }
                if (defaultHandler != null) {
                    defaultHandler.uncaughtException(thread, ex);
                }
            });
        } catch (Throwable ignored) {
        }
        try {
            SandXposed.init();
        } catch (Throwable e) {
            com.lody.virtual.helper.Diagnostics.record(
                    com.lody.virtual.helper.Diagnostics.XPOSED_FRAMEWORK_INITIALIZATION_FAILED,
                    "SandXposed.init threw during attachBaseContext", e);
        }
        mPreferences = base.getSharedPreferences("va", Context.MODE_PRIVATE);
        VASettings.ENABLE_IO_REDIRECT = true;
        VASettings.ENABLE_INNER_SHORTCUT = false;
        try {
            VirtualCore.get().startup(base);
        } catch (Throwable e) {
            e.printStackTrace();
            com.lody.virtual.helper.SubsystemState.markFailed(
                    com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_PROCESS_MANAGER,
                    "VApp",
                    "VirtualCore.startup failed: " + e.getMessage());
            com.lody.virtual.helper.Diagnostics.record(
                    com.lody.virtual.helper.Diagnostics.VIRTUAL_PROCESS_START_FAILED,
                    "VirtualCore.startup failed in attachBaseContext", e);
        }
    }

    @Override
    public void onCreate() {
        gApp = this;
        super.onCreate();
        try {
            lazyInjectInit();
        } catch (Throwable e) {
            e.printStackTrace();
        }
        VirtualCore virtualCore = VirtualCore.get();
        virtualCore.initialize(new VirtualCore.VirtualInitializer() {

            @Override
            public void onMainProcess() {
                try {
                    Once.initialise(VApp.this);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
                io.virtualapp.abs.ui.VUiKit.defer().when(() -> {
                    try {
                        VirtualCore.get().waitForEngine();
                    } catch (Throwable e) {
                        e.printStackTrace();
                    }
                });
                try {
                    new FlurryAgent.Builder()
                            .withLogEnabled(false)
                            .withListener(() -> {
                                // nothing
                            })
                            .build(VApp.this, "48RJJP7ZCZZBB6KMMWW5");
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }

            @Override
            public void onVirtualProcess() {
                //listener components
                virtualCore.setComponentDelegate(new MyComponentDelegate());
                //fake phone imei,macAddress,BluetoothAddress
                virtualCore.setPhoneInfoDelegate(new MyPhoneInfoDelegate());
                //fake task description's icon and title
                virtualCore.setTaskDescriptionDelegate(new MyTaskDescriptionDelegate());
            }

            @Override
            public void onServerProcess() {
                virtualCore.setAppRequestListener(new MyAppRequestListener(VApp.this));
                virtualCore.addVisibleOutsidePackage("com.tencent.mobileqq");
                virtualCore.addVisibleOutsidePackage("com.tencent.mobileqqi");
                virtualCore.addVisibleOutsidePackage("com.tencent.minihd.qq");
                virtualCore.addVisibleOutsidePackage("com.tencent.qqlite");
                virtualCore.addVisibleOutsidePackage("com.facebook.katana");
                virtualCore.addVisibleOutsidePackage("com.whatsapp");
                virtualCore.addVisibleOutsidePackage("com.tencent.mm");
                virtualCore.addVisibleOutsidePackage("com.immomo.momo");
            }
        });
    }

    public static SharedPreferences getPreferences() {
        return getApp().mPreferences;
    }

    private void lazyInjectInit() {
        LazyInject.init(this);
        LazyInject.addBuildMap(Auto_ComponentBuildMap.class);
    }

}
