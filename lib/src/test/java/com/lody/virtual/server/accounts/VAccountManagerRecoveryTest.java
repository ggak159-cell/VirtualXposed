package com.lody.virtual.server.accounts;

import android.content.Context;
import android.content.pm.ServiceInfo;

import androidx.test.core.app.ApplicationProvider;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.server.pm.PackageSetting;
import com.lody.virtual.server.pm.VAppManagerService;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class VAccountManagerRecoveryTest {

    private Context mPreviousCoreContext;

    @Before
    public void setUp() throws Exception {
        Diagnostics.clear();
        VAccountManagerService.resetForTest();
        mPreviousCoreContext = swapVirtualCoreContext(ApplicationProvider.getApplicationContext());
    }

    @After
    public void tearDown() throws Exception {
        VAccountManagerService.resetForTest();
        swapVirtualCoreContext(mPreviousCoreContext);
        Diagnostics.clear();
    }

    @Test
    public void lazyAutoRecoveryInitializesSingletonAndRecordsDiagnosticWhenGetCalledBeforeSystemReady() {
        assertNull(VAccountManagerService.peekInstanceForTest());

        VAccountManagerService service = VAccountManagerService.get();
        assertNotNull("VAccountManagerService.get() must lazy-initialize instead of returning null", service);
        assertSame(service, VAccountManagerService.get());

        boolean foundLazyRecoveryDiagnostic = false;
        for (Diagnostics.DiagnosticRecord rec : Diagnostics.getRecentRecords()) {
            if (Diagnostics.APP_INSTALL_FAILED.equals(rec.code)
                    && rec.summary != null
                    && rec.summary.contains("lazy auto-recovery")) {
                foundLazyRecoveryDiagnostic = true;
                break;
            }
        }
        assertTrue("Expected lazy auto-recovery diagnostic record", foundLazyRecoveryDiagnostic);
    }

    @Test
    public void systemReadySurvivesMissingPackageManagerAndNullAuthenticatorRefresh() {
        VAccountManagerService.systemReady();
        VAccountManagerService service = VAccountManagerService.get();
        assertNotNull(service);

        // Must not throw when VPackageManagerService.get() is null.
        service.refreshAuthenticatorCache("com.example.cloned");
        assertEquals(0, service.getAuthenticatorTypes(0).length);
    }

    @Test
    public void notifyAppInstalledAndUninstalledDoNotCrashWhenAccountManagerWasUninitialized() throws Exception {
        assertNull(VAccountManagerService.peekInstanceForTest());

        VAppManagerService appManager = new VAppManagerService();
        PackageSetting ps = new PackageSetting();
        ps.packageName = "com.example.cloned";

        Method notifyInstalled = VAppManagerService.class.getDeclaredMethod(
                "notifyAppInstalled", PackageSetting.class, int.class);
        notifyInstalled.setAccessible(true);
        notifyInstalled.invoke(appManager, ps, 0);

        // Lazy recovery should have initialized VAccountManagerService instead of throwing NPE.
        assertNotNull(VAccountManagerService.peekInstanceForTest());

        VAccountManagerService.resetForTest();
        assertNull(VAccountManagerService.peekInstanceForTest());

        Method notifyUninstalled = VAppManagerService.class.getDeclaredMethod(
                "notifyAppUninstalled", PackageSetting.class, int.class);
        notifyUninstalled.setAccessible(true);
        notifyUninstalled.invoke(appManager, ps, 0);

        assertNotNull(VAccountManagerService.peekInstanceForTest());
    }

    @Test
    public void registeredServicesParserAndContentServiceHandleNullInputsSafely() throws Exception {
        RegisteredServicesParser parser = new RegisteredServicesParser();
        assertNull(parser.getParser(null, new ServiceInfo(), "meta"));
        assertNull(parser.getParser(ApplicationProvider.getApplicationContext(), null, "meta"));
        assertNull(parser.getResources(null, null));

        VContentService contentService = new VContentService();
        contentService.refreshServiceCache("com.example.cloned");
    }

    private static Context swapVirtualCoreContext(Context newContext) throws Exception {
        Field contextField = VirtualCore.class.getDeclaredField("context");
        contextField.setAccessible(true);
        Context old = (Context) contextField.get(VirtualCore.get());
        contextField.set(VirtualCore.get(), newContext);
        return old;
    }
}
