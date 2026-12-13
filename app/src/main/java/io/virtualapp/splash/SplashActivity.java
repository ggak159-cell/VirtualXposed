package io.virtualapp.splash;

import android.os.Bundle;
import android.view.WindowManager;

import com.lody.virtual.client.core.VirtualCore;

import io.virtualapp.R;
import io.virtualapp.VCommends;
import io.virtualapp.abs.ui.VActivity;
import io.virtualapp.abs.ui.VUiKit;
import io.virtualapp.home.FlurryROMCollector;
import io.virtualapp.home.HomeActivity;
import jonathanfinerty.once.Once;

public class SplashActivity extends VActivity {

    private boolean mNavigated = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_splash);
        try {
            Once.initialise(getApplicationContext());
            @SuppressWarnings("unused")
            boolean enterGuide = !Once.beenDone(Once.THIS_APP_INSTALL, VCommends.TAG_NEW_VERSION);
        } catch (Throwable e) {
            e.printStackTrace();
        }
        VUiKit.defer().when(() -> {
            try {
                if (!Once.beenDone("collect_flurry")) {
                    FlurryROMCollector.startCollect();
                    Once.markDone("collect_flurry");
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
            long time = System.currentTimeMillis();
            try {
                doActionInThread();
            } catch (Throwable e) {
                e.printStackTrace();
            }
            time = System.currentTimeMillis() - time;
            long delta = 800L - time;
            if (delta > 0) {
                VUiKit.sleep(delta);
            }
        }).done(res -> navigateToHome())
          .fail(err -> {
              if (err != null) {
                  err.printStackTrace();
              }
              navigateToHome();
          });
    }

    private void navigateToHome() {
        if (mNavigated || isFinishing() || isDestroyed()) {
            return;
        }
        mNavigated = true;
        HomeActivity.goHome(this);
        finish();
    }

    private void doActionInThread() {
        if (!VirtualCore.get().isEngineLaunched()) {
            VirtualCore.get().waitForEngine();
        }
    }
}
