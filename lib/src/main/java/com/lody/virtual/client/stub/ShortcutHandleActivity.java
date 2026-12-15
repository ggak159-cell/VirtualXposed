package com.lody.virtual.client.stub;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.helper.Diagnostics;

import java.net.URISyntaxException;

/**
 * @author Lody
 */
public class ShortcutHandleActivity extends Activity {

    @SuppressWarnings("deprecation")
    private static Intent getParcelableIntentSafe(Bundle bundle, String key) {
        if (bundle == null) {
            return null;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                return bundle.getParcelable(key, Intent.class);
            } catch (Throwable ignored) {
            }
        }
        Object raw = bundle.getParcelable(key);
        return raw instanceof Intent ? (Intent) raw : null;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        if (intent == null) {
            finish();
            return;
        }
        int userId = intent.getIntExtra("_VA_|_user_id_", 0);
        String splashUri = intent.getStringExtra("_VA_|_splash_");
        String targetUri = intent.getStringExtra("_VA_|_uri_");
        Intent splashIntent = null;
        Intent targetIntent = null;
        if (splashUri != null) {
            try {
                splashIntent = Intent.parseUri(splashUri, 0);
            } catch (URISyntaxException e) {
                Diagnostics.record(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, "ShortcutHandleActivity",
                        "Invalid shortcut splash URI", e);
            }
        }
        if (targetUri != null) {
            try {
                targetIntent = Intent.parseUri(targetUri, 0);
            } catch (URISyntaxException e) {
                Diagnostics.record(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, "ShortcutHandleActivity",
                        "Invalid shortcut target URI", e);
            }
        }
        if (targetIntent == null) {
            Toast.makeText(this, "Unable to open cloned app shortcut: invalid target intent.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.ICE_CREAM_SANDWICH_MR1) {
            targetIntent.setSelector(null);
        }

        if (splashIntent == null) {
            try {
                Bundle prepared = VActivityManager.get().prepareStartActivity(targetIntent, userId);
                int result = prepared != null ? prepared.getInt("result", -1) : -1;
                boolean movedToFront = prepared != null && prepared.getBoolean("movedToFront", false);
                Intent stubIntent = getParcelableIntentSafe(prepared, "stubIntent");
                if (result < 0) {
                    String err = prepared != null ? prepared.getString(Diagnostics.EXTRA_ERROR_MESSAGE) : null;
                    Diagnostics.record(Diagnostics.STUB_ACTIVITY_FAILED, "ShortcutHandleActivity",
                            "Shortcut prepareStartActivity failed code=" + result + (err != null ? " " + err : ""), (String) null);
                    Toast.makeText(this, err != null ? err : "Unable to start cloned app from shortcut.", Toast.LENGTH_LONG).show();
                } else if (stubIntent != null) {
                    startActivity(stubIntent);
                } else if (!movedToFront) {
                    Diagnostics.record(Diagnostics.STUB_ACTIVITY_FAILED, "ShortcutHandleActivity",
                            "Shortcut prepareStartActivity returned result=" + result + " without stubIntent or movedToFront", (String) null);
                    Toast.makeText(this, "Unable to start cloned app from shortcut: missing stub target.", Toast.LENGTH_LONG).show();
                }
            } catch (Throwable e) {
                Diagnostics.record(Diagnostics.STUB_ACTIVITY_FAILED, "ShortcutHandleActivity",
                        "Shortcut launch failed", e);
                Toast.makeText(this, "Unable to start cloned app: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        } else {
            splashIntent.putExtra(Intent.EXTRA_INTENT, targetIntent);
            splashIntent.putExtra(Intent.EXTRA_CC, userId);
            startActivity(splashIntent);
        }
        finish();
    }

}
