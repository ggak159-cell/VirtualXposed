package com.lody.virtual.sandxposed;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.os.Build;

import com.lody.virtual.client.NativeEngine;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.remote.StubActivityRecord;
import com.swift.sandhook.SandHookConfig;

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
public class SandXposedAndLaunchCompatTest {

    @Before
    public void setUp() {
        Diagnostics.clear();
    }

    @Test
    public void sandXposedDoesNotClampSdkOrFalselyReportSuccessOnAndroid15And16() {
        for (int sdk : new int[] {31, 33, 34, 35, 36}) {
            Diagnostics.clear();
            SandXposed.initForSdk(sdk);
            assertEquals(sdk, SandHookConfig.SDK_INT);
            assertFalse("SandXposed must not claim ART hook support on API " + sdk,
                    SandXposed.isArtHookingSupported());
            assertFalse("SandXposed must not claim initialized on API " + sdk,
                    SandXposed.isInitialized());
            assertNotNull(SandXposed.getLastFailureReason());
            Diagnostics.DiagnosticRecord rec = Diagnostics.getLastError(Diagnostics.XPOSED_FRAMEWORK_INITIALIZATION_FAILED);
            assertNotNull("Expected Xposed diagnostic record for unsupported ART API " + sdk, rec);
            assertNull("Xposed unsupported state must not emit NATIVE_ENGINE_INITIALIZATION_FAILED",
                    Diagnostics.getLastError(Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED));
        }
    }

    @Test
    public void nativeEngineDoesNotReportSuccessWhenNativeLibraryUnavailable() {
        assertFalse(NativeEngine.isLibraryLoaded());
        assertFalse(NativeEngine.launchEngine());
        assertFalse(NativeEngine.isEngineInitialized());
        assertFalse(NativeEngine.isHookInstalled());
        assertNotNull(NativeEngine.getLastError());
    }

    @Test
    public void stubActivityRecordAndBuildLaunchIntentRoundTripCorrectly() {
        ActivityInfo info = new ActivityInfo();
        info.packageName = "com.example.cloned";
        info.name = "com.example.cloned.MainActivity";

        ResolveInfo ri = new ResolveInfo();
        ri.activityInfo = info;

        Intent launchIntent = VirtualCore.get().buildLaunchIntent(ri);
        assertNotNull(launchIntent);
        assertEquals(Intent.ACTION_MAIN, launchIntent.getAction());
        assertTrue(launchIntent.hasCategory(Intent.CATEGORY_LAUNCHER));
        assertEquals("com.example.cloned", launchIntent.getPackage());
        assertEquals(new ComponentName("com.example.cloned", "com.example.cloned.MainActivity"),
                launchIntent.getComponent());
        assertTrue((launchIntent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);

        Intent stub = new Intent();
        StubActivityRecord written = new StubActivityRecord(
                launchIntent,
                info,
                new ComponentName("io.virtualapp", "io.virtualapp.home.LoadingActivity"),
                3
        );
        written.saveToIntent(stub);

        StubActivityRecord restored = new StubActivityRecord(stub);
        assertNotNull(restored.intent);
        assertNotNull(restored.info);
        assertNotNull(restored.caller);
        assertEquals(3, restored.userId);
        assertEquals("com.example.cloned.MainActivity", restored.info.name);
        assertNull(VirtualCore.get().buildLaunchIntent(null));
    }
}
