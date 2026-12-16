package com.lody.virtual.helper.compat;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class HiddenApiCompatTest {

    @Before
    public void setUp() {
        HiddenApiCompat.resetForTests();
    }

    @After
    public void tearDown() {
        HiddenApiCompat.resetForTests();
    }

    @Test
    public void exemptAllIsIdempotentAndSafeAcrossCalls() {
        boolean first = HiddenApiCompat.exemptAll();
        assertTrue(HiddenApiCompat.isAttempted());
        boolean second = HiddenApiCompat.exemptAll();
        assertTrue(HiddenApiCompat.isAttempted());
        // On ART (API 28+) both calls return true; on non-ART Robolectric JVM both safely return false without throwing.
        assertTrue(first == second);
    }

    @Test
    @Config(sdk = 35, manifest = Config.NONE)
    public void exemptAllOnApi35ReportsValidMethodOrSafeFallback() {
        HiddenApiCompat.exemptAll();
        assertTrue(HiddenApiCompat.isAttempted());
        org.junit.Assert.assertNotNull(HiddenApiCompat.getMethodUsed());
    }

    @Test
    @Config(sdk = 27, manifest = Config.NONE)
    public void exemptAllSucceedsImmediatelyBelowApi28() {
        assertTrue(HiddenApiCompat.exemptAll());
        assertTrue(HiddenApiCompat.isAttempted());
        assertTrue(HiddenApiCompat.isExempted());
        org.junit.Assert.assertEquals("pre-p", HiddenApiCompat.getMethodUsed());
    }
}
