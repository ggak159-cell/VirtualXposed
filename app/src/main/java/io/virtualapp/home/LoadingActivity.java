package io.virtualapp.home;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.DeadObjectException;
import android.os.RemoteException;
import android.text.TextUtils;
import android.widget.ImageView;
import android.widget.TextView;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.env.DeadServerException;
import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.compat.ActivityManagerCompat;
import com.lody.virtual.remote.InstalledAppInfo;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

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
    private final AtomicBoolean mTerminalHandled = new AtomicBoolean(false);
    private volatile boolean mOpened;
    private volatile boolean mDialogShown;
    private volatile boolean mForeground;
    private String mPackageName;
    private int mUserId;
    private Runnable mTimeoutRunnable;

    public static void launch(Context context, String packageName, int userId) {
        if (context == null) {
            return;
        }
        List<ResolveInfo> launchActivities;
        try {
            launchActivities = VirtualCore.get().getLaunchActivities(packageName, userId);
        } catch (DeadServerException dse) {
            Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                    Diagnostics.SERVER_CONNECTION_LOST, "LoadingActivity",
                    packageName, userId,
                    "Virtual server connection lost before resolving launcher for " + packageName, dse);
            showLaunchFailureBeforeActivity(context, packageName, userId,
                    Diagnostics.SERVER_CONNECTION_LOST, rec.toString());
            return;
        }
        if (launchActivities == null || launchActivities.isEmpty()) {
            InstalledAppInfo installed = null;
            try {
                installed = VirtualCore.get().getInstalledAppInfo(packageName, 0);
            } catch (DeadServerException dse) {
                Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                        Diagnostics.SERVER_CONNECTION_LOST, "LoadingActivity",
                        packageName, userId,
                        "Virtual server connection lost while checking installed info for " + packageName, dse);
                showLaunchFailureBeforeActivity(context, packageName, userId,
                        Diagnostics.SERVER_CONNECTION_LOST, rec.toString());
                return;
            }
            if (installed != null) {
                try {
                    com.lody.virtual.helper.SystemAppCompatibility.CompatibilityReport compat =
                            com.lody.virtual.helper.SystemAppCompatibility.checkVirtualPackage(
                                    packageName, userId, context.getPackageManager());
                    if (compat != null && !compat.supported) {
                        String detail = compat.formatDiagnosticMessage();
                        Diagnostics.recordForPackage(Diagnostics.SYSTEM_APP_UNSUPPORTED, "LoadingActivity",
                                packageName, userId, compat.summary, detail);
                        showLaunchFailureBeforeActivity(context, packageName, userId,
                                Diagnostics.SYSTEM_APP_UNSUPPORTED, detail);
                        return;
                    }
                } catch (DeadServerException dse) {
                    Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                            Diagnostics.SERVER_CONNECTION_LOST, "LoadingActivity",
                            packageName, userId,
                            "Virtual server connection lost during compatibility check for " + packageName, dse);
                    showLaunchFailureBeforeActivity(context, packageName, userId,
                            Diagnostics.SERVER_CONNECTION_LOST, rec.toString());
                    return;
                }
            }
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
            if (mTerminalHandled.get() || mOpened || mDialogShown || isFinishing()) {
                return;
            }
            VUiKit.defer().when(() -> resolveLaunchFailureInfo(launchPkg, launchUserId))
                    .done(info -> {
                        if (!mTerminalHandled.get() && !mOpened && !mDialogShown && !isFinishing()) {
                            String timeoutMsg = getString(R.string.open_app_timeout_detail, displayName, info.detail);
                            deliverErrorDialog(info.code, timeoutMsg);
                        }
                    })
                    .fail(err -> {
                        if (!mTerminalHandled.get() && !mOpened && !mDialogShown && !isFinishing()) {
                            LaunchFailureInfo fallbackInfo = classifyThrowable(launchPkg, launchUserId, err);
                            deliverErrorDialog(
                                    fallbackInfo.code,
                                    getString(R.string.open_app_timeout_detail, displayName, fallbackInfo.detail)
                            );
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
            if (isFinishing() || mTerminalHandled.get()) {
                return;
            }
            if (prepared == null) {
                String msg = withTimeline("prepareStartActivity returned a null Bundle for " + launchPkg, launchPkg, launchUserId, null);
                Diagnostics.recordForPackage(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "LoadingActivity",
                        launchPkg, launchUserId, msg, (String) null);
                showDetailedErrorDialog(Diagnostics.VIRTUAL_PROCESS_START_FAILED, msg);
                return;
            }
            int resCode = prepared.getInt("result", ActivityManagerCompat.START_ABORTED);
            boolean movedToFront = prepared.getBoolean("movedToFront", false);
            Intent stubIntent = getParcelableFromBundleSafe(prepared, "stubIntent", Intent.class);
            String errCode = prepared.getString(Diagnostics.EXTRA_ERROR_CODE);
            String errMsg = prepared.getString(Diagnostics.EXTRA_ERROR_MESSAGE);
            String timeline = prepared.getString(Diagnostics.EXTRA_TIMELINE);

            if (resCode < 0) {
                String resolvedCode = !TextUtils.isEmpty(errCode) ? errCode : Diagnostics.STUB_ACTIVITY_FAILED;
                String baseMsg = !TextUtils.isEmpty(errMsg)
                        ? errMsg
                        : buildDiagnosticSummary("Activity launch failed with result code " + resCode);
                showDetailedErrorDialog(resolvedCode, withTimeline(baseMsg, launchPkg, launchUserId, timeline));
                return;
            }

            if (stubIntent != null) {
                try {
                    startActivity(stubIntent);
                } catch (Throwable t) {
                    Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                            Diagnostics.STUB_ACTIVITY_FAILED, "LoadingActivity",
                            launchPkg, launchUserId,
                            "Executing stubIntent failed for " + launchPkg, t);
                    showDetailedErrorDialog(Diagnostics.STUB_ACTIVITY_FAILED,
                            withTimeline(rec.toString(), launchPkg, launchUserId, timeline));
                }
                return;
            }

            if (movedToFront || resCode == ActivityManagerCompat.START_TASK_TO_FRONT) {
                if (mTerminalHandled.compareAndSet(false, true)) {
                    mOpened = true;
                    cancelTimeout();
                    finish();
                }
            }
        }).fail(err -> {
            if (isFinishing() || mTerminalHandled.get()) {
                return;
            }
            LaunchFailureInfo failure = classifyThrowable(launchPkg, launchUserId, err);
            showDetailedErrorDialog(failure.code, failure.detail);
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

    private LaunchFailureInfo classifyThrowable(String pkg, int userId, Throwable err) {
        if (isBinderDeath(err)) {
            Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                    Diagnostics.SERVER_CONNECTION_LOST, "LoadingActivity",
                    pkg, userId,
                    "Lost virtual server Binder while starting " + pkg, err);
            return new LaunchFailureInfo(
                    Diagnostics.SERVER_CONNECTION_LOST,
                    withTimeline(rec.toString(), pkg, userId, null)
            );
        }
        Diagnostics.DiagnosticRecord local = Diagnostics.getLastErrorForPackage(pkg);
        if (err != null) {
            String code = (local != null && local.code != null && !Diagnostics.STUB_ACTIVITY_FAILED.equals(local.code))
                    ? local.code : Diagnostics.STUB_ACTIVITY_FAILED;
            Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                    code, "LoadingActivity",
                    pkg, userId,
                    "Async launch preparation failed for " + pkg, err);
            return new LaunchFailureInfo(
                    rec.code,
                    withTimeline(rec.toString(), pkg, userId, null)
            );
        }
        if (local != null) {
            return new LaunchFailureInfo(local.code, withTimeline(local.toString(), pkg, userId, null));
        }
        return new LaunchFailureInfo(
                Diagnostics.VIRTUAL_PROCESS_START_FAILED,
                withTimeline("No diagnostic error recorded before failure.", pkg, userId, null)
        );
    }

    private static boolean isBinderDeath(Throwable t) {
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth < 10) {
            if (cur instanceof DeadServerException
                    || cur instanceof DeadObjectException
                    || cur instanceof RemoteException) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    private LaunchFailureInfo resolveLaunchFailureInfo(String pkg, int userId) {
        String remoteTimeline = null;
        try {
            Bundle remote = VActivityManager.get().getLastLaunchDiagnostic(pkg, userId);
            if (remote != null) {
                remoteTimeline = remote.getString(Diagnostics.EXTRA_TIMELINE);
                String remoteCode = remote.getString(Diagnostics.EXTRA_ERROR_CODE);
                String remoteMsg = remote.getString(Diagnostics.EXTRA_ERROR_MESSAGE);
                if (!TextUtils.isEmpty(remoteMsg)) {
                    return new LaunchFailureInfo(
                            !TextUtils.isEmpty(remoteCode) ? remoteCode : Diagnostics.VIRTUAL_PROCESS_START_FAILED,
                            withTimeline(remoteMsg, pkg, userId, remoteTimeline)
                    );
                }
            }
        } catch (Throwable err) {
            if (isBinderDeath(err)) {
                Diagnostics.DiagnosticRecord rec = Diagnostics.recordForPackage(
                        Diagnostics.SERVER_CONNECTION_LOST, "LoadingActivity",
                        pkg, userId,
                        "Virtual server Binder died while inspecting timeout diagnostics for " + pkg, err);
                return new LaunchFailureInfo(
                        Diagnostics.SERVER_CONNECTION_LOST,
                        withTimeline(rec.toString(), pkg, userId, remoteTimeline)
                );
            }
        }
        Diagnostics.DiagnosticRecord local = Diagnostics.getLastErrorForPackage(pkg);
        if (local != null) {
            return new LaunchFailureInfo(local.code, withTimeline(local.toString(), pkg, userId, remoteTimeline));
        }
        Diagnostics.LaunchTimeline timelineObj = Diagnostics.getLaunchTimeline(pkg, userId);
        if (timelineObj != null && timelineObj.getLastEvent() != null) {
            return new LaunchFailureInfo(
                    Diagnostics.VIRTUAL_PROCESS_START_FAILED,
                    withTimeline("Last stage: " + timelineObj.getLastEvent().toString(), pkg, userId, remoteTimeline)
            );
        }
        if (!TextUtils.isEmpty(remoteTimeline)) {
            return new LaunchFailureInfo(
                    Diagnostics.VIRTUAL_PROCESS_START_FAILED,
                    "Timeline: " + remoteTimeline
            );
        }
        return new LaunchFailureInfo(
                Diagnostics.VIRTUAL_PROCESS_START_FAILED,
                "No diagnostic error recorded before timeout."
        );
    }

    private String withTimeline(String message, String pkg, int userId, String remoteTimeline) {
        String body = message;
        String effectiveRemote = remoteTimeline;
        if (TextUtils.isEmpty(effectiveRemote) && !TextUtils.isEmpty(message)) {
            int marker = message.lastIndexOf("Timeline:");
            if (marker >= 0) {
                effectiveRemote = message.substring(marker + "Timeline:".length()).trim();
                body = message.substring(0, marker).trim();
            }
        }
        String localTimeline = Diagnostics.formatLaunchTimelineSummary(pkg, userId);
        String merged = Diagnostics.mergeTimelineSummaries(localTimeline, effectiveRemote);
        if (TextUtils.isEmpty(merged)) {
            return message;
        }
        if (!TextUtils.isEmpty(body) && body.contains(merged)) {
            return body;
        }
        return (TextUtils.isEmpty(body) ? "" : body + "\n") + "Timeline: " + merged;
    }

    private String buildDiagnosticSummary(String fallback) {
        Diagnostics.DiagnosticRecord rec = Diagnostics.getLastErrorForPackage(mPackageName);
        return rec != null ? rec.toString() : fallback;
    }

    private void cancelTimeout() {
        if (mTimeoutRunnable != null) {
            VUiKit.removeCallbacks(mTimeoutRunnable);
            mTimeoutRunnable = null;
        }
    }

    private void deliverErrorDialog(String code, String detail) {
        if (mOpened || mDialogShown || isFinishing()) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && isDestroyed()) {
            return;
        }
        if (!mForeground) {
            if (!mTerminalHandled.compareAndSet(false, true)) {
                return;
            }
            cancelTimeout();
            Intent foregroundIntent = new Intent(this, LoadingActivity.class);
            foregroundIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            foregroundIntent.putExtra(PKG_NAME_ARGUMENT, mPackageName);
            foregroundIntent.putExtra(KEY_USER, mUserId);
            foregroundIntent.putExtra(KEY_ERROR_CODE, code);
            foregroundIntent.putExtra(KEY_ERROR_MESSAGE, detail);
            try {
                startActivity(foregroundIntent);
            } catch (Throwable ignored) {
                mTerminalHandled.set(false);
                showDetailedErrorDialog(code, detail);
            }
            return;
        }
        showDetailedErrorDialog(code, detail);
    }

    private void showDetailedErrorDialog(String code, String detail) {
        if (isFinishing() || mDialogShown || mOpened) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && isDestroyed()) {
            return;
        }
        mTerminalHandled.set(true);
        cancelTimeout();
        mDialogShown = true;
        if (loadingView != null) {
            loadingView.stopAnim();
        }
        String safeCode = !TextUtils.isEmpty(code) ? code : Diagnostics.STUB_ACTIVITY_FAILED;
        String safePkg = !TextUtils.isEmpty(mPackageName) ? mPackageName : "unknown";
        String safeDetail = !TextUtils.isEmpty(detail)
                ? detail
                : buildDiagnosticSummary("Unknown launch failure.");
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
            if (!mTerminalHandled.compareAndSet(false, true)) {
                return;
            }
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
                    deliverErrorDialog(errorCode, withTimeline(detail, packageName, userId, null));
                }
            });
        }
    };

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent == null) {
            return;
        }
        String pkg = intent.getStringExtra(PKG_NAME_ARGUMENT);
        if (!TextUtils.isEmpty(pkg)) {
            mPackageName = pkg;
        }
        int user = intent.getIntExtra(KEY_USER, -1);
        if (user >= 0) {
            mUserId = user;
        }
        String errorMsg = intent.getStringExtra(KEY_ERROR_MESSAGE);
        if (!TextUtils.isEmpty(errorMsg)) {
            String errorCode = intent.getStringExtra(KEY_ERROR_CODE);
            showDetailedErrorDialog(
                    !TextUtils.isEmpty(errorCode) ? errorCode : Diagnostics.STUB_ACTIVITY_FAILED,
                    errorMsg
            );
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        mForeground = true;
        if (loadingView != null && !mDialogShown) {
            loadingView.startAnim();
        }
    }

    @Override
    protected void onPause() {
        mForeground = false;
        super.onPause();
        if (loadingView != null) {
            loadingView.stopAnim();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (mOpened && !mDialogShown && !isFinishing()) {
            finish();
        }
    }

    @Override
    protected void onDestroy() {
        cancelTimeout();
        super.onDestroy();
    }
}
