package com.lody.virtual.helper;

import android.os.Bundle;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class DiagnosticsTest {

    @Before
    public void setUp() {
        Diagnostics.clear();
    }

    @After
    public void tearDown() {
        Diagnostics.clear();
    }

    @Test
    public void recordsAllFailureCodesAndPreservesRingBufferCapacity() {
        String[] codes = new String[] {
                Diagnostics.APP_INSTALL_FAILED,
                Diagnostics.PACKAGE_PARSE_FAILED,
                Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND,
                Diagnostics.STUB_ACTIVITY_FAILED,
                Diagnostics.VIRTUAL_PROCESS_START_FAILED,
                Diagnostics.APPLICATION_BIND_FAILED,
                Diagnostics.CLASSLOADER_INITIALIZATION_FAILED,
                Diagnostics.NATIVE_ENGINE_INITIALIZATION_FAILED,
                Diagnostics.FRAMEWORK_HOOK_FAILED
        };
        for (int i = 0; i < 80; i++) {
            String code = codes[i % codes.length];
            Diagnostics.record(code, "TestComponent", "failure #" + i, (String) null);
        }

        List<Diagnostics.DiagnosticRecord> recent = Diagnostics.getRecentRecords();
        assertEquals(64, recent.size());
        assertEquals("failure #16", recent.get(0).summary);
        assertEquals("failure #79", recent.get(recent.size() - 1).summary);
        assertNotNull(Diagnostics.getLastError(Diagnostics.FRAMEWORK_HOOK_FAILED));
    }

    @Test
    public void writesAndReadsErrorBundleKeys() {
        Bundle b = new Bundle();
        Diagnostics.writeErrorToBundle(b, Diagnostics.STUB_ACTIVITY_FAILED, "No stub slots free");
        assertEquals(Diagnostics.STUB_ACTIVITY_FAILED, b.getString(Diagnostics.EXTRA_ERROR_CODE));
        assertEquals("No stub slots free", b.getString(Diagnostics.EXTRA_ERROR_MESSAGE));

        Diagnostics.clear();
        assertNull(Diagnostics.getLastError());
    }
}
