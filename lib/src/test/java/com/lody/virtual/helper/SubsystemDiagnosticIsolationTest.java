package com.lody.virtual.helper;

import android.app.Application;

import androidx.test.core.app.ApplicationProvider;

import com.lody.virtual.client.NativeEngine;
import com.lody.virtual.sandxposed.SandXposed;
import com.lody.virtual.sandxposed.backend.ArtHookBackendRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class SubsystemDiagnosticIsolationTest {

    @Before
    public void setUp() {
        Diagnostics.clear();
        SubsystemState.reset();
    }

    @After
    public void tearDown() {
        Diagnostics.clear();
        SubsystemState.reset();
    }

    @Test
    public void test14_diagnosticRecordsStayIsolatedAcrossAllSixLaunchAndInitCodesAndStrictPackageScoping() {
        // Record global Xposed & Native diagnostics (packageName = null)
        Diagnostics.record(Diagnostics.XPOSED_FRAMEWORK_INITIALIZATION_FAILED, "ArtHookBackend",
                "ART backend disabled on API 35", (String) null);
        Diagnostics.record(Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED, "NativeEngine",
                "Native hook library not loaded", (String) null);

        // Package-scoped failures for distinct apps
        Diagnostics.recordForPackage(Diagnostics.PACKAGE_PARSE_FAILED, "PackageParserCompat",
                "com.google.android.apps.docs", 0, "Missing V33 mirror", (String) null);
        Diagnostics.recordForPackage(Diagnostics.PROVIDER_INITIALIZATION_FAILED, "VActivityManagerService",
                "com.android.chrome", 0, "StubContentProvider call returned null", (String) null);
        Diagnostics.recordForPackage(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "VActivityManagerService",
                "com.example.proc", 0, "Process died during startup", (String) null);
        Diagnostics.recordForPackage(Diagnostics.SERVER_CONNECTION_LOST, "ServiceManagerNative",
                "com.google.android.documentsui", 0, "DeadObjectException on :x server", (String) null);

        assertEquals(Diagnostics.PACKAGE_PARSE_FAILED,
                Diagnostics.getLastErrorForPackage("com.google.android.apps.docs").code);
        assertEquals(Diagnostics.PROVIDER_INITIALIZATION_FAILED,
                Diagnostics.getLastErrorForPackage("com.android.chrome").code);
        assertEquals(Diagnostics.VIRTUAL_PROCESS_START_FAILED,
                Diagnostics.getLastErrorForPackage("com.example.proc").code);
        assertEquals(Diagnostics.SERVER_CONNECTION_LOST,
                Diagnostics.getLastErrorForPackage("com.google.android.documentsui").code);

        // Package queries for healthy apps must NEVER inherit global Xposed/Native or sibling errors
        assertNull(Diagnostics.getLastErrorForPackage("com.sosauce.cutecalc"));
        // Prefix package names must not bleed across package boundary check
        assertNull(Diagnostics.getLastErrorForPackage("com.android.chrome.beta"));

        // Global errors remain accessible via getLastGlobalError / getLastError(code)
        assertNotNull(Diagnostics.getLastGlobalError());
        assertNotNull(Diagnostics.getLastError(Diagnostics.XPOSED_FRAMEWORK_INITIALIZATION_FAILED));
        assertNotNull(Diagnostics.getLastError(Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED));
    }

    @Test
    public void test15_xposedFailureOrDegradedNativeEngineDoesNotBlockStandardClonedAppLaunch() {
        Application app = ApplicationProvider.getApplicationContext();

        // Mark core non-Xposed subsystems initialized
        SubsystemState.markInitialized(SubsystemState.Subsystem.PACKAGE_MANAGER, "VPackageManagerService", "OK");
        SubsystemState.markInitialized(SubsystemState.Subsystem.PACKAGE_PARSER, "PackageParserV33", "OK");
        SubsystemState.markInitialized(SubsystemState.Subsystem.USER_MANAGER, "VUserManagerService", "OK");
        SubsystemState.markInitialized(SubsystemState.Subsystem.VIRTUAL_APP_MANAGER, "VAppManagerService", "OK");
        SubsystemState.markInitialized(SubsystemState.Subsystem.VIRTUAL_PROCESS_MANAGER, "VActivityManagerService", "OK");
        SubsystemState.markInitialized(SubsystemState.Subsystem.ACTIVITY_LAUNCH, "ActivityStack", "OK");
        SubsystemState.markInitialized(SubsystemState.Subsystem.CLASS_LOADER, "VClientImpl", "OK");

        // Xposed init on Android 15/16 -> backend unsupported, XPOSED_FRAMEWORK marked DISABLED_UNSUPPORTED/FAILED
        SandXposed.initForSdk(35);
        assertFalse(SandXposed.isInitialized());
        assertFalse(SubsystemState.isXposedOperational());

        // Calling injectXposedModule on an ordinary cloned APK when Xposed is unavailable must return cleanly & non-blocking
        SandXposed.injectXposedModule(app, "com.sosauce.cutecalc", "com.sosauce.cutecalc");
        assertEquals(SubsystemState.Status.DISABLED_UNSUPPORTED,
                SubsystemState.getStatus(SubsystemState.Subsystem.XPOSED_MODULE_LOADING));
        assertTrue("Standard cloned apps must still be launchable without Xposed",
                SubsystemState.canLaunchStandardClonedApps());

        // Even explicit Xposed failure + degraded NativeEngine must not block standard cloned apps
        SubsystemState.markFailed(SubsystemState.Subsystem.XPOSED_FRAMEWORK, "ArtHookBackend", "init failed");
        SubsystemState.markFailed(SubsystemState.Subsystem.XPOSED_MODULE_LOADING, "SandXposed", "module load failed");
        SubsystemState.markDegraded(SubsystemState.Subsystem.NATIVE_ENGINE, "libva++", "native hook degraded");
        assertTrue(SubsystemState.canLaunchStandardClonedApps());

        // Only core virtualization subsystem failures (e.g., VIRTUAL_PROCESS_MANAGER) block standard launches
        SubsystemState.markFailed(SubsystemState.Subsystem.VIRTUAL_PROCESS_MANAGER, "BinderProvider", "stub down");
        assertFalse(SubsystemState.canLaunchStandardClonedApps());
    }
}
