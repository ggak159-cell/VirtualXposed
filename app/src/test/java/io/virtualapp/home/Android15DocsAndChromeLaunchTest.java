package io.virtualapp.home;

import android.app.AlertDialog;
import android.app.Application;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.os.Bundle;

import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.client.ipc.VPackageManager;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.compat.ActivityManagerCompat;
import com.lody.virtual.helper.ipcbus.IPCSingleton;
import com.lody.virtual.server.interfaces.IActivityManager;
import com.lody.virtual.server.interfaces.IPackageManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Proxy;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class)
public class Android15DocsAndChromeLaunchTest {

    @Before
    public void setUp() {
        Diagnostics.clear();
    }

    @After
    public void tearDown() {
        VActivityManager.get().resetSingleton();
        VPackageManager.get().resetSingleton();
        Diagnostics.clear();
    }

    @Test
    public void test16_loadingActivityDisplaysChromeProviderFailureWithMergedTimelineAndDocsPmResolveFailure() throws Exception {
        // Scenario 1: Chrome fails at stub provider initialization; LoadingActivity must preserve
        // PROVIDER_INITIALIZATION_FAILED and merged PREPARE_REQUEST -> PM_RESOLVE -> PROCESS_START timeline
        ActivityInfo chromeAi = new ActivityInfo();
        chromeAi.packageName = "com.android.chrome";
        chromeAi.name = "com.google.android.apps.chrome.Main";
        chromeAi.processName = "com.android.chrome";

        IPackageManager pmProxy = (IPackageManager) Proxy.newProxyInstance(
                IPackageManager.class.getClassLoader(),
                new Class<?>[]{IPackageManager.class},
                (proxy, method, args) -> {
                    if ("getActivityInfo".equals(method.getName())) {
                        return chromeAi;
                    }
                    if ("resolveIntent".equals(method.getName())) {
                        ResolveInfo ri = new ResolveInfo();
                        ri.activityInfo = chromeAi;
                        return ri;
                    }
                    return null;
                }
        );
        IActivityManager amProxy = (IActivityManager) Proxy.newProxyInstance(
                IActivityManager.class.getClassLoader(),
                new Class<?>[]{IActivityManager.class},
                (proxy, method, args) -> {
                    if ("prepareStartActivity".equals(method.getName())) {
                        Bundle res = new Bundle();
                        res.putInt("result", ActivityManagerCompat.START_ABORTED);
                        Diagnostics.writeErrorToBundle(res, Diagnostics.PROVIDER_INITIALIZATION_FAILED,
                                "StubContentProvider call returned null for authority=io.virtualapp.sandvxposed.virtual_stub_0 pkg=com.android.chrome");
                        res.putString(Diagnostics.EXTRA_TIMELINE,
                                "PROCESS_START -> LAUNCH_FAILED (StubContentProvider null)");
                        return res;
                    }
                    return null;
                }
        );
        VPackageManager.get().setSingletonForTesting(new IPCSingleton<>(IPackageManager.class, () -> pmProxy));
        VActivityManager.get().setSingletonForTesting(new IPCSingleton<>(IActivityManager.class, () -> amProxy));

        Intent chromeTarget = new Intent(Intent.ACTION_MAIN);
        chromeTarget.setPackage("com.android.chrome");
        chromeTarget.setClassName("com.android.chrome", "com.google.android.apps.chrome.Main");

        Intent chromeLaunch = new Intent();
        chromeLaunch.putExtra("MODEL_ARGUMENT", "com.android.chrome");
        chromeLaunch.putExtra("KEY_USER", 0);
        chromeLaunch.putExtra("KEY_INTENT", chromeTarget);

        try (ActivityController<LoadingActivity> controller =
                     Robolectric.buildActivity(LoadingActivity.class, chromeLaunch)) {
            controller.create().start().resume().get();
            Thread.sleep(250);
            ShadowLooper.idleMainLooper();

            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull("Expected Chrome failure dialog", dialog);
            assertTrue(dialog.isShowing());
            String message = Shadows.shadowOf(dialog).getMessage().toString();
            assertTrue("Expected PROVIDER_INITIALIZATION_FAILED in Chrome dialog: " + message,
                    message.contains(Diagnostics.PROVIDER_INITIALIZATION_FAILED));
            assertFalse("Must not mask provider init failure with STUB_ACTIVITY_FAILED: " + message,
                    message.contains(Diagnostics.STUB_ACTIVITY_FAILED));
            assertTrue("Expected merged timeline with PREPARE_REQUEST & PROCESS_START: " + message,
                    message.contains("PREPARE_REQUEST") && message.contains("PROCESS_START"));
        }

        // Scenario 2: Docs cannot resolve ActivityInfo when virtual PM lacks component metadata -> classifies cleanly
        Diagnostics.clear();
        IPackageManager emptyPm = (IPackageManager) Proxy.newProxyInstance(
                IPackageManager.class.getClassLoader(),
                new Class<?>[]{IPackageManager.class},
                (proxy, method, args) -> null
        );
        VPackageManager.get().setSingletonForTesting(new IPCSingleton<>(IPackageManager.class, () -> emptyPm));

        Intent docsTarget = new Intent(Intent.ACTION_MAIN);
        docsTarget.setPackage("com.google.android.apps.docs");
        Intent docsLaunch = new Intent();
        docsLaunch.putExtra("MODEL_ARGUMENT", "com.google.android.apps.docs");
        docsLaunch.putExtra("KEY_USER", 0);
        docsLaunch.putExtra("KEY_INTENT", docsTarget);

        try (ActivityController<LoadingActivity> controller =
                     Robolectric.buildActivity(LoadingActivity.class, docsLaunch)) {
            controller.create().start().resume().get();
            Thread.sleep(250);
            ShadowLooper.idleMainLooper();

            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull("Expected Docs launcher resolution failure dialog", dialog);
            assertTrue(dialog.isShowing());
            String message = Shadows.shadowOf(dialog).getMessage().toString();
            assertTrue("Expected LAUNCH_ACTIVITY_NOT_FOUND in Docs dialog: " + message,
                    message.contains(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND));
            assertTrue("Expected PM_RESOLVE stage in timeline: " + message,
                    message.contains("PM_RESOLVE"));
            assertFalse("Must not report STUB_ACTIVITY_FAILED for PM resolution failure: " + message,
                    message.contains(Diagnostics.STUB_ACTIVITY_FAILED));
        }
    }
}
