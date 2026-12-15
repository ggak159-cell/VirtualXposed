package com.lody.virtual.client.stub;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.os.PersistableBundle;

import com.lody.virtual.client.hook.delegate.AppInstrumentation;
import com.lody.virtual.client.hook.delegate.InstrumentationDelegate;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.remote.StubActivityRecord;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class StubActivityAndInstrumentationTest {

    public static class TestStubActivity extends StubActivity {
    }

    @Before
    public void setUp() {
        Diagnostics.clear();
    }

    @Test
    public void stubActivityDetectsInnerIntentReentryLoop() {
        Intent target = new Intent(Intent.ACTION_MAIN);
        target.setComponent(new ComponentName("com.example.cloned", "com.example.cloned.MainActivity"));
        target.putExtra("_VA_|_stub_reentry_", true);

        ActivityInfo info = new ActivityInfo();
        info.packageName = "com.example.cloned";
        info.name = "com.example.cloned.MainActivity";
        info.processName = "com.example.cloned";

        Intent outerStubIntent = new Intent();
        new StubActivityRecord(target, info, new ComponentName("io.virtualapp", "LoadingActivity"), 0)
                .saveToIntent(outerStubIntent);

        ActivityController<TestStubActivity> controller = Robolectric.buildActivity(TestStubActivity.class, outerStubIntent);
        controller.create();
        TestStubActivity activity = controller.get();
        assertTrue(activity.isFinishing());

        Diagnostics.DiagnosticRecord rec = Diagnostics.getLastError(Diagnostics.STUB_ACTIVITY_FAILED);
        assertNotNull(rec);
        assertTrue(rec.summary.contains("re-entry loop"));
    }

    @Test
    public void instrumentationDelegateHandlesNullBaseSafely() {
        InstrumentationDelegate delegate = new InstrumentationDelegate(null);
        Activity activity = Robolectric.buildActivity(Activity.class).get();
        delegate.callActivityOnCreate(activity, new Bundle());
        delegate.callActivityOnCreate(activity, new Bundle(), new PersistableBundle());
        assertNotNull(delegate);
    }

    @Test
    public void appInstrumentationPersistableOnCreateDoesNotThrowWhenNotVirtualProcess() {
        AppInstrumentation inst = AppInstrumentation.getDefault();
        assertNotNull(inst);
        Activity activity = Robolectric.buildActivity(Activity.class).get();
        inst.callActivityOnCreate(activity, new Bundle(), new PersistableBundle());
        assertEquals(AppInstrumentation.class, inst.getClass());
    }
}
