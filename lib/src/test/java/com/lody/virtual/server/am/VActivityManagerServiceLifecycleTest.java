package com.lody.virtual.server.am;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.DeadObjectException;
import android.os.IBinder;
import android.os.RemoteException;

import com.lody.virtual.client.IVClient;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.collection.SparseArray;
import com.lody.virtual.helper.compat.BundleCompat;
import com.lody.virtual.server.interfaces.IUiCallback;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class VActivityManagerServiceLifecycleTest {

    private VActivityManagerService ams;

    @Before
    public void setUp() throws Exception {
        Diagnostics.clear();
        android.content.Context context = androidx.test.core.app.ApplicationProvider.getApplicationContext();
        Field ctxField = com.lody.virtual.client.core.VirtualCore.class.getDeclaredField("context");
        ctxField.setAccessible(true);
        ctxField.set(com.lody.virtual.client.core.VirtualCore.get(), context);
        VActivityManagerService.systemReady(context);
        ams = VActivityManagerService.get();
        assertNotNull(ams);
    }

    @After
    public void tearDown() throws Exception {
        Field sServiceField = VActivityManagerService.class.getDeclaredField("sService");
        sServiceField.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.concurrent.atomic.AtomicReference<VActivityManagerService> ref =
                (java.util.concurrent.atomic.AtomicReference<VActivityManagerService>) sServiceField.get(null);
        if (ref != null) {
            ref.set(null);
        }
        Diagnostics.clear();
    }

    @Test
    @SuppressWarnings("unchecked")
    public void handleClientDeadEvictsStaleProcessRecordFromMapsServicesAndStack() throws Exception {
        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = "com.example.deadclient";
        ai.processName = "com.example.deadclient";

        ProcessRecord stale = new ProcessRecord(ai, ai.processName, 10055, 7);
        stale.pid = 7777;
        stale.client = (IVClient) Proxy.newProxyInstance(
                IVClient.class.getClassLoader(),
                new Class<?>[] {IVClient.class},
                (proxy, method, args) -> {
                    if ("asBinder".equals(method.getName())) {
                        return new Binder();
                    }
                    return null;
                }
        );

        Field pidsField = VActivityManagerService.class.getDeclaredField("mPidsSelfLocked");
        pidsField.setAccessible(true);
        SparseArray<ProcessRecord> pids = (SparseArray<ProcessRecord>) pidsField.get(ams);

        Field namesField = VActivityManagerService.class.getDeclaredField("mProcessNames");
        namesField.setAccessible(true);
        ProcessMap<ProcessRecord> names = (ProcessMap<ProcessRecord>) namesField.get(ams);

        synchronized (pids) {
            synchronized (names) {
                pids.put(stale.pid, stale);
                names.put(stale.processName, stale.vuid, stale);
            }
        }

        assertTrue(ams.isAppPid(stale.pid));
        assertTrue(ams.isAppRunning(ai.packageName, 0));

        // Simulate RemoteException / DeadObjectException on client binder dispatch
        ams.handleClientDead(stale, new DeadObjectException("client died"));
        assertTrue(stale.dead);

        synchronized (pids) {
            synchronized (names) {
                assertNull(pids.get(stale.pid));
                assertNull(names.get(stale.processName, stale.vuid));
            }
        }
        assertFalse(ams.isAppRunning(ai.packageName, 0));

        // Ensure queryFreeStubProcessLocked skips dead and cleanly allows reusing freed vpid 7
        Method freeSlotMethod = VActivityManagerService.class.getDeclaredMethod("queryFreeStubProcessLocked");
        freeSlotMethod.setAccessible(true);
        int freeVpid = (int) freeSlotMethod.invoke(ams);
        assertTrue("Expected a valid free vpid >= 0 after evicting stale ProcessRecord", freeVpid >= 0);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void staleProcessRecordWithDeadBinderIsNotReportedAsRunning() throws Exception {
        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = "com.example.stale";
        ai.processName = "com.example.stale";

        ProcessRecord stale = new ProcessRecord(ai, ai.processName, 10066, 3);
        stale.pid = 8888;
        stale.client = null; // Unattached/stale client

        Field pidsField = VActivityManagerService.class.getDeclaredField("mPidsSelfLocked");
        pidsField.setAccessible(true);
        SparseArray<ProcessRecord> pids = (SparseArray<ProcessRecord>) pidsField.get(ams);

        Field namesField = VActivityManagerService.class.getDeclaredField("mProcessNames");
        namesField.setAccessible(true);
        ProcessMap<ProcessRecord> names = (ProcessMap<ProcessRecord>) namesField.get(ams);

        synchronized (pids) {
            synchronized (names) {
                pids.put(stale.pid, stale);
                names.put(stale.processName, stale.vuid, stale);
            }
        }

        assertFalse("ProcessRecord with null client must be treated as dead/stale",
                ams.isAppRunning(ai.packageName, 0));

        // Cleanup
        ams.handleClientDead(stale, null);
    }

    @Test
    public void launchCallbackDeliveredExactlyOnceAndGlobalDiagnosticsNeverLeakToPackageQuery() throws Exception {
        AtomicInteger openedCount = new AtomicInteger(0);
        AtomicInteger failedCount = new AtomicInteger(0);
        final String[] callbackDetail = new String[1];
        IUiCallback.Stub cb = new IUiCallback.Stub() {
            @Override
            public void onAppOpened(String packageName, int userId) throws RemoteException {
                openedCount.incrementAndGet();
            }

            @Override
            public void onAppLaunchFailed(String packageName, int userId, String errorCode, String detail) throws RemoteException {
                callbackDetail[0] = detail;
                failedCount.incrementAndGet();
            }
        };

        Intent targetIntent = new Intent(Intent.ACTION_MAIN);
        Bundle sender = new Bundle();
        BundleCompat.putBinder(sender, "_VA_|_ui_callback_", cb.asBinder());
        targetIntent.putExtra("_VA_|_sender_", sender);

        Method regMethod = VActivityManagerService.class.getDeclaredMethod(
                "registerPendingLaunchCallback", Intent.class, String.class, int.class);
        regMethod.setAccessible(true);
        regMethod.invoke(ams, targetIntent, "com.sosauce.cutecalc", 0);

        // Global diagnostic must not leak to package-scoped getLastLaunchDiagnostic
        ams.reportLaunchDiagnostic(null, -1, Diagnostics.XPOSED_FRAMEWORK_INITIALIZATION_FAILED, "Global Xposed error");
        assertNull(ams.getLastLaunchDiagnostic("com.sosauce.cutecalc", 0));

        Bundle globalDiag = ams.getLastLaunchDiagnostic(null, -1);
        assertNotNull(globalDiag);
        assertEquals(Diagnostics.XPOSED_FRAMEWORK_INITIALIZATION_FAILED,
                globalDiag.getString(Diagnostics.EXTRA_ERROR_CODE));

        Diagnostics.beginLaunchTimeline("com.sosauce.cutecalc", 0, "Test", "prepareStartActivity");
        Diagnostics.recordLaunchStage("com.sosauce.cutecalc", 0, Diagnostics.LaunchStage.PROCESS_START, "Test", "vpid=0");

        // First terminal failure consumes callback once and includes server timeline
        ams.reportLaunchDiagnostic("com.sosauce.cutecalc", 0, Diagnostics.VIRTUAL_PROCESS_START_FAILED, "Start aborted");
        ams.reportLaunchDiagnostic("com.sosauce.cutecalc", 0, Diagnostics.STUB_ACTIVITY_FAILED, "Duplicate fail");

        assertEquals(1, failedCount.get());
        assertEquals(0, openedCount.get());
        assertNotNull(callbackDetail[0]);
        assertTrue("Expected server timeline inside callback detail: " + callbackDetail[0],
                callbackDetail[0].contains("PROCESS_START") && callbackDetail[0].contains("LAUNCH_FAILED"));

        Bundle pkgDiag = ams.getLastLaunchDiagnostic("com.sosauce.cutecalc", 0);
        assertNotNull(pkgDiag);
        assertEquals("com.sosauce.cutecalc", pkgDiag.getString(Diagnostics.EXTRA_PACKAGE_NAME));
        assertNotNull(pkgDiag.getString(Diagnostics.EXTRA_TIMELINE));
    }
}
