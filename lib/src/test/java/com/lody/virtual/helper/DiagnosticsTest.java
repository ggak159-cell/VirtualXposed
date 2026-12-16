package com.lody.virtual.helper;

import android.content.Intent;
import android.os.Bundle;
import android.os.RemoteException;

import com.lody.virtual.helper.compat.BundleCompat;
import com.lody.virtual.server.interfaces.IUiCallback;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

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

    @Test
    public void getLastErrorForPackageIgnoresUnrelatedPackageErrors() {
        Diagnostics.recordForPackage(
                Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND,
                "VirtualCore",
                "com.google.android.feedback",
                0,
                "No virtual launcher activity found for package=com.google.android.feedback userId=0",
                (String) null
        );

        Diagnostics.DiagnosticRecord apkExtractor =
                Diagnostics.getLastErrorForPackage("com.vadhod.apkextractor");
        assertNull("Diagnostic scoped to com.google.android.feedback must not leak to com.vadhod.apkextractor",
                apkExtractor);

        Diagnostics.DiagnosticRecord feedback =
                Diagnostics.getLastErrorForPackage("com.google.android.feedback");
        assertNotNull(feedback);
        assertEquals("com.google.android.feedback", feedback.packageName);

        Diagnostics.recordForPackage(
                Diagnostics.APPLICATION_BIND_FAILED,
                "VClientImpl",
                "com.vadhod.apkextractor",
                0,
                "Failed binding com.vadhod.apkextractor",
                (String) null
        );
        Diagnostics.DiagnosticRecord scoped =
                Diagnostics.getLastErrorForPackage("com.vadhod.apkextractor");
        assertNotNull(scoped);
        assertEquals(Diagnostics.APPLICATION_BIND_FAILED, scoped.code);
        assertEquals("com.vadhod.apkextractor", scoped.packageName);
    }

    @Test
    public void notifyUiCallbackFailedDeliversFailureToAttachedBinder() {
        final AtomicReference<String> receivedPkg = new AtomicReference<>();
        final AtomicReference<String> receivedCode = new AtomicReference<>();
        final AtomicReference<String> receivedDetail = new AtomicReference<>();

        IUiCallback.Stub callback = new IUiCallback.Stub() {
            @Override
            public void onAppOpened(String packageName, int userId) throws RemoteException {
            }

            @Override
            public void onAppLaunchFailed(String packageName, int userId, String errorCode, String detail) throws RemoteException {
                receivedPkg.set(packageName);
                receivedCode.set(errorCode);
                receivedDetail.set(detail);
            }
        };

        Intent targetIntent = new Intent(Intent.ACTION_MAIN);
        Bundle sender = new Bundle();
        BundleCompat.putBinder(sender, "_VA_|_ui_callback_", callback.asBinder());
        targetIntent.putExtra("_VA_|_sender_", sender);

        Diagnostics.notifyUiCallbackFailed(
                targetIntent,
                "com.vadhod.apkextractor",
                0,
                Diagnostics.STUB_ACTIVITY_FAILED,
                "Stub launch failed"
        );

        assertEquals("com.vadhod.apkextractor", receivedPkg.get());
        assertEquals(Diagnostics.STUB_ACTIVITY_FAILED, receivedCode.get());
        assertEquals("Stub launch failed", receivedDetail.get());
    }
}
