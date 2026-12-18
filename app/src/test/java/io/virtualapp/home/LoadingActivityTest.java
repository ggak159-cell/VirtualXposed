package io.virtualapp.home;

import android.app.AlertDialog;
import android.app.Application;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.compat.BundleCompat;
import com.lody.virtual.server.interfaces.IUiCallback;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;

import io.virtualapp.R;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class)
public class LoadingActivityTest {

    @Before
    public void setUp() {
        Diagnostics.clear();
    }

    @Test
    public void displaysDetailedErrorDialogWithoutSilentFinishWhenErrorIntentProvided() {
        Intent launchError = new Intent();
        launchError.putExtra("MODEL_ARGUMENT", "com.example.broken");
        launchError.putExtra("KEY_USER", 2);
        launchError.putExtra("KEY_ERROR_CODE", Diagnostics.VIRTUAL_PROCESS_START_FAILED);
        launchError.putExtra("KEY_ERROR_MESSAGE", "Unable to initialize child virtual process");

        try (ActivityController<LoadingActivity> controller =
                     Robolectric.buildActivity(LoadingActivity.class, launchError)) {
            LoadingActivity activity = controller.create().start().resume().get();
            assertFalse("LoadingActivity must stay open while error dialog is displayed",
                    activity.isFinishing());

            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull("Expected error AlertDialog when launch fails", dialog);
            assertTrue(dialog.isShowing());

            ShadowAlertDialog shadowDialog = org.robolectric.Shadows.shadowOf(dialog);
            assertEquals(activity.getString(R.string.open_app_failed), shadowDialog.getTitle().toString());
            String message = shadowDialog.getMessage().toString();
            assertTrue(message.contains(Diagnostics.VIRTUAL_PROCESS_START_FAILED));
            assertTrue(message.contains("com.example.broken"));
            assertTrue(message.contains("Unable to initialize child virtual process"));
        }
    }

    @Test
    public void displaysDetailedErrorDialogWhenTargetIntentMissing() {
        Intent missingTarget = new Intent();
        missingTarget.putExtra("MODEL_ARGUMENT", "com.example.notarget");
        missingTarget.putExtra("KEY_USER", 0);

        try (ActivityController<LoadingActivity> controller =
                     Robolectric.buildActivity(LoadingActivity.class, missingTarget)) {
            LoadingActivity activity = controller.create().start().resume().get();
            assertFalse(activity.isFinishing());

            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
            assertNotNull(Diagnostics.getLastError(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND));
        }
    }

    @Test
    public void onAppLaunchFailedImmediatelyDisplaysDialogAndCancelsTimeout() throws Exception {
        Intent targetIntent = new Intent(Intent.ACTION_MAIN);
        targetIntent.setPackage("com.vadhod.apkextractor");

        Intent launchIntent = new Intent();
        launchIntent.putExtra("MODEL_ARGUMENT", "com.vadhod.apkextractor");
        launchIntent.putExtra("KEY_USER", 0);
        launchIntent.putExtra("KEY_INTENT", targetIntent);

        try (ActivityController<LoadingActivity> controller =
                     Robolectric.buildActivity(LoadingActivity.class, launchIntent)) {
            LoadingActivity activity = controller.create().start().resume().get();

            Field cbField = LoadingActivity.class.getDeclaredField("mUiCallback");
            cbField.setAccessible(true);
            IUiCallback uiCallback = (IUiCallback) cbField.get(activity);
            assertNotNull(uiCallback);

            Bundle sender = targetIntent.getBundleExtra("_VA_|_sender_");
            assertNotNull(sender);
            IBinder binder = BundleCompat.getBinder(sender, "_VA_|_ui_callback_");
            assertNotNull(binder);

            uiCallback.onAppLaunchFailed(
                    "com.vadhod.apkextractor",
                    0,
                    Diagnostics.APPLICATION_BIND_FAILED,
                    "Target APK dex failed to bind"
            );
            ShadowLooper.idleMainLooper();

            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull("Expected immediate error dialog on onAppLaunchFailed", dialog);
            assertTrue(dialog.isShowing());
            String message = org.robolectric.Shadows.shadowOf(dialog).getMessage().toString();
            assertTrue(message.contains(Diagnostics.APPLICATION_BIND_FAILED));
            assertTrue(message.contains("com.vadhod.apkextractor"));
            assertTrue(message.contains("Target APK dex failed to bind"));
        }
    }

    @Test
    public void timeoutDoesNotLeakUnrelatedPackageDiagnosticIntoTargetAppError() throws Exception {
        Diagnostics.recordForPackage(
                Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND,
                "VirtualCore",
                "com.google.android.feedback",
                0,
                "No virtual launcher activity found for package=com.google.android.feedback userId=0",
                (String) null
        );

        Intent targetIntent = new Intent(Intent.ACTION_MAIN);
        targetIntent.setPackage("com.vadhod.apkextractor");

        Intent launchIntent = new Intent();
        launchIntent.putExtra("MODEL_ARGUMENT", "com.vadhod.apkextractor");
        launchIntent.putExtra("KEY_USER", 0);
        launchIntent.putExtra("KEY_INTENT", targetIntent);

        try (ActivityController<LoadingActivity> controller =
                     Robolectric.buildActivity(LoadingActivity.class, launchIntent)) {
            LoadingActivity activity = controller.create().start().resume().get();

            Field timeoutField = LoadingActivity.class.getDeclaredField("mTimeoutRunnable");
            timeoutField.setAccessible(true);
            Runnable timeoutRunnable = (Runnable) timeoutField.get(activity);
            if (timeoutRunnable != null) {
                timeoutRunnable.run();
                ShadowLooper.idleMainLooper();
                Thread.sleep(200);
                ShadowLooper.idleMainLooper();
            }

            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
            String message = org.robolectric.Shadows.shadowOf(dialog).getMessage().toString();
            assertFalse("Unrelated diagnostic for com.google.android.feedback must not be shown",
                    message.contains("com.google.android.feedback"));
            assertTrue(message.contains("com.vadhod.apkextractor"));
        }
    }

    @Test
    public void onAppOpenedConsumesTerminalStateSoSubsequentFailureDoesNotShowDialog() throws Exception {
        Intent targetIntent = new Intent(Intent.ACTION_MAIN);
        targetIntent.setPackage("com.sosauce.cutecalc");

        Intent launchIntent = new Intent();
        launchIntent.putExtra("MODEL_ARGUMENT", "com.sosauce.cutecalc");
        launchIntent.putExtra("KEY_USER", 0);
        launchIntent.putExtra("KEY_INTENT", targetIntent);

        try (ActivityController<LoadingActivity> controller =
                     Robolectric.buildActivity(LoadingActivity.class, launchIntent)) {
            LoadingActivity activity = controller.create().start().resume().get();

            Field cbField = LoadingActivity.class.getDeclaredField("mUiCallback");
            cbField.setAccessible(true);
            IUiCallback uiCallback = (IUiCallback) cbField.get(activity);
            assertNotNull(uiCallback);

            uiCallback.onAppOpened("com.sosauce.cutecalc", 0);
            ShadowLooper.idleMainLooper();
            assertTrue("Activity should finish after onAppOpened", activity.isFinishing());

            uiCallback.onAppLaunchFailed(
                    "com.sosauce.cutecalc",
                    0,
                    Diagnostics.STUB_ACTIVITY_FAILED,
                    "Late failure must be ignored"
            );
            ShadowLooper.idleMainLooper();

            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            if (dialog != null) {
                assertFalse("Dialog must not show after onAppOpened already finished launch", dialog.isShowing());
            }
        }
    }

    @Test
    public void timeoutDisplaysRecordedLaunchTimelineStages() throws Exception {
        Diagnostics.beginLaunchTimeline("com.sosauce.cutecalc", 0, "VActivityManager", "Preparing launch");
            Diagnostics.recordLaunchStage("com.sosauce.cutecalc", 0,
                    Diagnostics.LaunchStage.PROCESS_START, "VActivityManagerService", "pid=5555");

            java.util.concurrent.CountDownLatch unblockPrepare = new java.util.concurrent.CountDownLatch(1);
            android.content.pm.ActivityInfo ai = new android.content.pm.ActivityInfo();
            ai.packageName = "com.sosauce.cutecalc";
            ai.name = "com.sosauce.cutecalc.MainActivity";
            ai.processName = "com.sosauce.cutecalc";

            com.lody.virtual.server.interfaces.IPackageManager pmProxy =
                    (com.lody.virtual.server.interfaces.IPackageManager) java.lang.reflect.Proxy.newProxyInstance(
                            com.lody.virtual.server.interfaces.IPackageManager.class.getClassLoader(),
                            new Class<?>[] {com.lody.virtual.server.interfaces.IPackageManager.class},
                            (proxy, method, args) -> {
                                if ("resolveIntent".equals(method.getName())) {
                                    android.content.pm.ResolveInfo ri = new android.content.pm.ResolveInfo();
                                    ri.activityInfo = ai;
                                    return ri;
                                }
                                if ("getActivityInfo".equals(method.getName())) {
                                    return ai;
                                }
                                return null;
                            }
                    );
            com.lody.virtual.server.interfaces.IActivityManager amProxy =
                    (com.lody.virtual.server.interfaces.IActivityManager) java.lang.reflect.Proxy.newProxyInstance(
                            com.lody.virtual.server.interfaces.IActivityManager.class.getClassLoader(),
                            new Class<?>[] {com.lody.virtual.server.interfaces.IActivityManager.class},
                            (proxy, method, args) -> {
                                if ("prepareStartActivity".equals(method.getName())) {
                                    Diagnostics.recordLaunchStage("com.sosauce.cutecalc", 0,
                                            Diagnostics.LaunchStage.PROCESS_START, "VActivityManagerService", "pid=5555");
                                    unblockPrepare.await(5, java.util.concurrent.TimeUnit.SECONDS);
                                    return new Bundle();
                                }
                                return null;
                            }
                    );
            com.lody.virtual.client.ipc.VPackageManager.get().setSingletonForTesting(
                    new com.lody.virtual.helper.ipcbus.IPCSingleton<>(
                            com.lody.virtual.server.interfaces.IPackageManager.class, () -> pmProxy));
            com.lody.virtual.client.ipc.VActivityManager.get().setSingletonForTesting(
                    new com.lody.virtual.helper.ipcbus.IPCSingleton<>(
                            com.lody.virtual.server.interfaces.IActivityManager.class, () -> amProxy));

            Intent targetIntent = new Intent(Intent.ACTION_MAIN);
            targetIntent.setPackage("com.sosauce.cutecalc");

            Intent launchIntent = new Intent();
            launchIntent.putExtra("MODEL_ARGUMENT", "com.sosauce.cutecalc");
            launchIntent.putExtra("KEY_USER", 0);
            launchIntent.putExtra("KEY_INTENT", targetIntent);

            try (ActivityController<LoadingActivity> controller =
                         Robolectric.buildActivity(LoadingActivity.class, launchIntent)) {
                LoadingActivity activity = controller.create().start().resume().get();
                Thread.sleep(150);

                Field timeoutField = LoadingActivity.class.getDeclaredField("mTimeoutRunnable");
                timeoutField.setAccessible(true);
                Runnable timeoutRunnable = (Runnable) timeoutField.get(activity);
                if (timeoutRunnable != null) {
                    timeoutRunnable.run();
                    ShadowLooper.idleMainLooper();
                    Thread.sleep(200);
                    ShadowLooper.idleMainLooper();
                }

                AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
                assertNotNull(dialog);
                assertTrue(dialog.isShowing());
                String message = org.robolectric.Shadows.shadowOf(dialog).getMessage().toString();
                assertTrue("Timeout dialog should include launch timeline: " + message,
                        message.contains("PROCESS_START"));
            } finally {
                unblockPrepare.countDown();
                com.lody.virtual.client.ipc.VActivityManager.get().resetSingleton();
                com.lody.virtual.client.ipc.VPackageManager.get().resetSingleton();
            }
    }

    @Test
    public void deadServerRejectionClassifiesAsServerConnectionLostNotStubActivityFailed() throws Exception {
        com.lody.virtual.server.interfaces.IPackageManager pmProxy =
                (com.lody.virtual.server.interfaces.IPackageManager) java.lang.reflect.Proxy.newProxyInstance(
                        com.lody.virtual.server.interfaces.IPackageManager.class.getClassLoader(),
                        new Class<?>[] {com.lody.virtual.server.interfaces.IPackageManager.class},
                        (proxy, method, args) -> {
                            android.content.pm.ActivityInfo ai = new android.content.pm.ActivityInfo();
                            ai.packageName = "com.google.android.documentsui";
                            ai.name = "com.android.documentsui.files.FilesActivity";
                            ai.processName = "com.google.android.documentsui";
                            if ("getActivityInfo".equals(method.getName())) {
                                return ai;
                            }
                            if ("resolveIntent".equals(method.getName())) {
                                android.content.pm.ResolveInfo ri = new android.content.pm.ResolveInfo();
                                ri.activityInfo = ai;
                                return ri;
                            }
                            return null;
                        }
                );
        com.lody.virtual.server.interfaces.IActivityManager deadAm =
                (com.lody.virtual.server.interfaces.IActivityManager) java.lang.reflect.Proxy.newProxyInstance(
                        com.lody.virtual.server.interfaces.IActivityManager.class.getClassLoader(),
                        new Class<?>[] {com.lody.virtual.server.interfaces.IActivityManager.class},
                        (proxy, method, args) -> {
                            if ("prepareStartActivity".equals(method.getName())) {
                                throw new android.os.DeadObjectException("remote :x died");
                            }
                            return null;
                        }
                );
        com.lody.virtual.client.ipc.VPackageManager.get().setSingletonForTesting(
                new com.lody.virtual.helper.ipcbus.IPCSingleton<>(
                        com.lody.virtual.server.interfaces.IPackageManager.class, () -> pmProxy));
        com.lody.virtual.client.ipc.VActivityManager.get().setSingletonForTesting(
                new com.lody.virtual.helper.ipcbus.IPCSingleton<>(
                        com.lody.virtual.server.interfaces.IActivityManager.class, () -> deadAm));

        Intent targetIntent = new Intent(Intent.ACTION_MAIN);
        targetIntent.setPackage("com.google.android.documentsui");
        targetIntent.setClassName("com.google.android.documentsui", "com.android.documentsui.files.FilesActivity");

        Intent launchIntent = new Intent();
        launchIntent.putExtra("MODEL_ARGUMENT", "com.google.android.documentsui");
        launchIntent.putExtra("KEY_USER", 0);
        launchIntent.putExtra("KEY_INTENT", targetIntent);

        try (ActivityController<LoadingActivity> controller =
                     Robolectric.buildActivity(LoadingActivity.class, launchIntent)) {
            controller.create().start().resume().get();
            Thread.sleep(250);
            ShadowLooper.idleMainLooper();

            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull("Expected SERVER_CONNECTION_LOST error dialog", dialog);
            assertTrue(dialog.isShowing());
            String message = org.robolectric.Shadows.shadowOf(dialog).getMessage().toString();
            assertTrue("Expected SERVER_CONNECTION_LOST in dialog: " + message,
                    message.contains(Diagnostics.SERVER_CONNECTION_LOST));
            assertFalse("Must not misreport dead server as STUB_ACTIVITY_FAILED: " + message,
                    message.contains(Diagnostics.STUB_ACTIVITY_FAILED));
        } finally {
            com.lody.virtual.client.ipc.VActivityManager.get().resetSingleton();
            com.lody.virtual.client.ipc.VPackageManager.get().resetSingleton();
        }
    }

    @Test
    public void backgroundedLoadingActivityBringsSelfToFrontWhenLaunchFails() throws Exception {
        Intent targetIntent = new Intent(Intent.ACTION_MAIN);
        targetIntent.setPackage("com.android.chrome");

        Intent launchIntent = new Intent();
        launchIntent.putExtra("MODEL_ARGUMENT", "com.android.chrome");
        launchIntent.putExtra("KEY_USER", 0);
        launchIntent.putExtra("KEY_INTENT", targetIntent);

        try (ActivityController<LoadingActivity> controller =
                     Robolectric.buildActivity(LoadingActivity.class, launchIntent)) {
            LoadingActivity activity = controller.create().start().resume().pause().get();

            android.content.pm.ActivityInfo manifestInfo = activity.getPackageManager()
                    .getActivityInfo(activity.getComponentName(), 0);
            assertEquals("LoadingActivity must not have FLAG_NO_HISTORY so failures can surface",
                    0, manifestInfo.flags & android.content.pm.ActivityInfo.FLAG_NO_HISTORY);

            Field cbField = LoadingActivity.class.getDeclaredField("mUiCallback");
            cbField.setAccessible(true);
            IUiCallback uiCallback = (IUiCallback) cbField.get(activity);
            assertNotNull(uiCallback);

            uiCallback.onAppLaunchFailed(
                    "com.android.chrome",
                    0,
                    Diagnostics.STUB_ACTIVITY_FAILED,
                    "Window session rejected package"
            );
            ShadowLooper.idleMainLooper();

            Intent startedForeground = org.robolectric.Shadows.shadowOf(activity).getNextStartedActivity();
            assertNotNull("Expected backgrounded LoadingActivity to re-launch itself to front", startedForeground);
            assertEquals(Diagnostics.STUB_ACTIVITY_FAILED, startedForeground.getStringExtra("KEY_ERROR_CODE"));
            assertTrue(startedForeground.getStringExtra("KEY_ERROR_MESSAGE").contains("Window session rejected package"));
        }
    }
}
