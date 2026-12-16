package com.lody.virtual.helper;

import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class SubsystemStateTest {

    @Before
    public void setUp() {
        SubsystemState.reset();
    }

    @Test
    public void tracksAllElevenIndependentSubsystems() {
        assertEquals(11, SubsystemState.Subsystem.values().length);
        for (SubsystemState.Subsystem s : SubsystemState.Subsystem.values()) {
            SubsystemState.StateSnapshot snap = SubsystemState.getSnapshot(s);
            assertNotNull(snap);
            assertEquals(SubsystemState.Status.UNINITIALIZED, snap.status);
        }
    }

    @Test
    public void xposedUnsupportedAndNativeDegradedDoNotBlockStandardClonedApps() {
        SubsystemState.markInitialized(SubsystemState.Subsystem.VIRTUAL_APP_MANAGER, "VAppManagerService", "ready");
        SubsystemState.markInitialized(SubsystemState.Subsystem.PACKAGE_PARSER, "PackageParser", "ready");
        SubsystemState.markInitialized(SubsystemState.Subsystem.VIRTUAL_PROCESS_MANAGER, "VActivityManagerService", "ready");
        SubsystemState.markInitialized(SubsystemState.Subsystem.ACTIVITY_LAUNCH, "ActivityStack", "ready");
        SubsystemState.markInitialized(SubsystemState.Subsystem.CLASS_LOADER, "PathClassLoader", "ready");
        SubsystemState.markDegraded(SubsystemState.Subsystem.NATIVE_ENGINE, "libva++", "IO redirect active; VM patch skipped");
        SubsystemState.markUnsupported(SubsystemState.Subsystem.XPOSED_FRAMEWORK, null, "SandHook max API 29");
        SubsystemState.markUnsupported(SubsystemState.Subsystem.XPOSED_MODULE_LOADING, null, "Disabled on API 35");

        assertTrue("Standard cloned apps must remain launchable when Xposed is unsupported",
                SubsystemState.canLaunchStandardClonedApps());
        assertFalse(SubsystemState.isXposedOperational());

        SubsystemState.markFailed(SubsystemState.Subsystem.XPOSED_MODULE_LOADING, "sandhook-4.1.7", "module load error");
        assertTrue("Xposed module loading failure must not block ordinary cloned apps",
                SubsystemState.canLaunchStandardClonedApps());
    }

    @Test
    public void coreSubsystemFailureBlocksStandardClonedApps() {
        SubsystemState.markInitialized(SubsystemState.Subsystem.VIRTUAL_APP_MANAGER, "VAppManagerService", "ready");
        SubsystemState.markFailed(SubsystemState.Subsystem.ACTIVITY_LAUNCH, "ActivityStack", "stub launch failed");

        assertFalse(SubsystemState.canLaunchStandardClonedApps());
    }
}
