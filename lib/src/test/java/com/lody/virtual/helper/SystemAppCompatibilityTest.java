package com.lody.virtual.helper;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ProviderInfo;

import com.lody.virtual.client.env.DeadServerException;
import com.lody.virtual.client.ipc.VPackageManager;
import com.lody.virtual.helper.ipcbus.IPCSingleton;
import com.lody.virtual.server.interfaces.IPackageManager;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class SystemAppCompatibilityTest {

    @After
    public void tearDown() {
        VPackageManager.get().resetSingleton();
    }

    @Test
    public void documentsUiBlockedWithExplicitTechnicalReasons() {
        PackageInfo pkgInfo = new PackageInfo();
        pkgInfo.packageName = "com.google.android.documentsui";
        pkgInfo.sharedUserId = "android.uid.system";
        pkgInfo.requestedPermissions = new String[] {
                "android.permission.MANAGE_DOCUMENTS",
                "android.permission.INTERACT_ACROSS_USERS"
        };

        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = "com.google.android.documentsui";
        ai.flags = ApplicationInfo.FLAG_SYSTEM;
        ai.sourceDir = "/apex/com.android.mediaprovider/priv-app/DocumentsUI/DocumentsUI.apk";
        ai.publicSourceDir = ai.sourceDir;
        pkgInfo.applicationInfo = ai;

        ProviderInfo safProvider = new ProviderInfo();
        safProvider.packageName = pkgInfo.packageName;
        safProvider.name = "com.android.documentsui.archives.ArchivesProvider";
        safProvider.authority = "com.android.documentsui.archives";
        safProvider.exported = true;
        pkgInfo.providers = new ProviderInfo[] {safProvider};

        SystemAppCompatibility.CompatibilityReport report = SystemAppCompatibility.evaluate(pkgInfo, ai, null);
        assertFalse(report.supported);
        assertEquals(Diagnostics.SYSTEM_APP_UNSUPPORTED, report.reasonCode);
        String msg = report.formatDiagnosticMessage();
        assertTrue(msg.contains("android.uid.system"));
        assertTrue(msg.contains("MANAGE_DOCUMENTS"));
        assertTrue(msg.contains("/apex/"));
        assertTrue(msg.contains("com.android.documentsui.archives"));
    }

    @Test
    public void thirdPartyClonedAppsAreMarkedSupported() {
        PackageInfo calcInfo = new PackageInfo();
        calcInfo.packageName = "com.sosauce.cutecalc";
        calcInfo.requestedPermissions = new String[] {
                "android.permission.VIBRATE"
        };
        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = "com.sosauce.cutecalc";
        ai.sourceDir = "/data/app/~~abc/com.sosauce.cutecalc-1/base.apk";
        ai.publicSourceDir = ai.sourceDir;
        calcInfo.applicationInfo = ai;

        SystemAppCompatibility.CompatibilityReport report = SystemAppCompatibility.evaluate(calcInfo, ai, null);
        assertTrue(report.supported);
        assertNull(report.reasonCode);
        assertTrue(report.blockingReasons.isEmpty());
    }

    @Test
    public void checkVirtualPackageDoesNotHideDeadServerException() {
        IPackageManager deadPm = (IPackageManager) Proxy.newProxyInstance(
                IPackageManager.class.getClassLoader(),
                new Class<?>[] {IPackageManager.class},
                (proxy, method, args) -> {
                    throw new android.os.DeadObjectException("server died");
                }
        );
        VPackageManager.get().setSingletonForTesting(new IPCSingleton<>(IPackageManager.class, () -> deadPm));

        try {
            SystemAppCompatibility.checkVirtualPackage("com.google.android.documentsui", 0, null);
            fail("Expected DeadServerException to propagate without being hidden behind SYSTEM_APP_UNSUPPORTED");
        } catch (DeadServerException expected) {
            assertNotNull(expected.getCause());
        }
    }
}
