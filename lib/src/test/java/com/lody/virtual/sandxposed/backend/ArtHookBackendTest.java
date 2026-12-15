package com.lody.virtual.sandxposed.backend;

import android.content.Context;

import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.SubsystemState;
import com.lody.virtual.helper.SubsystemState.Status;
import com.lody.virtual.helper.SubsystemState.Subsystem;
import com.lody.virtual.sandxposed.SandXposed;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XposedBridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class ArtHookBackendTest {

    @Before
    public void setUp() {
        Diagnostics.clear();
        SubsystemState.reset();
        ArtHookBackendRegistry.resetToDefaults();
        LsplantXposedBridge.getInstance().resetForTesting();
    }

    @After
    public void tearDown() {
        LsplantXposedBridge.getInstance().resetForTesting();
        ArtHookBackendRegistry.resetToDefaults();
        SubsystemState.reset();
    }

    @Test
    public void jvmRuntimeHonestyDisablesXposedWhenNativeLibraryUnavailableWithoutBlockingStandardApps() {
        assertEquals(36, SandXposed.SUPPORTED_MAX_SDK);
        for (int sdk : new int[] {30, 31, 33, 34, 35, 36}) {
            SubsystemState.reset();
            SandXposed.initForSdk(sdk);
            assertFalse(SandXposed.isInitialized());
            assertFalse(SandXposed.isArtHookingSupported());
            assertNull(SandXposed.getActiveBackend());
            assertNotNull(SandXposed.getLastFailureReason());
            assertTrue(SandXposed.getLastFailureReason().contains("sandhook-4.1.7"));
            assertTrue(SandXposed.getLastFailureReason().contains("lsplant"));
            assertEquals(Status.DISABLED_UNSUPPORTED, SubsystemState.getStatus(Subsystem.XPOSED_FRAMEWORK));
            assertEquals(Status.DISABLED_UNSUPPORTED, SubsystemState.getStatus(Subsystem.XPOSED_MODULE_LOADING));
            assertTrue(SubsystemState.canLaunchStandardClonedApps());
        }
    }

    @Test
    public void versionAwareEnvelopeRoutes21Through29ToSandHookAnd30Through36ToLsplant() {
        SandHookBackend sandHook = new SandHookBackend();
        LsplantBackend lsplant = new LsplantBackend();

        for (int sdk = 21; sdk <= 29; sdk++) {
            assertTrue("SandHook should support API " + sdk, sandHook.supportsApiLevel(sdk));
            assertFalse("LSPlant should defer API " + sdk + " to SandHook", lsplant.supportsApiLevel(sdk));
        }
        for (int sdk = 30; sdk <= 36; sdk++) {
            assertFalse("SandHook must refuse API " + sdk, sandHook.supportsApiLevel(sdk));
            assertTrue("LSPlant should target API " + sdk, lsplant.supportsApiLevel(sdk));
        }
        assertFalse(lsplant.supportsApiLevel(37));
    }

    @Test
    public void loadedLibraryWithoutSuccessfulLsplantInitNeverReportsInitialized() {
        FakeNativeRuntime runtime = new FakeNativeRuntime(true, false, "unresolved ArtMethod symbol");
        LsplantBackend backend = new LsplantBackend(runtime, LsplantXposedBridge.getInstance(), () -> true);

        ArtHookBackend.BackendInitResult api34 = backend.initialize(34);
        assertEquals(ArtHookBackend.InitOutcome.FAILED, api34.outcome);
        assertFalse(api34.isInitialized());
        assertFalse(backend.disableVmInline());

        ArtHookBackend.BackendInitResult api36 = backend.initialize(36);
        assertEquals(ArtHookBackend.InitOutcome.UNSUPPORTED_API_OR_ABI, api36.outcome);
        assertFalse(api36.isInitialized());
        assertFalse(backend.isApi36Verified());
    }

    @Test
    public void api30Through35AndVerifiedApi36ActivateLsplantBackendSafely() {
        FakeNativeRuntime runtime = new FakeNativeRuntime(true, true, null);
        InMemoryBridgeTransport transport = new InMemoryBridgeTransport(runtime);
        LsplantXposedBridge.getInstance().setHookTransportForTesting(transport);

        final AtomicBoolean probeResult = new AtomicBoolean(false);
        LsplantBackend failingApi36 = new LsplantBackend(runtime, LsplantXposedBridge.getInstance(), probeResult::get);

        // API 30-35 succeed when lsplant::Init + XposedBridge hook attachment succeed.
        ArtHookBackend.BackendInitResult api35 = failingApi36.initialize(35);
        assertTrue(api35.isInitialized());
        assertEquals(ArtHookBackend.InitOutcome.INITIALIZED, api35.outcome);
        assertTrue(LsplantXposedBridge.getInstance().isBridgeHooksInstalled());
        assertTrue(failingApi36.disableVmInline());

        // Reset bridge hooks and test API 36 with failing ART verification probe -> must disable Xposed cleanly.
        LsplantXposedBridge.getInstance().uninstallXposedBridgeHooks();
        ArtHookBackend.BackendInitResult api36Fail = failingApi36.initialize(36);
        assertFalse(api36Fail.isInitialized());
        assertEquals(ArtHookBackend.InitOutcome.UNSUPPORTED_API_OR_ABI, api36Fail.outcome);
        assertFalse(failingApi36.isApi36Verified());
        assertFalse(LsplantXposedBridge.getInstance().isBridgeHooksInstalled());

        // Registry wiring test when API 36 fails probe: standard cloned apps still remain enabled.
        ArtHookBackendRegistry.resetToDefaults();
        ArtHookBackendRegistry.registerBackend(failingApi36);
        SandXposed.initForSdk(36);
        assertFalse(SandXposed.isInitialized());
        assertNull(SandXposed.getActiveBackend());
        assertTrue(SubsystemState.canLaunchStandardClonedApps());

        // Enable verified ART probe -> API 36 activates LSPlant.
        probeResult.set(true);
        SubsystemState.reset();
        SandXposed.initForSdk(36);
        assertTrue(SandXposed.isInitialized());
        assertTrue(SandXposed.isArtHookingSupported());
        assertNotNull(SandXposed.getActiveBackend());
        assertEquals(LsplantBackend.ID, SandXposed.getActiveBackend().getId());
        assertTrue(failingApi36.isApi36Verified());
        assertEquals(Status.INITIALIZED, SubsystemState.getStatus(Subsystem.XPOSED_FRAMEWORK));

        // API 37+ above verified ceiling is refused without falsified init.
        assertEquals(ArtHookBackend.InitOutcome.UNSUPPORTED_API_OR_ABI, failingApi36.initialize(37).outcome);
    }

    @Test
    public void modularRegistrySupportsPluggableFutureBackend() {
        ArtHookBackend customBackend = new ArtHookBackend() {
            @Override public String getId() { return "custom-art-hook"; }
            @Override public String getDisplayName() { return "Custom ART Hook"; }
            @Override public String getLicense() { return "LGPL-3.0"; }
            @Override public int getMinSdk() { return 21; }
            @Override public int getMaxSdk() { return 36; }
            @Override public boolean supportsApiLevel(int sdkInt) { return sdkInt >= 21 && sdkInt <= 36; }
            @Override public boolean isBackendAvailable() { return true; }
            @Override public BackendInitResult initialize(int sdkInt) {
                return BackendInitResult.initialized("initialized for " + sdkInt);
            }
            @Override public boolean canUsePendingHooks() { return false; }
            @Override public boolean disableVmInline() { return true; }
            @Override public void configureEnvironment(Context context, String packageName, String processName) {}
            @Override public boolean loadXposedModule(String apkPath, String odexDir, String libPath, ClassLoader bridgeClassLoader) { return true; }
            @Override public ClassLoader createXposedClassLoader(ClassLoader hostClassLoader, ClassLoader parentClassLoader) { return hostClassLoader; }
            @Override public void dispatchModuleInitCallbacks() {}
        };
        ArtHookBackendRegistry.registerBackend(customBackend);
        SandXposed.initForSdk(36);
        assertTrue(SandXposed.isInitialized());
        assertTrue(SandXposed.isArtHookingSupported());
        assertEquals("custom-art-hook", SandXposed.getActiveBackend().getId());
        assertEquals(Status.INITIALIZED, SubsystemState.getStatus(Subsystem.XPOSED_FRAMEWORK));
    }

    static final class FakeNativeRuntime implements LsplantBackend.NativeRuntime {
        final boolean libLoaded;
        final boolean initOk;
        final String err;
        boolean initialized;

        FakeNativeRuntime(boolean libLoaded, boolean initOk, String err) {
            this.libLoaded = libLoaded;
            this.initOk = initOk;
            this.err = err;
        }

        @Override public boolean ensureLoaded() { return libLoaded; }
        @Override public boolean isLibraryLoaded() { return libLoaded; }
        @Override public String getLoadError() { return libLoaded ? null : "not bundled"; }
        @Override public boolean initialize(int expectedSdkInt) {
            initialized = libLoaded && initOk;
            return initialized;
        }
        @Override public boolean isInitialized() { return initialized; }
        @Override public String getLastError() { return err; }
        @Override public String getRuntimeAbi() { return "arm64-v8a"; }
    }

    static final class InMemoryBridgeTransport implements LsplantXposedBridge.HookTransport {
        private final FakeNativeRuntime runtime;
        private final Map<Member, Object> hooked = new HashMap<>();

        InMemoryBridgeTransport(FakeNativeRuntime runtime) {
            this.runtime = runtime;
        }

        @Override public boolean isInitialized() { return runtime.isInitialized(); }

        @Override
        public Method hookMethod(Member targetMethod, Object hookerObject, Method callbackMethod) {
            if (!isInitialized() || !(targetMethod instanceof Method)) {
                return null;
            }
            hooked.put(targetMethod, hookerObject);
            return (Method) targetMethod;
        }

        @Override
        public boolean unhookMethod(Member targetMethod) {
            return hooked.remove(targetMethod) != null;
        }

        @Override public boolean isHooked(Member targetMethod) { return hooked.containsKey(targetMethod); }
        @Override public boolean deoptimize(Member method) { return true; }
        @Override public String getLastError() { return runtime.getLastError(); }
    }
}
