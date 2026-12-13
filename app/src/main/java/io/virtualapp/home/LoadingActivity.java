package io.virtualapp.home;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.RemoteException;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.ipc.VActivityManager;

import java.util.Locale;

import io.virtualapp.R;
import io.virtualapp.abs.ui.VActivity;
import io.virtualapp.abs.ui.VUiKit;
import io.virtualapp.home.models.PackageAppData;
import io.virtualapp.home.repo.PackageAppDataStorage;
import io.virtualapp.widgets.EatBeansView;

/**
 * @author Lody
 */

public class LoadingActivity extends VActivity {

    private static final String PKG_NAME_ARGUMENT = "MODEL_ARGUMENT";
    private static final String KEY_INTENT = "KEY_INTENT";
    private static final String KEY_USER = "KEY_USER";
    private PackageAppData appModel;
    private EatBeansView loadingView;
    private volatile boolean mOpened;

    public static void launch(Context context, String packageName, int userId) {
        Intent intent = VirtualCore.get().getLaunchIntent(packageName, userId);
        if (intent == null) {
            try {
                intent = context.getPackageManager().getLaunchIntentForPackage(packageName);
            } catch (Throwable ignored) {
            }
        }
        if (intent != null) {
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Intent loadingPageIntent = new Intent(context, LoadingActivity.class);
            loadingPageIntent.putExtra(PKG_NAME_ARGUMENT, packageName);
            loadingPageIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            loadingPageIntent.putExtra(KEY_INTENT, intent);
            loadingPageIntent.putExtra(KEY_USER, userId);
            context.startActivity(loadingPageIntent);
        } else {
            Toast.makeText(context, R.string.open_app_failed, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_loading);
        loadingView = (EatBeansView) findViewById(R.id.loading_anim);
        int userId = getIntent().getIntExtra(KEY_USER, -1);
        String pkg = getIntent().getStringExtra(PKG_NAME_ARGUMENT);
        appModel = pkg != null ? PackageAppDataStorage.get().acquire(pkg) : null;
        if (appModel == null && pkg != null) {
            try {
                com.lody.virtual.remote.InstalledAppInfo info = VirtualCore.get().getInstalledAppInfo(pkg, 0);
                if (info != null) {
                    appModel = new PackageAppData(this, info);
                }
            } catch (Throwable ignored) {
            }
        }
        Intent intent = getIntent().getParcelableExtra(KEY_INTENT);
        if (intent == null) {
            failAndReturnHome();
            return;
        }
        ImageView iconView = (ImageView) findViewById(R.id.app_icon);
        if (appModel != null && appModel.icon != null) {
            iconView.setImageDrawable(appModel.icon);
        }
        TextView nameView = (TextView) findViewById(R.id.app_name);
        String displayName = (appModel != null && appModel.name != null) ? appModel.name.toString() : (pkg != null ? pkg : "");
        nameView.setText(String.format(Locale.ENGLISH, "Opening %s...", displayName));
        VirtualCore.get().setUiCallback(intent, mUiCallback);
        // Timeout safeguard so LoadingActivity never gets permanently stuck
        VUiKit.postDelayed(10000, () -> {
            if (!mOpened && !isFinishing()) {
                failAndReturnHome();
            }
        });
        VUiKit.defer().when(() -> {
            if (appModel != null && !appModel.fastOpen) {
                try {
                    VirtualCore.get().preOpt(appModel.packageName);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
            try {
                int resCode = VActivityManager.get().startActivity(intent, userId);
                if (resCode >= 0) {
                    return resCode;
                }
            } catch (Throwable t) {
                t.printStackTrace();
            }
            Bundle prepared = VActivityManager.get().prepareStartActivity(intent, userId);
            return prepared != null ? prepared.getInt("result", -1) : -1;
        }).done(resCode -> {
            if (isFinishing()) {
                return;
            }
            mOpened = true;
            finish();
        }).fail(err -> {
            if (err != null) {
                err.printStackTrace();
            }
            try {
                int resCode = VActivityManager.get().startActivity(intent, userId);
                if (resCode >= 0) {
                    mOpened = true;
                    finish();
                    return;
                }
            } catch (Throwable ignored) {
            }
            if (!isFinishing()) {
                mOpened = true;
                finish();
            }
        });

    }

    private void failAndReturnHome() {
        if (!isFinishing()) {
            mOpened = true;
            finish();
        }
    }

    private final VirtualCore.UiCallback mUiCallback = new VirtualCore.UiCallback() {

        @Override
        public void onAppOpened(String packageName, int userId) throws RemoteException {
            mOpened = true;
            runOnUiThread(() -> {
                if (!isFinishing()) {
                    finish();
                }
            });
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        loadingView.startAnim();
    }

    @Override
    protected void onPause() {
        super.onPause();
        loadingView.stopAnim();
    }
}
