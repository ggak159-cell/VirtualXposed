package com.lody.virtual.client.core;

import android.app.Application;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.ConditionVariable;
import android.os.DeadObjectException;
import android.os.IBinder;

import androidx.test.core.app.ApplicationProvider;

import com.lody.virtual.client.IVClient;
import com.lody.virtual.client.VClientImpl;
import com.lody.virtual.client.env.SpecialComponentList;
import com.lody.virtual.client.env.VirtualRuntime;
import com.lody.virtual.client.hook.base.BinderInvocationProxy;
import com.lody.virtual.client.hook.secondary.ServiceConnectionDelegate;
import com.lody.virtual.client.interfaces.IInjector;
import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.client.ipc.VPackageManager;
import com.lody.virtual.client.stub.VASettings;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.SubsystemState;
import com.lody.virtual.helper.compat.BundleCompat;
import com.lody.virtual.helper.compat.IApplicationThreadCompat;
import com.lody.virtual.helper.compat.ParceledListSliceCompat;
import com.lody.virtual.helper.ipcbus.IPCSingleton;
import com.lody.virtual.remote.PendingResultData;
import com.lody.virtual.server.am.VActivityManagerService;
import com.lody.virtual.server.interfaces.IActivityManager;
import com.lody.virtual.server.interfaces.IPackageManager;
import com.lody.virtual.server.pm.PackageCacheManager;
import com.lody.virtual.server.pm.PackageSetting;
import com.lody.virtual.server.pm.VPackageManagerService;
import com.lody.virtual.server.pm.parser.VPackage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import mirror.android.app.IApplicationThreadU;
import mirror.android.app.LoadedApkU;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class StartupAndReflectionSafetyTest {

    @Before
    public void setUp() {
        Diagnostics.clear();
        SubsystemState.reset();
        PackageCacheManager.resetForTesting();
        VPackageManagerService.resetForTesting();
    }

    @After
    public void tearDown() throws Exception {
        VActivityManager.get().resetSingleton();
        VPackageManager.get().resetSingleton();
        Field sServiceField = VActivityManagerService.class.getDeclaredField("sService");
        sServiceField.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.concurrent.atomic.AtomicReference<VActivityManagerService> ref =
                (java.util.concurrent.atomic.AtomicReference<VActivityManagerService>) sServiceField.get(null);
        if (ref != null) {
            ref.set(null);
        }
        PackageCacheManager.resetForTesting();
        VPackageManagerService.resetForTesting();
        Diagnostics.clear();
        SubsystemState.reset();
    }

    @Test
    @SuppressWarnings("unchecked")
    public void test9_invocationStubManagerIsolatesHookFailuresAndVirtualCoreOpensInitLockInFinally() throws Throwable {
        InvocationStubManager stubMgr = InvocationStubManager.getInstance();
        Field injectorsField = InvocationStubManager.class.getDeclaredField("mInjectors");
        injectorsField.setAccessible(true);
        Map<Class<?>, IInjector> injectors = (Map<Class<?>, IInjector>) injectorsField.get(stubMgr);
        Map<Class<?>, IInjector> saved = new java.util.HashMap<>(injectors);

        AtomicBoolean healthyInjected = new AtomicBoolean(false);
        try {
            injectors.clear();
            IInjector failingInjector = new IInjector() {
                @Override
                public void inject() {
                    throw new RuntimeException("Simulated Android 15 hook mismatch");
                }

                @Override
                public boolean isEnvBad() {
                    return true;
                }
            };
            IInjector healthyInjector = new IInjector() {
                @Override
                public void inject() {
                    healthyInjected.set(true);
                }

                @Override
                public boolean isEnvBad() {
                    return false;
                }
            };
            injectors.put(failingInjector.getClass(), failingInjector);
            injectors.put(healthyInjector.getClass(), healthyInjector);

            stubMgr.injectAll();
            assertTrue("Healthy injector must still run when another injector throws", healthyInjected.get());
            Diagnostics.DiagnosticRecord rec = Diagnostics.getLastError(Diagnostics.FRAMEWORK_HOOK_FAILED);
            assertNotNull("Failing injector must record FRAMEWORK_HOOK_FAILED", rec);
        } finally {
            injectors.clear();
            injectors.putAll(saved);
        }

        Field startupField = VirtualCore.class.getDeclaredField("isStartUp");
        startupField.setAccessible(true);
        Field lockField = VirtualCore.class.getDeclaredField("initLock");
        lockField.setAccessible(true);

        boolean prevStartup = startupField.getBoolean(VirtualCore.get());
        ConditionVariable prevLock = (ConditionVariable) lockField.get(VirtualCore.get());
        ConditionVariable testLock = new ConditionVariable(false);
        try {
            startupField.setBoolean(VirtualCore.get(), false);
            lockField.set(VirtualCore.get(), testLock);

            try {
                VirtualCore.get().startup(null);
            } catch (Throwable ignored) {
            }
            assertTrue("initLock must be opened in VirtualCore.startup() finally block on failure",
                    testLock.block(10));
            assertNull("initLock reference should be cleared after startup unwinds",
                    lockField.get(VirtualCore.get()));
            assertNotNull(VirtualCore.get().getStartupFailureReason());
        } finally {
            startupField.setBoolean(VirtualCore.get(), prevStartup);
            lockField.set(VirtualCore.get(), prevLock);
        }
    }

    @Test
    public void test10_startProcessIfNeedLockedRetriesAcrossThreeStubSlotsWithoutLeavingDuplicateRecords() throws Exception {
        Application appCtx = ApplicationProvider.getApplicationContext();
        Field ctxField = VirtualCore.class.getDeclaredField("context");
        ctxField.setAccessible(true);
        ctxField.set(VirtualCore.get(), appCtx);
        VASettings.ensureAuthoritiesInitialized(appCtx);

        VPackageManagerService.systemReady();
        VActivityManagerService.systemReady(appCtx);
        VActivityManagerService ams = VActivityManagerService.get();

        String pkgName = "com.android.chrome";
        VPackage pkg = new VPackage();
        pkg.packageName = pkgName;
        pkg.applicationInfo = new ApplicationInfo();
        pkg.applicationInfo.packageName = pkgName;
        pkg.applicationInfo.processName = pkgName;
        pkg.activities = new ArrayList<>();
        pkg.receivers = new ArrayList<>();
        pkg.services = new ArrayList<>();
        pkg.providers = new ArrayList<>();
        pkg.requestedPermissions = new ArrayList<>();
        pkg.protectedBroadcasts = new ArrayList<>();

        PackageSetting ps = new PackageSetting();
        ps.packageName = pkgName;
        ps.appId = 10088;
        ps.setInstalled(0, true);
        ps.setLaunched(0, true);
        PackageCacheManager.put(pkg, ps);

        AtomicInteger attempts = new AtomicInteger(0);
        ContentProvider failStub0 = new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public android.database.Cursor query(android.net.Uri u, String[] p, String s, String[] sa, String so) { return null; }
            @Override public String getType(android.net.Uri u) { return null; }
            @Override public android.net.Uri insert(android.net.Uri u, android.content.ContentValues v) { return null; }
            @Override public int delete(android.net.Uri u, String s, String[] sa) { return 0; }
            @Override public int update(android.net.Uri u, android.content.ContentValues v, String s, String[] sa) { return 0; }
            @Override public Bundle call(String authority, String method, String arg, Bundle extras) {
                return call(method, arg, extras);
            }
            @Override public Bundle call(String method, String arg, Bundle extras) {
                attempts.incrementAndGet();
                Bundle err = new Bundle();
                Diagnostics.writeErrorToBundle(err, Diagnostics.PROVIDER_INITIALIZATION_FAILED, "Transient stub 0 failure");
                return err;
            }
        };
        ContentProvider failStub1 = new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public android.database.Cursor query(android.net.Uri u, String[] p, String s, String[] sa, String so) { return null; }
            @Override public String getType(android.net.Uri u) { return null; }
            @Override public android.net.Uri insert(android.net.Uri u, android.content.ContentValues v) { return null; }
            @Override public int delete(android.net.Uri u, String s, String[] sa) { return 0; }
            @Override public int update(android.net.Uri u, android.content.ContentValues v, String s, String[] sa) { return 0; }
            @Override public Bundle call(String authority, String method, String arg, Bundle extras) {
                return call(method, arg, extras);
            }
            @Override public Bundle call(String method, String arg, Bundle extras) {
                attempts.incrementAndGet();
                Bundle err = new Bundle();
                Diagnostics.writeErrorToBundle(err, Diagnostics.PROVIDER_INITIALIZATION_FAILED, "Transient stub 1 failure");
                return err;
            }
        };
        ContentProvider okStub = new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public android.database.Cursor query(android.net.Uri u, String[] p, String s, String[] sa, String so) { return null; }
            @Override public String getType(android.net.Uri u) { return null; }
            @Override public android.net.Uri insert(android.net.Uri u, android.content.ContentValues v) { return null; }
            @Override public int delete(android.net.Uri u, String s, String[] sa) { return 0; }
            @Override public int update(android.net.Uri u, android.content.ContentValues v, String s, String[] sa) { return 0; }
            @Override public Bundle call(String authority, String method, String arg, Bundle extras) {
                return call(method, arg, extras);
            }
            @Override public Bundle call(String method, String arg, Bundle extras) {
                attempts.incrementAndGet();
                Bundle b = new Bundle();
                b.putInt("_VA_|_pid_", 4242);
                IBinder token = extras != null ? BundleCompat.getBinder(extras, "_VA_|_binder_") : null;
                IVClient boundClient = new IVClient.Stub() {
                    @Override public void scheduleReceiver(String pn, ComponentName comp, Intent i, PendingResultData rd) {}
                    @Override public void scheduleNewIntent(String c, IBinder t, Intent i) {}
                    @Override public void finishActivity(IBinder t) {}
                    @Override public IBinder createProxyService(ComponentName c, IBinder binder) { return null; }
                    @Override public IBinder acquireProviderClient(ProviderInfo info) { return null; }
                    @Override public IBinder getAppThread() { return new Binder(); }
                    @Override public IBinder getToken() { return token; }
                    @Override public String getDebugInfo() { return "ok"; }
                };
                BundleCompat.putBinder(b, "_VA_|_client_", boundClient.asBinder());
                return b;
            }
        };

        ProviderInfo failInfo0 = new ProviderInfo();
        failInfo0.packageName = appCtx.getPackageName();
        failInfo0.authority = appCtx.getPackageName() + ".virtual_stub_0";
        failInfo0.name = "com.lody.virtual.client.stub.StubContentProvider$C0";
        failInfo0.enabled = true;

        ProviderInfo failInfo1 = new ProviderInfo();
        failInfo1.packageName = appCtx.getPackageName();
        failInfo1.authority = appCtx.getPackageName() + ".virtual_stub_1";
        failInfo1.name = "com.lody.virtual.client.stub.StubContentProvider$C1";
        failInfo1.enabled = true;

        ProviderInfo okInfo2 = new ProviderInfo();
        okInfo2.packageName = appCtx.getPackageName();
        okInfo2.authority = appCtx.getPackageName() + ".virtual_stub_2";
        okInfo2.name = "com.lody.virtual.client.stub.StubContentProvider$C2";
        okInfo2.enabled = true;

        android.content.pm.PackageInfo hostPkgInfo = new android.content.pm.PackageInfo();
        hostPkgInfo.packageName = appCtx.getPackageName();
        hostPkgInfo.providers = new ProviderInfo[]{failInfo0, failInfo1, okInfo2};
        org.robolectric.Shadows.shadowOf(appCtx.getPackageManager()).installPackage(hostPkgInfo);

        failStub0.attachInfo(appCtx, failInfo0);
        failStub1.attachInfo(appCtx, failInfo1);
        okStub.attachInfo(appCtx, okInfo2);
        ShadowContentResolver.registerProviderInternal(failInfo0.authority, failStub0);
        ShadowContentResolver.registerProviderInternal(failInfo1.authority, failStub1);
        ShadowContentResolver.registerProviderInternal(okInfo2.authority, okStub);

        Method startMethod = VActivityManagerService.class.getDeclaredMethod(
                "startProcessIfNeedLocked", String.class, int.class, String.class);
        startMethod.setAccessible(true);
        Object started = startMethod.invoke(ams, pkgName, 0, pkgName);

        assertNotNull("Expected slot 2 retry to succeed; lastDiag="
                + Diagnostics.getLastErrorForPackage(pkgName), started);
        Field vpidField = started.getClass().getDeclaredField("vpid");
        vpidField.setAccessible(true);
        Field pidField = started.getClass().getDeclaredField("pid");
        pidField.setAccessible(true);
        assertEquals("Expected slot 2 vpid with 3 attempts; actualAttempts=" + attempts.get(),
                2, vpidField.getInt(started));
        assertEquals(3, attempts.get());
        assertEquals(4242, pidField.getInt(started));

        Field pidsField = VActivityManagerService.class.getDeclaredField("mPidsSelfLocked");
        pidsField.setAccessible(true);
        com.lody.virtual.helper.collection.SparseArray<?> pids =
                (com.lody.virtual.helper.collection.SparseArray<?>) pidsField.get(ams);
        assertEquals("Failed stub attempts must not leave duplicate ProcessRecords behind", 1, pids.size());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void test11_attachClientPrunesStaleRecordsAndVActivityManagerRecoversFromDeadObjectException() throws Exception {
        Application appCtx = ApplicationProvider.getApplicationContext();
        VActivityManagerService.systemReady(appCtx);
        VActivityManagerService ams = VActivityManagerService.get();

        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = "com.example.reconnect";
        ai.processName = "com.example.reconnect";

        Class<?> prClass = Class.forName("com.lody.virtual.server.am.ProcessRecord");
        Constructor<?> prCtor = prClass.getDeclaredConstructor(ApplicationInfo.class, String.class, int.class, int.class);
        prCtor.setAccessible(true);
        Field pidField = prClass.getDeclaredField("pid");
        pidField.setAccessible(true);
        Field deadField = prClass.getDeclaredField("dead");
        deadField.setAccessible(true);
        Object stale = prCtor.newInstance(ai, ai.processName, 10099, 1);
        pidField.setInt(stale, 5151);
        Object replacement = prCtor.newInstance(ai, ai.processName, 10099, 1);
        pidField.setInt(replacement, 5151);

        Field pidsField = VActivityManagerService.class.getDeclaredField("mPidsSelfLocked");
        pidsField.setAccessible(true);
        com.lody.virtual.helper.collection.SparseArray<Object> pids =
                (com.lody.virtual.helper.collection.SparseArray<Object>) pidsField.get(ams);
        Field namesField = VActivityManagerService.class.getDeclaredField("mProcessNames");
        namesField.setAccessible(true);
        Object names = namesField.get(ams);
        Method putName = names.getClass().getMethod("put", String.class, int.class, Object.class);
        putName.setAccessible(true);

        synchronized (pids) {
            synchronized (names) {
                pids.put(5151, stale);
                putName.invoke(names, ai.processName, 10099, stale);
            }
        }

        IVClient newClient = new IVClient.Stub() {
            @Override public void scheduleReceiver(String pn, ComponentName comp, Intent i, PendingResultData rd) {}
            @Override public void scheduleNewIntent(String c, IBinder t, Intent i) {}
            @Override public void finishActivity(IBinder t) {}
            @Override public IBinder createProxyService(ComponentName c, IBinder binder) { return null; }
            @Override public IBinder acquireProviderClient(ProviderInfo info) { return null; }
            @Override public IBinder getAppThread() { return new Binder(); }
            @Override public IBinder getToken() { return (IBinder) replacement; }
            @Override public String getDebugInfo() { return "new"; }
        };

        Method attachMethod = VActivityManagerService.class.getDeclaredMethod("attachClient", int.class, IBinder.class);
        attachMethod.setAccessible(true);
        boolean attached = (boolean) attachMethod.invoke(ams, 5151, newClient.asBinder());
        assertTrue(attached);
        assertTrue("Stale ProcessRecord replaced during attachClient must be marked dead",
                deadField.getBoolean(stale));
        assertFalse(deadField.getBoolean(replacement));
        assertSame(replacement, pids.get(5151));

        // Verify VActivityManager transparent DeadObjectException retry & reconnect
        AtomicInteger callCount = new AtomicInteger(0);
        IActivityManager deadOnceThenOk = (IActivityManager) Proxy.newProxyInstance(
                IActivityManager.class.getClassLoader(),
                new Class<?>[]{IActivityManager.class},
                (proxy, method, args) -> {
                    if ("getSystemPid".equals(method.getName())) {
                        if (callCount.getAndIncrement() == 0) {
                            throw new DeadObjectException("Server binder died");
                        }
                        return 4747;
                    }
                    return 0;
                }
        );
        VActivityManager.get().setSingletonForTesting(
                new IPCSingleton<>(IActivityManager.class, () -> deadOnceThenOk));
        assertEquals(4747, VActivityManager.get().getSystemPid());
        assertEquals(2, callCount.get());
    }

    @Test
    public void test12_vActivityManagerPrepareStartActivityMergesClientAndServerTimelinesAndPreservesProviderCode() {
        ActivityInfo chromeAi = new ActivityInfo();
        chromeAi.packageName = "com.android.chrome";
        chromeAi.name = "com.google.android.apps.chrome.Main";
        chromeAi.processName = "com.android.chrome";

        IPackageManager pmProxy = (IPackageManager) Proxy.newProxyInstance(
                IPackageManager.class.getClassLoader(),
                new Class<?>[]{IPackageManager.class},
                (proxy, method, args) -> {
                    if ("getActivityInfo".equals(method.getName())) {
                        return chromeAi;
                    }
                    if ("resolveIntent".equals(method.getName())) {
                        android.content.pm.ResolveInfo ri = new android.content.pm.ResolveInfo();
                        ri.activityInfo = chromeAi;
                        return ri;
                    }
                    return null;
                }
        );
        IActivityManager amProxy = (IActivityManager) Proxy.newProxyInstance(
                IActivityManager.class.getClassLoader(),
                new Class<?>[]{IActivityManager.class},
                (proxy, method, args) -> {
                    if ("prepareStartActivity".equals(method.getName())) {
                        Bundle serverRes = new Bundle();
                        serverRes.putInt("result", com.lody.virtual.helper.compat.ActivityManagerCompat.START_ABORTED);
                        Diagnostics.writeErrorToBundle(serverRes, Diagnostics.PROVIDER_INITIALIZATION_FAILED,
                                "StubContentProvider call returned null for authority=io.virtualapp.sandvxposed.virtual_stub_0");
                        serverRes.putString(Diagnostics.EXTRA_TIMELINE,
                                "COMPATIBILITY_CHECK -> PROCESS_START -> LAUNCH_FAILED (ProviderCall null)");
                        return serverRes;
                    }
                    return null;
                }
        );

        VPackageManager.get().setSingletonForTesting(new IPCSingleton<>(IPackageManager.class, () -> pmProxy));
        VActivityManager.get().setSingletonForTesting(new IPCSingleton<>(IActivityManager.class, () -> amProxy));

        Intent target = new Intent(Intent.ACTION_MAIN);
        target.setPackage("com.android.chrome");
        target.setClassName("com.android.chrome", "com.google.android.apps.chrome.Main");

        Bundle prepared = VActivityManager.get().prepareStartActivity(target, 0);
        assertNotNull(prepared);
        assertEquals(Diagnostics.PROVIDER_INITIALIZATION_FAILED, prepared.getString(Diagnostics.EXTRA_ERROR_CODE));
        String mergedTimeline = prepared.getString(Diagnostics.EXTRA_TIMELINE);
        assertNotNull(mergedTimeline);
        assertTrue("Merged timeline must keep client PREPARE_REQUEST & PM_RESOLVE: " + mergedTimeline,
                mergedTimeline.contains("PREPARE_REQUEST") && mergedTimeline.contains("PM_RESOLVE"));
        assertTrue("Merged timeline must keep server PROCESS_START: " + mergedTimeline,
                mergedTimeline.contains("PROCESS_START"));
    }

    @Test
    public void test13_repoWideAuditReflectionAndServiceConnectionGuardsDoNotThrowOnApi35Mirrors() throws Throwable {
        Application app = ApplicationProvider.getApplicationContext();

        assertNotNull("LoadedApkU.getServiceDispatcher must resolve on API 34-36", LoadedApkU.getServiceDispatcher);
        assertNotNull("IApplicationThreadU.scheduleBindService must resolve on API 34-36",
                IApplicationThreadU.scheduleBindService);

        ServiceConnection dummyConn = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) {}
            @Override public void onServiceDisconnected(ComponentName name) {}
        };
        boolean threwIllegalArg = false;
        try {
            ServiceConnectionDelegate.getDelegate(app, null, 0);
        } catch (IllegalArgumentException expected) {
            threwIllegalArg = true;
        }
        assertTrue("Expected IllegalArgumentException on null connection", threwIllegalArg);
        boolean threwNotSupported = false;
        try {
            ServiceConnectionDelegate.getDelegate(null, dummyConn, 0);
        } catch (RuntimeException expected) {
            threwNotSupported = !(expected instanceof NullPointerException);
        }
        assertTrue("Expected explicit RuntimeException without NPE when LoadedApk missing", threwNotSupported);

        IApplicationThreadCompat.scheduleCreateService(null, null, null, 0);
        IApplicationThreadCompat.scheduleBindService(null, null, null, false, 0);
        IApplicationThreadCompat.scheduleServiceArgs(null, null, false, 0, 0, null);
        assertNull(ParceledListSliceCompat.getList(null));
        assertNull(ParceledListSliceCompat.getList("not-a-slice"));

        ApplicationInfo runtimeAi = new ApplicationInfo();
        runtimeAi.packageName = "io.virtualapp.test";
        VirtualRuntime.setupRuntime("io.virtualapp.test:p0", runtimeAi);
        assertNotNull(SpecialComponentList.protectAction("android.intent.action.BOOT_COMPLETED"));

        BinderInvocationProxy nullServiceProxy = new BinderInvocationProxy(
                android.os.IInterface.class, "nonexistent_virtual_service_name") {
        };
        assertNotNull(nullServiceProxy.getInvocationStub());
        nullServiceProxy.inject();

        Class<?> newIntentDataClass = Class.forName("com.lody.virtual.client.VClientImpl$NewIntentData");
        Constructor<?> dataCtor = newIntentDataClass.getDeclaredConstructor(VClientImpl.class);
        dataCtor.setAccessible(true);
        Object newIntentData = dataCtor.newInstance(VClientImpl.get());
        Field tokenField = newIntentDataClass.getDeclaredField("token");
        tokenField.setAccessible(true);
        tokenField.set(newIntentData, new Binder());
        Field intentField = newIntentDataClass.getDeclaredField("intent");
        intentField.setAccessible(true);
        intentField.set(newIntentData, new Intent(Intent.ACTION_VIEW));
        Method handleNewIntent = VClientImpl.class.getDeclaredMethod("handleNewIntent", newIntentDataClass);
        handleNewIntent.setAccessible(true);
        handleNewIntent.invoke(VClientImpl.get(), newIntentData);
        handleNewIntent.invoke(VClientImpl.get(), (Object) null);
    }

    @Test
    public void test14_attachClientDirectProcessRecordPassThroughAndApplicationThreadResolution() throws Exception {
        Application appCtx = ApplicationProvider.getApplicationContext();
        VActivityManagerService.systemReady(appCtx);
        VActivityManagerService ams = VActivityManagerService.get();

        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = "com.android.chrome";
        ai.processName = "com.android.chrome";

        Class<?> prClass = Class.forName("com.lody.virtual.server.am.ProcessRecord");
        Constructor<?> prCtor = prClass.getDeclaredConstructor(ApplicationInfo.class, String.class, int.class, int.class);
        prCtor.setAccessible(true);
        Field pidField = prClass.getDeclaredField("pid");
        pidField.setAccessible(true);
        Field deadField = prClass.getDeclaredField("dead");
        deadField.setAccessible(true);
        Object targetApp = prCtor.newInstance(ai, ai.processName, 10098, 0);
        pidField.setInt(targetApp, 7788);

        // Client whose getToken() returns an arbitrary Binder (simulating BinderProxy across IPC)
        final Binder remoteProxyBinder = new Binder();
        IVClient proxyClient = new IVClient.Stub() {
            @Override public void scheduleReceiver(String pn, ComponentName comp, Intent i, PendingResultData rd) {}
            @Override public void scheduleNewIntent(String c, IBinder t, Intent i) {}
            @Override public void finishActivity(IBinder t) {}
            @Override public IBinder createProxyService(ComponentName c, IBinder binder) { return null; }
            @Override public IBinder acquireProviderClient(ProviderInfo info) { return null; }
            @Override public IBinder getAppThread() { return new Binder(); }
            @Override public IBinder getToken() { return remoteProxyBinder; }
            @Override public String getDebugInfo() { return "proxyClient"; }
        };

        Method attachMethod = VActivityManagerService.class.getDeclaredMethod("attachClient", prClass, int.class, IBinder.class);
        attachMethod.setAccessible(true);
        boolean attached = (boolean) attachMethod.invoke(ams, targetApp, 7788, proxyClient.asBinder());
        assertTrue("attachClient must succeed when targetApp is passed directly, even if getToken() returns a proxy", attached);
        assertFalse(deadField.getBoolean(targetApp));

        // Verify ApplicationThreadCompat.asInterface handles null and mock binders safely
        assertNull(com.lody.virtual.helper.compat.ApplicationThreadCompat.asInterface(null));
        assertTrue(com.lody.virtual.helper.compat.ApplicationThreadCompat.describeResolutionFailure(null).contains("hiddenApi="));
        // Verify VClientImpl.getAppThread() does not throw
        IBinder appThread = VClientImpl.get().getAppThread();
        // appThread may be null in unit test environment, but call must complete safely
    }

    @Test
    public void test15_attachClientReportsDistinctAppThreadFailureDiagnostics() throws Exception {
        Application appCtx = ApplicationProvider.getApplicationContext();
        VActivityManagerService.systemReady(appCtx);
        VActivityManagerService ams = VActivityManagerService.get();

        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = "com.android.chrome";
        ai.processName = "com.android.chrome";

        Class<?> prClass = Class.forName("com.lody.virtual.server.am.ProcessRecord");
        Constructor<?> prCtor = prClass.getDeclaredConstructor(ApplicationInfo.class, String.class, int.class, int.class);
        prCtor.setAccessible(true);
        Object targetApp = prCtor.newInstance(ai, ai.processName, 10099, 0);

        Method attachMethod = VActivityManagerService.class.getDeclaredMethod("attachClient", prClass, int.class, IBinder.class);
        attachMethod.setAccessible(true);

        // Case 1: client.getAppThread() returns null
        IVClient nullThreadClient = new IVClient.Stub() {
            @Override public void scheduleReceiver(String pn, ComponentName comp, Intent i, PendingResultData rd) {}
            @Override public void scheduleNewIntent(String c, IBinder t, Intent i) {}
            @Override public void finishActivity(IBinder t) {}
            @Override public IBinder createProxyService(ComponentName c, IBinder binder) { return null; }
            @Override public IBinder acquireProviderClient(ProviderInfo info) { return null; }
            @Override public IBinder getAppThread() { return null; }
            @Override public IBinder getToken() { return null; }
            @Override public String getDebugInfo() { return "nullAppThread"; }
        };
        Diagnostics.clear();
        boolean attachedNull = (boolean) attachMethod.invoke(ams, targetApp, 6039, nullThreadClient.asBinder());
        assertFalse(attachedNull);
        Diagnostics.DiagnosticRecord nullRec = Diagnostics.getLastErrorForPackage("com.android.chrome");
        assertNotNull(nullRec);
        assertTrue("Expected null appThread diagnostic, got: " + nullRec.summary,
                nullRec.summary.contains("getAppThread() returned null binder"));

        // Case 2: client.getAppThread() throws RemoteException
        IVClient throwingClient = new IVClient.Stub() {
            @Override public void scheduleReceiver(String pn, ComponentName comp, Intent i, PendingResultData rd) {}
            @Override public void scheduleNewIntent(String c, IBinder t, Intent i) {}
            @Override public void finishActivity(IBinder t) {}
            @Override public IBinder createProxyService(ComponentName c, IBinder binder) { return null; }
            @Override public IBinder acquireProviderClient(ProviderInfo info) { return null; }
            @Override public IBinder getAppThread() throws android.os.RemoteException {
                throw new android.os.RemoteException("ipc failed");
            }
            @Override public IBinder getToken() { return null; }
            @Override public String getDebugInfo() { return "throwing"; }
        };
        Diagnostics.clear();
        boolean attachedThrow = (boolean) attachMethod.invoke(ams, targetApp, 6040, throwingClient.asBinder());
        assertFalse(attachedThrow);
        Diagnostics.DiagnosticRecord throwRec = Diagnostics.getLastErrorForPackage("com.android.chrome");
        assertNotNull(throwRec);
        assertTrue("Expected RemoteException diagnostic, got: " + throwRec.summary,
                throwRec.summary.contains("getAppThread() threw RemoteException"));
    }
}
