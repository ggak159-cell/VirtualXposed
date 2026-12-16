package io.virtualapp.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.RemoteException;
import android.text.TextUtils;
import android.widget.ImageView;
import android.widget.TextView;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.compat.ActivityManagerCompat;
import com.lody.virtual.remote.InstalledAppInfo;

import java.util.List;
import java.util.Locale;

import io.virtualapp.R;
import io.virtualapp.abs.ui.VActivity;
import io.virtualapp.abs.ui.VUiKit;
import io.virtualapp.home.models.PackageAppData;
import io.virtualapp.home.repo.PackageAppDataStorage;
import io.virtualapp.widgets.EatBeansView;

/**
 * Handles virtual application launch preparation, foreground stub execution,
 * multi-launcher selection, and detailed error reporting.
 */
public class LoadingActivity extends VActivity {

    private static final String PKG_NAME_ARGUMENT = "MODEL_ARGUMENT";
    private static final String KEY_INTENT = "KEY_INTENT";
    private static final String KEY_USER = "KEY_USER";
    private static final String KEY_ERROR_CODE = "KEY_ERROR_CODE";
    private static final String KEY_ERROR_MESSAGE = "KEY_ERROR_MESSAGE";
    private static final long LAUNCH_TIMEOUT_MS = 15000L;

    private PackageAppData appModel;
    private EatBeansView loadingView;
    private volatile boolean mOpened;
    private volatile boolean mDialogShown;
    private String mPackageName;
    private int mUserId;
    private Runnable mTimeoutRunnable;

    public static void launch(Context context, String packageName, int userId) {
        if (context == null) {
            return;
        }
        List<ResolveInfo> launchActivities = VirtualCore.get().getLaunchActivities(packageName, userId);
        if (launchActivities == null || launchActivities.isEmpty()) {
            InstalledAppInfo installed = VirtualCore.get().getInstalledAppInfo(packageName, 0);
            String detail = installed == null
                    ? ("Package " + packageName + " is not installed in the virtual environment.")
                    : ("No launchable ACTION_MAIN activity was resolved in the virtual PackageManager for " + packageName + ".");
            Diagnostics.recordForPackage(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, "LoadingActivity",
                    packageName, userId, detail, (String) null);
            showLaunchFailureBeforeActivity(context, packageName, userId, Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, detail);
            return;
        }

        if (launchActivities.size() > 1 && context instanceof Activity && !((Activity) context).isFinishing()) {
            Activity hostActivity = (Activity) context;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && hostActivity.isDestroyed()) {
                Intent primary = VirtualCore.get().buildLaunchIntent(launchActivities.get(0));
                startLoadingActivity(context, packageName, primary, userId);
                return;
            }
            PackageManager pm = context.getPackageManager();
            CharSequence[] labels = new CharSequence[launchActivities.size()];
            for (int i = 0; i < launchActivities.size(); i++) {
                ResolveInfo ri = launchActivities.get(i);
                CharSequence label = null;
                try {
                    label = ri.loadLabel(pm);
                } catch (Throwable ignored) {
                }
                if (TextUtils.isEmpty(label) && ri.activityInfo != null) {
                    label = ri.activityInfo.name;
                }
                labels[i] = label != null ? label : ("Activity #" + (i + 1));
            }
            new AlertDialog.Builder(hostActivity)
                    .setTitle(R.string.select_launcher_activity)
                    .setItems(labels, (dialog, which) -> {
                        if (which >= 0 && which < launchActivities.size()) {
                            Intent chosen = VirtualCore.get().buildLaunchIntent(launchActivities.get(which));
                            startLoadingActivity(context, packageName, chosen, userId);
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }

        Intent intent = VirtualCore.get().buildLaunchIntent(launchActivities.get(0));
        if (intent == null) {
            String detail = "Resolved launcher info produced a null launch Intent for " + packageName;
            Diagnostics.recordForPackage(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, "LoadingActivity",
                    packageName, userId, detail, (String) null);
            showLaunchFailureBeforeActivity(context, packageName, userId, Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, detail);
            return;
        }
        startLoadingActivity(context, packageName, intent, userId);
    }

    private static void startLoadingActivity(Context context, String packageName, Intent targetIntent, int userId) {
        if (targetIntent == null) {
            return;
        }
        targetIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Intent loadingPageIntent = new Intent(context, LoadingActivity.class);
        loadingPageIntent.putExtra(PKG_NAME_ARGUMENT, packageName);
        if (!(context instanceof Activity)) {
            loadingPageIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        loadingPageIntent.putExtra(KEY_INTENT, targetIntent);
        loadingPageIntent.putExtra(KEY_USER, userId);
        context.startActivity(loadingPageIntent);
    }

    private static void showLaunchFailureBeforeActivity(Context context, String packageName, int userId,
                                                        String errorCode, String detail) {
        if (context instanceof Activity) {
            Activity activity = (Activity) context;
            boolean destroyed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && activity.isDestroyed();
            if (!activity.isFinishing() && !destroyed) {
                String body = context.getString(
                        R.string.open_app_failed_detail,
                        errorCode,
                        packageName != null ? packageName : "unknown",
                        userId,
                        detail
                );
                new AlertDialog.Builder(activity)
                        .setTitle(R.string.open_app_failed)
                        .setMessage(body)
                        .setPositiveButton(R.string.dialog_ok, null)
                        .show();
                return;
            }
        }
        Intent errorIntent = new Intent(context, LoadingActivity.class);
        errorIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        errorIntent.putExtra(PKG_NAME_ARGUMENT, packageName);
        errorIntent.putExtra(KEY_USER, userId);
        errorIntent.putExtra(KEY_ERROR_CODE, errorCode);
        errorIntent.putExtra(KEY_ERROR_MESSAGE, detail);
        context.startActivity(errorIntent);
    }

    @SuppressWarnings("deprecation")
    private static <T extends android.os.Parcelable> T getParcelableFromIntentSafe(Intent intent, String key, Class<T> clazz) {
        if (intent == null) {
            return null;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                return intent.getParcelableExtra(key, clazz);
            } catch (Throwable ignored) {
            }
        }
        Object raw = intent.getParcelableExtra(key);
        return clazz.isInstance(raw) ? (T) raw : null;
    }

    @SuppressWarnings("deprecation")
    private static <T extends android.os.Parcelable> T getParcelableFromBundleSafe(Bundle bundle, String key, Class<T> clazz) {
        if (bundle == null) {
            return null;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                return bundle.getParcelable(key, clazz);
            } catch (Throwable ignored) {
            }
        }
        Object raw = bundle.getParcelable(key);
        return clazz.isInstance(raw) ? (T) raw : null;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_loading);
        loadingView = (EatBeansView) findViewById(R.id.loading_anim);
        mUserId = getIntent().getIntExtra(KEY_USER, -1);
        mPackageName = getIntent().getStringExtra(PKG_NAME_ARGUMENT);

        if (mPackageName != null) {
            try {
                appModel = PackageAppDataStorage.get().acquire(mPackageName);
                if (appModel == null) {
                    InstalledAppInfo info = VirtualCore.get().getInstalledAppInfo(mPackageName, 0);
                    if (info != null) {
                        appModel = new PackageAppData(this, info);
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        ImageView iconView = (ImageView) findViewById(R.id.app_icon);
        if (appModel != null && appModel.icon != null) {
            iconView.setImageDrawable(appModel.icon);
        }
        TextView nameView = (TextView) findViewById(R.id.app_name);
        String displayName = (appModel != null && appModel.name != null)
                ? appModel.name.toString()
                : (mPackageName != null ? mPackageName : getString(R.string.app_name));
        nameView.setText(String.format(Locale.ENGLISH, "Opening %s...", displayName));

        String initialErrorMsg = getIntent().getStringExtra(KEY_ERROR_MESSAGE);
        if (!TextUtils.isEmpty(initialErrorMsg)) {
            String initialErrorCode = getIntent().getStringExtra(KEY_ERROR_CODE);
            showDetailedErrorDialog(
                    !TextUtils.isEmpty(initialErrorCode) ? initialErrorCode : Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND,
                    initialErrorMsg
            );
            return;
        }

        Intent intent = getParcelableFromIntentSafe(getIntent(), KEY_INTENT, Intent.class);
        if (intent == null) {
            String detail = "LoadingActivity received a null target intent.";
            Diagnostics.recordForPackage(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, "LoadingActivity",
                    mPackageName, mUserId, detail, (String) null);
            showDetailedErrorDialog(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, detail);
            return;
        }

        VirtualCore.get().setUiCallback(intent, mUiCallback);

        final int launchUserId = mUserId;
        final String launchPkg = mPackageName;
        mTimeoutRunnable = () -> {
            if (mOpened || mDialogShown || isFinishing()) {
                return;
            }
            VUiKit.defer().when(() -> resolveLaunchFailureInfo(launchPkg, launchUserId))
                    .done(info -> {
                        if (!mOpened && !mDialogShown && !isFinishing()) {
                            String timeoutMsg = getString(R.string.open_app_timeout_detail, displayName, info.detail);
                            showDetailedErrorDialog(info.code, timeoutMsg);
                        }
                    })
                    .fail(err -> {
                        if (!mOpened && !mDialogShown && !isFinishing()) {
                            Diagnostics.DiagnosticRecord local = Diagnostics.getLastErrorForPackage(launchPkg);
                            String code = local != null ? local.code : Diagnostics.VIRTUAL_PROCESS_START_FAILED;
                            String text = local != null ? local.toString() : "No diagnostic error recorded before timeout.";
                            showDetailedErrorDialog(code, getString(R.string.open_app_timeout_detail, displayName, text));
                        }
                    });
        };
        VUiKit.postDelayed(LAUNCH_TIMEOUT_MS, mTimeoutRunnable);

        VUiKit.defer().when(() -> {
            if (appModel != null && !appModel.fastOpen) {
                try {
                    VirtualCore.get().preOpt(appModel.packageName);
                } catch (Throwable e) {
                    Diagnostics.recordForPackage(Diagnostics.CLASSLOADER_INITIALIZATION_FAILED, "LoadingActivity",
                            appModel.packageName, launchUserId,
                            "preOpt warning for " + appModel.packageName, e);
                }
            }
            return VActivityManager.get().prepareStartActivity(intent, launchUserId);
        }).done(prepared -> {
            if (isFinishing() || mDialogShown) {
                return;
            }
            if (prepared == null) {
                String msg = "prepareStartActivity returned a null Bundle for " + launchPkg;
                Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "LoadingActivity", msg, (String) null);
                showDetailedErrorDialog(Diagnostics.VIRTUAL_PROCESS_START_FAILED, msg);
                return;
            }
            int resCode = prepared.getInt("result", ActivityManagerCompat.START_ABORTED);
            boolean movedToFront = prepared.getBoolean("movedToFront", false);
            Intent stubIntent = getParcelableFromBundleSafe(prepared, "stubIntent", Intent.class);
            String errCode = prepared.getString(Diagnostics.EXTRA_ERROR_CODE);
            String errMsg = prepared.getString(Diagnostics.EXTRA_ERROR_MESSAGE);

            if (resCode < 0) {
                String resolvedCode = !TextUtils.isEmpty(errCode) ? errCode : Diagnostics.STUB_ACTIVITY_FAILED;
                String resolvedMsg = !TextUtils.isEmpty(errMsg)
                        ? errMsg
                        : buildDiagnosticSummary(resolvedCode, "Activity launch failed with result code " + resCode);
                showDetailedErrorDialog(resolvedCode, resolvedMsg);
                return;
            }

            if (stubIntent != null) {
                try {
                    startActivity(stubIntent);
                } catch (Throwable t) {
                    Diagnostics.record(Diagnostics.STUB_ACTIVITY_FAILED, "LoadingActivity",
                            "Executing fallback stubIntent failed for " + launchPkg, t);
                    showDetailedErrorDialog(Diagnostics.STUB_ACTIVITY_FAILED,
                            "Failed to launch stub activity: " + t.getClass().getSimpleName() + " - " + t.getMessage());
                }
                return;
            }

            if (movedToFront || resCode == ActivityManagerCompat.START_TASK_TO_FRONT) {
                mOpened = true;
                finish();
            }
        }).fail(err -> {
            if (isFinishing() || mDialogShown) {
                return;
            }
            Diagnostics.record(Diagnostics.STUB_ACTIVITY_FAILED, "LoadingActivity",
                    "Async prepareStartActivity rejected for " + launchPkg, err);
            String msg = err != null && !TextUtils.isEmpty(err.getMessage())
                    ? (err.getClass().getSimpleName() + ": " + err.getMessage())
                    : buildDiagnosticSummary(Diagnostics.STUB_ACTIVITY_FAILED, "Unexpected error while starting cloned app.");
            showDetailedErrorDialog(Diagnostics.STUB_ACTIVITY_FAILED, msg);
        });
    }

    private static final class LaunchFailureInfo {
        final String code;
        final String detail;

        LaunchFailureInfo(String code, String detail) {
            this.code = code;
            this.detail = detail;
        }
    }

    private LaunchFailureInfo resolveLaunchFailureInfo(String pkg, int userId) {
        try {
            Bundle remote = VActivityManager.get().getLastLaunchDiagnostic(pkg, userId);
            if (remote != null) {
                String remoteCode = remote.getString(Diagnostics.EXTRA_ERROR_CODE);
                String remoteMsg = remote.getString(Diagnostics.EXTRA_ERROR_MESSAGE);
                if (!TextUtils.isEmpty(remoteMsg)) {
                    return new LaunchFailureInfo(
                            !TextUtils.isEmpty(remoteCode) ? remoteCode : Diagnostics.VIRTUAL_PROCESS_START_FAILED,
                            remoteMsg
                    );
                }
            }
        } catch (Throwable ignored) {
        }
        Diagnostics.DiagnosticRecord local = Diagnostics.getLastErrorForPackage(pkg);
        if (local != null) {
            return new LaunchFailureInfo(local.code, local.toString());
        }
        return new LaunchFailureInfo(
                Diagnostics.VIRTUAL_PROCESS_START_FAILED,
                "No diagnostic error recorded before timeout."
        );
    }

    private String buildDiagnosticSummary(String code, String fallback) {
        Diagnostics.DiagnosticRecord rec = Diagnostics.getLastErrorForPackage(mPackageName);
        if (rec == null) {
            rec = Diagnostics.getLastError(code);
        }
        return rec != null ? rec.toString() : fallback;
    }

    private void cancelTimeout() {
        if (mTimeoutRunnable != null) {
            VUiKit.removeCallbacks(mTimeoutRunnable);
            mTimeoutRunnable = null;
        }
    }

    private void showDetailedErrorDialog(String code, String detail) {
        if (isFinishing() || mDialogShown) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && isDestroyed()) {
            return;
        }
        cancelTimeout();
        mDialogShown = true;
        if (loadingView != null) {
            loadingView.stopAnim();
        }
        String safeCode = !TextUtils.isEmpty(code) ? code : Diagnostics.STUB_ACTIVITY_FAILED;
        String safePkg = !TextUtils.isEmpty(mPackageName) ? mPackageName : "unknown";
        String safeDetail = !TextUtils.isEmpty(detail) ? detail : buildDiagnosticSummary(safeCode, "Unknown launch failure.");
        String message = getString(R.string.open_app_failed_detail, safeCode, safePkg, mUserId, safeDetail);
        new AlertDialog.Builder(this)
                .setTitle(R.string.open_app_failed)
                .setMessage(message)
                .setCancelable(false)
                .setPositiveButton(R.string.dialog_ok, (dialog, which) -> finish())
                .show();
    }

    private final VirtualCore.UiCallback mUiCallback = new VirtualCore.UiCallback() {

        @Override
        public void onAppOpened(String packageName, int userId) throws RemoteException {
            mOpened = true;
            cancelTimeout();
            runOnUiThread(() -> {
                cancelTimeout();
                if (!isFinishing() && !mDialogShown) {
                    finish();
                }
            });
        }

        @Override
        public void onAppLaunchFailed(String packageName, int userId, String errorCode, String detail) throws RemoteException {
            runOnUiThread(() -> {
                if (!mOpened && !isFinishing() && !mDialogShown) {
                    showDetailedErrorDialog(errorCode, detail);
                }
            });
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        if (loadingView != null && !mDialogShown) {
            loadingView.startAnim();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (loadingView != null) {
            loadingView.stopAnim();
        }
    }

    @Override
    protected void onDestroy() {
        cancelTimeout();
        super.onDestroy();
    }
}
