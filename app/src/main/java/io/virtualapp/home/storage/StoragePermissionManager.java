package io.virtualapp.home.storage;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

/**
 * Manages primary shared storage permissions across Android 8 through Android 16:
 * - Android 8-9 (API 26-28): runtime READ_EXTERNAL_STORAGE
 * - Android 10 (API 29): runtime READ_EXTERNAL_STORAGE + requestLegacyExternalStorage
 * - Android 11+ (API 30-36+): MANAGE_EXTERNAL_STORAGE special access
 */
public final class StoragePermissionManager {

    private static final String TAG = "StoragePermManager";
    public static final int REQUEST_CODE_READ_EXTERNAL_STORAGE = 1002;

    @Nullable
    private static volatile Boolean sExternalStorageManagerOverride;

    public enum PermissionStatus {
        GRANTED,
        DENIED_MANAGE_EXTERNAL_STORAGE,
        DENIED_READ_STORAGE,
        RESTRICTED_SCOPED_ANDROID_10
    }

    public enum SettingsLaunchResult {
        LAUNCHED_APP_SETTINGS,
        LAUNCHED_FALLBACK_SETTINGS,
        FAILED
    }

    private StoragePermissionManager() {
    }

    @VisibleForTesting
    public static void setExternalStorageManagerOverrideForTesting(@Nullable Boolean granted) {
        sExternalStorageManagerOverride = granted;
    }

    /**
     * Returns true on Android 11+ (API 30+) where MANAGE_EXTERNAL_STORAGE is required for
     * automatic filesystem scanning of primary shared storage.
     */
    public static boolean requiresManageExternalStorage() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
    }

    /**
     * Returns true on Android 10 (API 29).
     */
    public static boolean isAndroid10() {
        return Build.VERSION.SDK_INT == Build.VERSION_CODES.Q;
    }

    /**
     * Returns true on Android 6 through Android 10 where runtime READ_EXTERNAL_STORAGE is used.
     */
    public static boolean requiresReadExternalStorageRuntimePermission() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && Build.VERSION.SDK_INT < Build.VERSION_CODES.R;
    }

    /**
     * Evaluates the current primary shared storage permission state for the running Android API level.
     */
    @NonNull
    public static PermissionStatus getPermissionStatus(@Nullable Context context) {
        if (context == null) {
            return requiresManageExternalStorage()
                    ? PermissionStatus.DENIED_MANAGE_EXTERNAL_STORAGE
                    : PermissionStatus.DENIED_READ_STORAGE;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Boolean testOverride = sExternalStorageManagerOverride;
            if (testOverride != null) {
                return testOverride
                        ? PermissionStatus.GRANTED
                        : PermissionStatus.DENIED_MANAGE_EXTERNAL_STORAGE;
            }
            try {
                if (Environment.isExternalStorageManager()) {
                    return PermissionStatus.GRANTED;
                }
            } catch (Throwable t) {
                Log.w(TAG, "Failed to query Environment.isExternalStorageManager()", t);
            }
            return PermissionStatus.DENIED_MANAGE_EXTERNAL_STORAGE;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            boolean granted = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            if (!granted) {
                return PermissionStatus.DENIED_READ_STORAGE;
            }
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                try {
                    if (!Environment.isExternalStorageLegacy()) {
                        return PermissionStatus.RESTRICTED_SCOPED_ANDROID_10;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Failed to query Environment.isExternalStorageLegacy()", t);
                }
            }
            return PermissionStatus.GRANTED;
        }

        return PermissionStatus.GRANTED;
    }

    /**
     * Returns true if automatic filesystem scanning of primary shared storage is permitted.
     */
    public static boolean hasPrimaryStoragePermission(@Nullable Context context) {
        return getPermissionStatus(context) == PermissionStatus.GRANTED;
    }

    /**
     * Builds the app-specific "All files access" Settings intent for Android 11+.
     */
    @NonNull
    public static Intent createManageAppAllFilesAccessIntent(@NonNull Context context) {
        Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
        intent.setData(Uri.parse("package:" + context.getPackageName()));
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        return intent;
    }

    /**
     * Builds the general "All files access" Settings intent fallback for devices where the
     * per-app URI intent is unavailable or unsupported.
     */
    @NonNull
    public static Intent createManageAllFilesAccessFallbackIntent(@NonNull Context context) {
        Intent intent = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        return intent;
    }

    /**
     * Builds the standard Application Details Settings intent for legacy Android versions when
     * runtime permission has been permanently denied.
     */
    @NonNull
    public static Intent createAppDetailsSettingsIntent(@NonNull Context context) {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        intent.setData(Uri.parse("package:" + context.getPackageName()));
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        return intent;
    }

    /**
     * Opens the Android 11+ All files access Settings page for this app, falling back cleanly
     * to the global All files access list if the per-app page cannot be launched.
     */
    @NonNull
    public static SettingsLaunchResult openAllFilesAccessSettings(@Nullable Context context) {
        if (context == null) {
            return SettingsLaunchResult.FAILED;
        }
        Intent appIntent = createManageAppAllFilesAccessIntent(context);
        try {
            context.startActivity(appIntent);
            return SettingsLaunchResult.LAUNCHED_APP_SETTINGS;
        } catch (ActivityNotFoundException | SecurityException primaryError) {
            Log.w(TAG, "Per-app All files access settings unavailable, trying fallback", primaryError);
        } catch (Throwable primaryError) {
            Log.w(TAG, "Failed launching per-app All files access settings, trying fallback", primaryError);
        }

        Intent fallbackIntent = createManageAllFilesAccessFallbackIntent(context);
        try {
            context.startActivity(fallbackIntent);
            return SettingsLaunchResult.LAUNCHED_FALLBACK_SETTINGS;
        } catch (Throwable fallbackError) {
            Log.e(TAG, "Failed launching fallback All files access settings", fallbackError);
            return SettingsLaunchResult.FAILED;
        }
    }

    /**
     * Opens the standard App Info settings page as a fallback on Android 8-10 when the user
     * permanently denied READ_EXTERNAL_STORAGE.
     */
    public static boolean openAppDetailsSettings(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        try {
            context.startActivity(createAppDetailsSettingsIntent(context));
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "Failed to open app details settings", t);
            return false;
        }
    }

    /**
     * Requests legacy READ_EXTERNAL_STORAGE runtime permission from a Fragment on Android 8-10.
     */
    public static void requestLegacyReadPermission(@NonNull Fragment fragment) {
        fragment.requestPermissions(
                new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                REQUEST_CODE_READ_EXTERNAL_STORAGE
        );
    }

    /**
     * Returns true if the system runtime dialog rationale applies on Android 8-10.
     */
    public static boolean shouldShowLegacyRationale(@NonNull Activity activity) {
        return requiresReadExternalStorageRuntimePermission()
                && ActivityCompat.shouldShowRequestPermissionRationale(
                        activity, Manifest.permission.READ_EXTERNAL_STORAGE);
    }
}
