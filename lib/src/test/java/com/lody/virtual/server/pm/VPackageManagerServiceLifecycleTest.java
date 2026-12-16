package com.lody.virtual.server.pm;

import android.content.ComponentName;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;

import androidx.test.core.app.ApplicationProvider;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.SubsystemState;
import com.lody.virtual.server.BinderProvider;
import com.lody.virtual.server.pm.parser.VPackage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class VPackageManagerServiceLifecycleTest {

    @Before
    public void setUp() {
        try {
            VirtualCore.get().startup(ApplicationProvider.getApplicationContext());
        } catch (Throwable ignored) {
        }
        VPackageManagerService.resetForTesting();
        VUserManagerService.resetForTesting();
        VAppManagerService.resetForTesting();
        PackageCacheManager.resetForTesting();
        Diagnostics.clear();
        SubsystemState.reset();
    }

    @After
    public void tearDown() {
        VPackageManagerService.resetForTesting();
        VUserManagerService.resetForTesting();
        VAppManagerService.resetForTesting();
        PackageCacheManager.resetForTesting();
        Diagnostics.clear();
        SubsystemState.reset();
    }

    @Test
    public void test1_pmInitSuccessAndUserManagerCreation() {
        VPackageManagerService.systemReady();
        assertNotNull(VPackageManagerService.get());
        assertNotNull(VUserManagerService.get());
        assertEquals(SubsystemState.Status.INITIALIZED, SubsystemState.getStatus(SubsystemState.Subsystem.PACKAGE_MANAGER));
        assertEquals(SubsystemState.Status.INITIALIZED, SubsystemState.getStatus(SubsystemState.Subsystem.USER_MANAGER));
    }

    @Test
    public void test2_packageCacheManagerPutAndRemoveNullSafety() {
        // Putting null package or package with null name should not crash
        PackageCacheManager.put(null, null);
        assertNull(PackageCacheManager.get(null));
        assertNull(PackageCacheManager.remove(null));

        VPackage pkg = new VPackage();
        pkg.packageName = "com.test.sample";
        PackageSetting ps = new PackageSetting();
        ps.packageName = "com.test.sample";
        ps.appId = 10001;

        // Putting before PM is ready should gracefully handle null PM
        PackageCacheManager.put(pkg, ps);
        assertEquals(1, PackageCacheManager.size());
        assertNotNull(PackageCacheManager.get("com.test.sample"));

        // Removing before PM is ready should gracefully handle null PM
        VPackage removed = PackageCacheManager.remove("com.test.sample");
        assertNotNull(removed);
        assertEquals(0, PackageCacheManager.size());
    }

    @Test
    public void test3_binderProviderInitializationSuccess() {
        BinderProvider provider = new BinderProvider();
        provider.attachInfo(ApplicationProvider.getApplicationContext(), null);
        assertTrue(provider.onCreate());

        Bundle result = provider.call("@", null, null);
        assertNotNull(result);
        assertNotNull(VPackageManagerService.get());
        assertNotNull(VUserManagerService.get());
        assertNotNull(VAppManagerService.get());
    }

    @Test
    public void test4_scanAppsWithMissingDependenciesAbortsSafely() {
        // Do not initialize PM or UM
        VAppManagerService appManager = new VAppManagerService();
        appManager.scanApps();
        // Should record diagnostic without throwing NPE
        boolean foundFailure = false;
        for (Diagnostics.DiagnosticRecord record : Diagnostics.getRecentRecords()) {
            if (record.code == Diagnostics.VIRTUAL_PROCESS_START_FAILED) {
                foundFailure = true;
                break;
            }
        }
        assertTrue(foundFailure);
    }

    @Test
    public void test5_componentQueriesWithNullArguments() {
        VPackageManagerService.systemReady();
        VPackageManagerService pm = VPackageManagerService.get();

        assertNull(pm.getPackageInfo(null, 0, 0));
        assertNull(pm.getActivityInfo(null, 0, 0));
        assertNull(pm.getReceiverInfo(null, 0, 0));
        assertNull(pm.getServiceInfo(null, 0, 0));
        assertNull(pm.getProviderInfo(null, 0, 0));
        assertNull(pm.getApplicationInfo(null, 0, 0));
        assertNull(pm.resolveContentProvider(null, 0, 0));
        assertEquals(-1, pm.getPackageUid(null, 0));
        assertTrue(pm.queryIntentActivities(null, null, 0, 0).isEmpty());
        assertTrue(pm.queryIntentReceivers(null, null, 0, 0).isEmpty());
        assertTrue(pm.queryIntentServices(null, null, 0, 0).isEmpty());
        assertNull(pm.resolveService(null, null, 0, 0));
    }
}
