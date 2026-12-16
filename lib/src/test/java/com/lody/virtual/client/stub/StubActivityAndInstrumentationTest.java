package com.lody.virtual.client.stub;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.os.Message;
import android.os.PersistableBundle;
import android.os.RemoteException;

import com.lody.virtual.client.hook.delegate.AppInstrumentation;
import com.lody.virtual.client.hook.delegate.InstrumentationDelegate;
import com.lody.virtual.client.hook.proxies.am.HCallbackStub;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.compat.BundleCompat;
import com.lody.virtual.remote.StubActivityRecord;
import com.lody.virtual.server.interfaces.IUiCallback;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class StubActivityAndInstrumentationTest {

    public static class TestStubActivity extends StubActivity {
    }

    public static class FakeLaunchActivityItem {
        public Intent mIntent;
        public ActivityInfo mInfo;
    }

    public static class FakeTransactionWithItems {
        public final List<Object> mTransactionItems = new ArrayList<>();

        public List<Object> getTransactionItems() {
            return mTransactionItems;
        }
    }

    public static class FakeTransactionWithCallbacks {
        public final List<Object> mActivityCallbacks = new ArrayList<>();

        public List<Object> getCallbacks() {
            return mActivityCallbacks;
        }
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
    public void hCallbackStubHandlesExecuteTransactionItemsAndNotifiesCallbackOnMissingInfo() {
        final AtomicReference<String> failedPkg = new AtomicReference<>();
        final AtomicReference<String> failedCode = new AtomicReference<>();

        IUiCallback.Stub callback = new IUiCallback.Stub() {
            @Override
            public void onAppOpened(String packageName, int userId) throws RemoteException {
            }

            @Override
            public void onAppLaunchFailed(String packageName, int userId, String errorCode, String detail) throws RemoteException {
                failedPkg.set(packageName);
                failedCode.set(errorCode);
            }
        };

        Intent target = new Intent(Intent.ACTION_MAIN);
        target.setPackage("com.vadhod.apkextractor");
        Bundle sender = new Bundle();
        BundleCompat.putBinder(sender, "_VA_|_ui_callback_", callback.asBinder());
        target.putExtra("_VA_|_sender_", sender);

        Intent stubIntent = new Intent();
        new StubActivityRecord(target, null, null, 0).saveToIntent(stubIntent);

        FakeLaunchActivityItem launchItem = new FakeLaunchActivityItem();
        launchItem.mIntent = stubIntent;

        FakeTransactionWithItems tx = new FakeTransactionWithItems();
        tx.mTransactionItems.add(launchItem);

        int executeTxWhat = mirror.android.app.ActivityThread.H.EXECUTE_TRANSACTION != null
                ? mirror.android.app.ActivityThread.H.EXECUTE_TRANSACTION.get()
                : 159;
        Message msg = Message.obtain(null, executeTxWhat, tx);

        boolean consumed = HCallbackStub.getDefault().handleMessage(msg);
        assertTrue("Malformed virtual transaction should be consumed safely", consumed);
        assertEquals("com.vadhod.apkextractor", failedPkg.get());
        assertEquals(Diagnostics.STUB_ACTIVITY_FAILED, failedCode.get());
        Diagnostics.DiagnosticRecord rec = Diagnostics.getLastErrorForPackage("com.vadhod.apkextractor");
        assertNotNull(rec);
        assertEquals(Diagnostics.STUB_ACTIVITY_FAILED, rec.code);
    }

    @Test
    public void hCallbackStubPassesThroughNonVirtualActivityCallbacksTransaction() {
        FakeLaunchActivityItem nonVirtualItem = new FakeLaunchActivityItem();
        nonVirtualItem.mIntent = new Intent(Intent.ACTION_MAIN);

        FakeTransactionWithCallbacks tx = new FakeTransactionWithCallbacks();
        tx.mActivityCallbacks.add(nonVirtualItem);

        int executeTxWhat = mirror.android.app.ActivityThread.H.EXECUTE_TRANSACTION != null
                ? mirror.android.app.ActivityThread.H.EXECUTE_TRANSACTION.get()
                : 159;
        Message msg = Message.obtain(null, executeTxWhat, tx);

        boolean consumed = HCallbackStub.getDefault().handleMessage(msg);
        assertFalse("Non-virtual transactions should pass through to ActivityThread", consumed);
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
