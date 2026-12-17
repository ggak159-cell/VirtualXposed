package com.lody.virtual.client.stub;

import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.ConditionVariable;
import android.os.DeadObjectException;
import android.os.IBinder;

import androidx.test.core.app.ApplicationProvider;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.ipc.ProviderCall;
import com.lody.virtual.client.ipc.ServiceManagerNative;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.compat.BundleCompat;
import com.lody.virtual.helper.compat.ContentProviderCompat;
import com.lody.virtual.server.BinderProvider;
import com.lody.virtual.server.pm.PackageCacheManager;
import com.lody.virtual.server.pm.VAppManagerService;
import com.lody.virtual.server.pm.VPackageManagerService;
import com.lody.virtual.server.pm.VUserManagerService;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowPackageManager;

import java.lang.reflect.Field;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class StubProviderAndProcessLifecycleTest {

    private String savedStubAuth;
    private String savedServiceAuth;

    @Before
    public void setUp() {
        savedStubAuth = VASettings.STUB_CP_AUTHORITY;
        savedServiceAuth = ServiceManagerNative.SERVICE_CP_AUTH;
        Diagnostics.clear();
        VPackageManagerService.resetForTesting();
        VUserManagerService.resetForTesting();
        VAppManagerService.resetForTesting();
        PackageCacheManager.resetForTesting();
    }

    @After
    public void tearDown() throws Exception {
        VASettings.STUB_CP_AUTHORITY = savedStubAuth;
        ServiceManagerNative.SERVICE_CP_AUTH = savedServiceAuth;
        resetBinderProviderState();
        VPackageManagerService.resetForTesting();
        VUserManagerService.resetForTesting();
        VAppManagerService.resetForTesting();
        PackageCacheManager.resetForTesting();
        Diagnostics.clear();
    }

    private static void resetBinderProviderState() throws Exception {
        Field stateField = BinderProvider.class.getDeclaredField("sInitState");
        stateField.setAccessible(true);
        Class<?> enumCls = stateField.getType();
        Object notInit = Enum.valueOf((Class<Enum>) enumCls, "NOT_INITIALIZED");
        stateField.set(null, notInit);

        Field detailField = BinderProvider.class.getDeclaredField("sInitFailureDetail");
        detailField.setAccessible(true);
        detailField.set(null, null);
    }

    @Test
    public void test5_vaSettingsValidatesManifestProviderDeclarationsAndRejectsMissingDisabledOrDuplicateStubs() {
        String hostPkg = "io.virtualapp.sandvxposed";
        PackageInfo pkgInfo = new PackageInfo();
        pkgInfo.packageName = hostPkg;
        int totalProviders = VASettings.STUB_COUNT + 1;
        pkgInfo.providers = new ProviderInfo[totalProviders];

        ProviderInfo binderInfo = new ProviderInfo();
        binderInfo.packageName = hostPkg;
        binderInfo.authority = hostPkg + "." + ServiceManagerNative.SERVICE_DEF_AUTH;
        binderInfo.name = BinderProvider.class.getName();
        binderInfo.enabled = true;
        pkgInfo.providers[0] = binderInfo;

        for (int i = 0; i < VASettings.STUB_COUNT; i++) {
            ProviderInfo stub = new ProviderInfo();
            stub.packageName = hostPkg;
            stub.authority = hostPkg + "." + VASettings.STUB_DEF_AUTHORITY + i;
            stub.name = VASettings.getStubCP(i);
            stub.enabled = true;
            pkgInfo.providers[i + 1] = stub;
        }

        VASettings.ProviderValidationResult valid = VASettings.validateProviderDeclarations(hostPkg, pkgInfo);
        assertTrue("Expected full valid stub table to pass: " + valid.errors, valid.valid);
        assertEquals(VASettings.STUB_COUNT, valid.declaredStubCount);

        // 1. Disabled stub provider
        pkgInfo.providers[1].enabled = false;
        VASettings.ProviderValidationResult disabledRes = VASettings.validateProviderDeclarations(hostPkg, pkgInfo);
        assertFalse(disabledRes.valid);
        assertTrue(disabledRes.formatSummary().contains("Stub provider disabled"));

        // 2. Class mismatch & duplicate authority
        pkgInfo.providers[1].enabled = true;
        pkgInfo.providers[1].name = "io.virtualapp.WrongStub";
        pkgInfo.providers[2].authority = pkgInfo.providers[1].authority;
        VASettings.ProviderValidationResult badRes = VASettings.validateProviderDeclarations(hostPkg, pkgInfo);
        assertFalse(badRes.valid);
        assertTrue(badRes.formatSummary().contains("Duplicate provider authority"));
        assertTrue(badRes.formatSummary().contains("class mismatch"));

        // 3. validateStubAuthority against Robolectric package manager
        Application app = ApplicationProvider.getApplicationContext();
        ShadowPackageManager spm = Shadows.shadowOf(app.getPackageManager());
        PackageInfo hostManifest = new PackageInfo();
        hostManifest.packageName = app.getPackageName();
        ProviderInfo enabledStub0 = new ProviderInfo();
        enabledStub0.packageName = app.getPackageName();
        enabledStub0.authority = app.getPackageName() + ".virtual_stub_0";
        enabledStub0.name = StubContentProvider.C0.class.getName();
        enabledStub0.enabled = true;
        hostManifest.providers = new ProviderInfo[]{enabledStub0};
        spm.installPackage(hostManifest);

        assertNull(VASettings.validateStubAuthority(app, enabledStub0.authority));
        String missingMsg = VASettings.validateStubAuthority(app, app.getPackageName() + ".virtual_stub_999");
        assertNotNull(missingMsg);
        assertTrue(missingMsg.contains("not registered in host manifest"));

        // Disabled stub detected by resolveContentProvider
        enabledStub0.enabled = false;
        String disabledMsg = VASettings.validateStubAuthority(app, enabledStub0.authority);
        assertNotNull(disabledMsg);
        assertTrue(disabledMsg.contains("disabled in host manifest"));
    }

    @Test
    public void test6_contentProviderCompatAndProviderCallPreserveExceptionsErrorBundlesAndNullResponses() {
        Application app = ApplicationProvider.getApplicationContext();

        // 1. Missing/unregistered authority returns non-success CallResult cleanly
        ContentProviderCompat.CallResult missingResult = ProviderCall.callWithResult(
                app.getPackageName() + ".missing_auth", app, "_VA_|_init_process_", null, new Bundle());
        assertFalse(missingResult.isSuccess());
        assertTrue(missingResult.providerReturnedNull || missingResult.error != null);
        assertNotNull(missingResult.failureReason);

        // 2. Provider throwing SecurityException preserves exact exception & skips long retries
        ContentProvider secProvider = new ContentProvider() {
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
                throw new SecurityException("permission denied for stub");
            }
        };
        ProviderInfo secInfo = new ProviderInfo();
        secInfo.authority = "io.test.sec.provider";
        secInfo.packageName = app.getPackageName();
        secProvider.attachInfo(app, secInfo);
        ShadowContentResolver.registerProviderInternal("io.test.sec.provider", secProvider);

        ContentProviderCompat.CallResult secRes = ProviderCall.callWithResult(
                "io.test.sec.provider", app, "_VA_|_init_process_", null, new Bundle());
        assertFalse(secRes.isSuccess());
        assertNotNull(secRes.error);
        assertTrue(secRes.error instanceof SecurityException);
        assertTrue(secRes.failureReason.contains("SecurityException"));

        // 3. Provider returning structured diagnostic error Bundle
        ContentProvider errBundleProvider = new ContentProvider() {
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
                Bundle b = new Bundle();
                Diagnostics.writeErrorToBundle(b, Diagnostics.PROVIDER_INITIALIZATION_FAILED, "Stub not initialized");
                return b;
            }
        };
        ProviderInfo errInfo = new ProviderInfo();
        errInfo.authority = "io.test.err.provider";
        errInfo.packageName = app.getPackageName();
        errBundleProvider.attachInfo(app, errInfo);
        ShadowContentResolver.registerProviderInternal("io.test.err.provider", errBundleProvider);

        ContentProviderCompat.CallResult errBundleRes = ProviderCall.callWithResult(
                "io.test.err.provider", app, "@", null, new Bundle());
        assertFalse(errBundleRes.isSuccess());
        assertTrue(errBundleRes.hasErrorBundle());
        assertEquals(Diagnostics.PROVIDER_INITIALIZATION_FAILED, errBundleRes.getBundleErrorCode());
        assertTrue(errBundleRes.failureReason.contains("Stub not initialized"));

        // 4. Null Context / authority guarded cleanly
        ContentProviderCompat.CallResult nullAuthRes = ProviderCall.callWithResult("", app, "@", null, null);
        assertFalse(nullAuthRes.isSuccess());
        assertTrue(nullAuthRes.failureReason.contains("authority is null/empty"));

        // 5. DeadObjectException wrapped in CallResult preserves cause when Resolver throws RuntimeException(DeadObjectException)
        ContentProvider deadProvider = new ContentProvider() {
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
                throw new IllegalStateException("wrapped", new DeadObjectException("remote stub died"));
            }
        };
        ProviderInfo deadInfo = new ProviderInfo();
        deadInfo.authority = "io.test.dead.provider";
        deadInfo.packageName = app.getPackageName();
        deadProvider.attachInfo(app, deadInfo);
        ShadowContentResolver.registerProviderInternal("io.test.dead.provider", deadProvider);
        ContentProviderCompat.CallResult deadRes = ProviderCall.callWithResult(
                "io.test.dead.provider", app, "_VA_|_init_process_", null, null);
        assertFalse(deadRes.isSuccess());
        assertNotNull(deadRes.error);
        assertTrue(deadRes.error.getCause() instanceof DeadObjectException);
    }

    @Test
    public void test7_stubContentProviderSupports3ArgAnd4ArgCallAndGuardsStartupAndMissingBinder() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();
        Field startupField = VirtualCore.class.getDeclaredField("isStartUp");
        startupField.setAccessible(true);
        Field lockField = VirtualCore.class.getDeclaredField("initLock");
        lockField.setAccessible(true);
        Field ctxField = VirtualCore.class.getDeclaredField("context");
        ctxField.setAccessible(true);

        boolean prevStartup = startupField.getBoolean(VirtualCore.get());
        ConditionVariable prevLock = (ConditionVariable) lockField.get(VirtualCore.get());
        Context prevCtx = (Context) ctxField.get(VirtualCore.get());

        try {
            ctxField.set(VirtualCore.get(), app);

            StubContentProvider.C0 stubProvider = Robolectric.setupContentProvider(StubContentProvider.C0.class);

            // Case A: Startup not completed -> returns PROVIDER_INITIALIZATION_FAILED error Bundle quickly
            startupField.setBoolean(VirtualCore.get(), false);
            ConditionVariable shortLock = new ConditionVariable(true);
            lockField.set(VirtualCore.get(), shortLock);

            Bundle notReady = stubProvider.call(app.getPackageName() + ".virtual_stub_0",
                    "_VA_|_init_process_", null, new Bundle());
            assertNotNull(notReady);
            assertEquals(Diagnostics.PROVIDER_INITIALIZATION_FAILED,
                    notReady.getString(Diagnostics.EXTRA_ERROR_CODE));
            assertTrue(notReady.getString(Diagnostics.EXTRA_ERROR_MESSAGE)
                    .contains("before VirtualCore startup completed"));

            // Case B: Startup true but missing ProcessRecord binder token -> returns error Bundle
            startupField.setBoolean(VirtualCore.get(), true);
            Bundle extras = new Bundle();
            extras.putString("_VA_|_pkg_", "com.android.chrome");
            extras.putInt("_VA_|_vuid_", 10045);
            Bundle missingTokenRes = stubProvider.call("_VA_|_init_process_", null, extras);
            assertNotNull(missingTokenRes);
            assertEquals(Diagnostics.PROVIDER_INITIALIZATION_FAILED,
                    missingTokenRes.getString(Diagnostics.EXTRA_ERROR_CODE));
            assertTrue(missingTokenRes.getString(Diagnostics.EXTRA_ERROR_MESSAGE)
                    .contains("Missing ProcessRecord binder token"));

            // Case C: Unsupported method on 4-arg call also returns structured diagnostic Bundle
            Bundle badMethod = stubProvider.call(app.getPackageName() + ".virtual_stub_0",
                    "unknown_method", null, null);
            assertEquals(Diagnostics.PROVIDER_INITIALIZATION_FAILED,
                    badMethod.getString(Diagnostics.EXTRA_ERROR_CODE));

            // Case D: Valid initProcess call via both 3-arg and 4-arg overrides succeeds with pid + client binder
            org.robolectric.shadows.ShadowProcess.setPid(4321);
            BundleCompat.putBinder(extras, "_VA_|_binder_", new Binder());
            Bundle healthy = stubProvider.call(app.getPackageName() + ".virtual_stub_0",
                    "_VA_|_init_process_", null, extras);
            assertNotNull(healthy);
            assertFalse("Healthy stub init must not set error code",
                    healthy.containsKey(Diagnostics.EXTRA_ERROR_CODE));
            assertEquals(4321, healthy.getInt("_VA_|_pid_", -1));
            IBinder clientBinder = BundleCompat.getBinder(healthy, "_VA_|_client_");
            assertNotNull(clientBinder);
        } finally {
            startupField.setBoolean(VirtualCore.get(), prevStartup);
            lockField.set(VirtualCore.get(), prevLock);
            ctxField.set(VirtualCore.get(), prevCtx);
        }
    }

    @Test
    public void test8_binderProviderCriticalServiceFailureReturnsProviderInitErrorBundleWithoutBrokenFetcher() throws Exception {
        Application app = ApplicationProvider.getApplicationContext();

        Field startupField = VirtualCore.class.getDeclaredField("isStartUp");
        startupField.setAccessible(true);
        Field ctxField = VirtualCore.class.getDeclaredField("context");
        ctxField.setAccessible(true);
        boolean prevStartup = startupField.getBoolean(VirtualCore.get());
        Context prevCtx = (Context) ctxField.get(VirtualCore.get());

        // Set failing context where critical ActivityManager / UserManager initialization throws
        Context failingContext = new ContextWrapper(app) {
            @Override
            public Context getApplicationContext() {
                return this;
            }

            @Override
            public Object getSystemService(String name) {
                if (Context.ACTIVITY_SERVICE.equals(name) || Context.USER_SERVICE.equals(name)) {
                    throw new IllegalStateException("Simulated Android 15 system service binder failure");
                }
                return super.getSystemService(name);
            }
        };

        try {
            resetBinderProviderState();
            VPackageManagerService.resetForTesting();
            VUserManagerService.resetForTesting();
            VAppManagerService.resetForTesting();
            // Clear VActivityManagerService singleton so BinderProvider must initialize it with failingContext
            Field amsField = com.lody.virtual.server.am.VActivityManagerService.class.getDeclaredField("sService");
            amsField.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.concurrent.atomic.AtomicReference<com.lody.virtual.server.am.VActivityManagerService> ref =
                    (java.util.concurrent.atomic.AtomicReference<com.lody.virtual.server.am.VActivityManagerService>) amsField.get(null);
            if (ref != null) {
                ref.set(null);
            }

            startupField.setBoolean(VirtualCore.get(), true);
            ctxField.set(VirtualCore.get(), failingContext);

            BinderProvider provider = new BinderProvider();
            provider.attachInfo(failingContext, null);
            assertTrue(provider.onCreate());

            Bundle response = provider.call(failingContext.getPackageName() + ".virtual.service.BinderProvider",
                    "@", null, null);
            assertNotNull(response);
            assertEquals(Diagnostics.PROVIDER_INITIALIZATION_FAILED,
                    response.getString(Diagnostics.EXTRA_ERROR_CODE));
            assertNotNull(response.getString(Diagnostics.EXTRA_ERROR_MESSAGE));
            assertNull("Broken ServiceFetcher must not be returned when critical service initialization fails",
                    BundleCompat.getBinder(response, "_VA_|_binder_"));
        } finally {
            startupField.setBoolean(VirtualCore.get(), prevStartup);
            ctxField.set(VirtualCore.get(), prevCtx);
        }
    }
}
