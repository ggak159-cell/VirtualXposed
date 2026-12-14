package com.lody.virtual.remote;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.Build;

/**
 * @author Lody
 */

public class StubActivityRecord {
    public Intent intent;
    public ActivityInfo info;
    public ComponentName caller;
    public int userId;

    public StubActivityRecord(Intent intent, ActivityInfo info, ComponentName caller, int userId) {
        this.intent = intent;
        this.info = info;
        this.caller = caller;
        this.userId = userId;
    }

    @SuppressWarnings({"deprecation", "unchecked"})
    private static <T extends android.os.Parcelable> T getParcelableExtraSafe(Intent stub, String key, Class<T> clazz) {
        if (stub == null) {
            return null;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                return stub.getParcelableExtra(key, clazz);
            } catch (Throwable ignored) {
            }
        }
        Object raw = stub.getParcelableExtra(key);
        return clazz.isInstance(raw) ? (T) raw : null;
    }

    public StubActivityRecord(Intent stub) {
        if (stub != null) {
            this.intent = getParcelableExtraSafe(stub, "_VA_|_intent_", Intent.class);
            this.info = getParcelableExtraSafe(stub, "_VA_|_info_", ActivityInfo.class);
            this.caller = getParcelableExtraSafe(stub, "_VA_|_caller_", ComponentName.class);
            this.userId = stub.getIntExtra("_VA_|_user_id_", 0);
        }
    }

    public void saveToIntent(Intent stub) {
        if (stub == null) {
            return;
        }
        stub.putExtra("_VA_|_intent_", intent);
        stub.putExtra("_VA_|_info_", info);
        stub.putExtra("_VA_|_caller_", caller);
        stub.putExtra("_VA_|_user_id_", userId);
    }
}
