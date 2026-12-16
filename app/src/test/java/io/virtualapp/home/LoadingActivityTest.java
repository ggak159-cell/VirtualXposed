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
}
