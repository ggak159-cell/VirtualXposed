package io.virtualapp.home;

import android.app.AlertDialog;
import android.app.Application;
import android.content.Intent;

import com.lody.virtual.helper.Diagnostics;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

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
}
