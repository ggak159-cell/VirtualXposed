package com.lody.virtual.helper.compat;

import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Bundle;

import androidx.test.core.app.ApplicationProvider;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.server.pm.PackageCacheManager;
import com.lody.virtual.server.pm.PackageSetting;
import com.lody.virtual.server.pm.VAppManagerService;
import com.lody.virtual.server.pm.VPackageManagerService;
import com.lody.virtual.server.pm.VUserManagerService;
import com.lody.virtual.server.pm.parser.PackageParserEx;
import com.lody.virtual.server.pm.parser.VPackage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.StringReader;
import java.lang.reflect.Field;
import java.util.ArrayList;

import mirror.RefStaticMethod;
import mirror.android.content.pm.PackageParserP;
import mirror.android.content.pm.PackageParserV33;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class PackageParserApi35CompatTest {

    @Before
    public void setUp() {
        Diagnostics.clear();
        try {
            Field ctxField = VirtualCore.class.getDeclaredField("context");
            ctxField.setAccessible(true);
            ctxField.set(VirtualCore.get(), ApplicationProvider.getApplicationContext());
        } catch (Throwable ignored) {
        }
        VPackageManagerService.resetForTesting();
        VUserManagerService.resetForTesting();
        VAppManagerService.resetForTesting();
        PackageCacheManager.resetForTesting();
    }

    @After
    public void tearDown() {
        VPackageManagerService.resetForTesting();
        VUserManagerService.resetForTesting();
        VAppManagerService.resetForTesting();
        PackageCacheManager.resetForTesting();
        Diagnostics.clear();
    }

    @Test
    public void test1_api33Through36ResolvesPackageParserV33AndFrameworkPackageUserStateWithoutNpe() {
        Object defaultUserState = PackageParserCompat.getDefaultUserState();
        assertNotNull("Expected non-null FrameworkPackageUserState on API 33-36", defaultUserState);
        assertEquals("android.content.pm.pkg.FrameworkPackageUserStateDefault",
                defaultUserState.getClass().getName());

        for (int tierApi : new int[]{33, 34, 35, 36}) {
            PackageParserCompat.ValidationResult res = PackageParserCompat.validateInitialization(tierApi);
            assertEquals("PackageParserV33", res.activeMirrorName);
            assertTrue("API " + tierApi + " validation must be usable", res.isUsable());
            assertTrue("Primary mirror missing signatures on API " + tierApi + ": " + res.missingSignatures,
                    res.missingSignatures.isEmpty());
        }

        // Both PackageParserV33 (explicit FrameworkPackageUserState) and PackageParserP (bridged) resolve safely on API 35/36
        assertNotNull("PackageParserV33.generateActivityInfo must resolve on API 35/36",
                PackageParserV33.generateActivityInfo);
        assertNotNull(PackageParserV33.generateApplicationInfo);
        assertNotNull(PackageParserV33.generateServiceInfo);
        assertNotNull(PackageParserV33.generateProviderInfo);
        assertNotNull(PackageParserV33.generatePackageInfo);

        PackageParser.Package pkg = com.lody.virtual.helper.utils.Reflect.on(PackageParser.Package.class)
                .create("com.google.android.apps.docs").get();
        pkg.applicationInfo = new ApplicationInfo();
        pkg.applicationInfo.packageName = "com.google.android.apps.docs";
        pkg.applicationInfo.processName = "com.google.android.apps.docs";
        pkg.applicationInfo.className = "com.google.android.apps.docs.app.DocsApplication";
        pkg.applicationInfo.enabled = true;
        pkg.applicationInfo.uid = 10001;
        pkg.mVersionName = "1.24.0";
        pkg.mVersionCode = 240100;

        ActivityInfo actInfo = new ActivityInfo();
        actInfo.packageName = "com.google.android.apps.docs";
        actInfo.name = "com.google.android.apps.docs.app.NewMainProxyActivity";
        actInfo.applicationInfo = pkg.applicationInfo;
        actInfo.enabled = true;

        PackageParser.Activity activity = com.lody.virtual.helper.utils.Reflect.on(PackageParser.Activity.class).create().get();
        activity.info = actInfo;
        activity.className = actInfo.name;
        activity.owner = pkg;

        ServiceInfo svcInfo = new ServiceInfo();
        svcInfo.packageName = "com.google.android.apps.docs";
        svcInfo.name = "com.google.android.apps.docs.sync.SyncService";
        svcInfo.applicationInfo = pkg.applicationInfo;
        svcInfo.enabled = true;
        PackageParser.Service service = com.lody.virtual.helper.utils.Reflect.on(PackageParser.Service.class).create().get();
        service.info = svcInfo;
        service.className = svcInfo.name;
        service.owner = pkg;

        ProviderInfo provInfo = new ProviderInfo();
        provInfo.packageName = "com.google.android.apps.docs";
        provInfo.name = "com.google.android.apps.docs.storage.DocProvider";
        provInfo.authority = "com.google.android.apps.docs.files";
        provInfo.applicationInfo = pkg.applicationInfo;
        provInfo.enabled = true;
        PackageParser.Provider provider = com.lody.virtual.helper.utils.Reflect.on(PackageParser.Provider.class).create().get();
        provider.info = provInfo;
        provider.className = provInfo.name;
        provider.owner = pkg;

        pkg.activities.add(activity);
        pkg.services.add(service);
        pkg.providers.add(provider);

        ActivityInfo resolvedAct = PackageParserCompat.generateActivityInfo(activity, 0);
        ApplicationInfo resolvedApp = PackageParserCompat.generateApplicationInfo(pkg, 0);
        ServiceInfo resolvedSvc = PackageParserCompat.generateServiceInfo(service, 0);
        ProviderInfo resolvedProv = PackageParserCompat.generateProviderInfo(provider, 0);
        PackageInfo resolvedPkg = PackageParserCompat.generatePackageInfo(pkg,
                PackageManager.GET_ACTIVITIES
                        | PackageManager.GET_SERVICES
                        | PackageManager.GET_PROVIDERS
                        | PackageManager.MATCH_DIRECT_BOOT_AWARE
                        | PackageManager.MATCH_DIRECT_BOOT_UNAWARE,
                1000L, 2000L);

        assertNotNull(resolvedAct);
        assertEquals("com.google.android.apps.docs.app.NewMainProxyActivity", resolvedAct.name);
        assertNotNull(resolvedApp);
        assertEquals("com.google.android.apps.docs", resolvedApp.packageName);
        assertNotNull(resolvedSvc);
        assertEquals("com.google.android.apps.docs.sync.SyncService", resolvedSvc.name);
        assertNotNull(resolvedProv);
        assertEquals("com.google.android.apps.docs.storage.DocProvider", resolvedProv.name);
        assertNotNull(resolvedPkg);
        assertEquals("com.google.android.apps.docs", resolvedPkg.packageName);
        assertNotNull(resolvedPkg.activities);
        assertEquals(1, resolvedPkg.activities.length);
    }

    @Test
    public void test2_reflectAndMetadataFallbacksPreserveComponentInfoWhenMirrorHandlesAreNull() {
        RefStaticMethod<ActivityInfo> savedAct = PackageParserV33.generateActivityInfo;
        RefStaticMethod<ApplicationInfo> savedApp = PackageParserV33.generateApplicationInfo;
        RefStaticMethod<ServiceInfo> savedSvc = PackageParserV33.generateServiceInfo;
        RefStaticMethod<ProviderInfo> savedProv = PackageParserV33.generateProviderInfo;
        RefStaticMethod<PackageInfo> savedPkg = PackageParserV33.generatePackageInfo;

        try {
            PackageParserV33.generateActivityInfo = null;
            PackageParserV33.generateApplicationInfo = null;
            PackageParserV33.generateServiceInfo = null;
            PackageParserV33.generateProviderInfo = null;
            PackageParserV33.generatePackageInfo = null;

            PackageParser.Package pkg = com.lody.virtual.helper.utils.Reflect.on(PackageParser.Package.class)
                    .create("com.example.fallback").get();
            pkg.applicationInfo = new ApplicationInfo();
            pkg.applicationInfo.packageName = "com.example.fallback";
            pkg.applicationInfo.processName = "com.example.fallback:main";
            pkg.mAppMetaData = new Bundle();
            pkg.mAppMetaData.putString("feature", "enabled");
            pkg.mVersionCode = 77;
            pkg.mVersionName = "7.7.0";

            ActivityInfo actInfo = new ActivityInfo();
            actInfo.packageName = "com.example.fallback";
            actInfo.name = "com.example.fallback.LauncherActivity";
            PackageParser.Activity activity = com.lody.virtual.helper.utils.Reflect.on(PackageParser.Activity.class).create().get();
            activity.info = actInfo;
            activity.className = actInfo.name;
            activity.owner = pkg;
            activity.metaData = new Bundle();
            activity.metaData.putString("act_meta", "ok");

            ServiceInfo svcInfo = new ServiceInfo();
            svcInfo.packageName = "com.example.fallback";
            svcInfo.name = "com.example.fallback.BgService";
            PackageParser.Service service = com.lody.virtual.helper.utils.Reflect.on(PackageParser.Service.class).create().get();
            service.info = svcInfo;
            service.className = svcInfo.name;
            service.owner = pkg;

            ProviderInfo provInfo = new ProviderInfo();
            provInfo.packageName = "com.example.fallback";
            provInfo.name = "com.example.fallback.Cp";
            provInfo.authority = "com.example.fallback.provider";
            PackageParser.Provider provider = com.lody.virtual.helper.utils.Reflect.on(PackageParser.Provider.class).create().get();
            provider.info = provInfo;
            provider.className = provInfo.name;
            provider.owner = pkg;

            pkg.activities.add(activity);
            pkg.services.add(service);
            pkg.providers.add(provider);

            // Must still succeed without NPE even when primary mirror RefStaticMethods are null
            assertNotNull(PackageParserCompat.generateApplicationInfo(pkg, PackageManager.GET_META_DATA));
            assertNotNull(PackageParserCompat.generateActivityInfo(activity, PackageManager.GET_META_DATA));
            assertNotNull(PackageParserCompat.generateServiceInfo(service, PackageManager.GET_META_DATA));
            assertNotNull(PackageParserCompat.generateProviderInfo(provider, PackageManager.GET_META_DATA));
            PackageInfo pkgInfo = PackageParserCompat.generatePackageInfo(
                    pkg, PackageManager.GET_ACTIVITIES | PackageManager.GET_META_DATA, 1234L, 5678L);
            assertNotNull(pkgInfo);
            assertEquals("com.example.fallback", pkgInfo.packageName);

            // Directly verify metadata fallback methods when reflection itself is bypassed
            ActivityInfo directAct = PackageParserCompat.generateActivityInfoFallback(activity, PackageManager.GET_META_DATA);
            assertNotNull(directAct);
            assertEquals("com.example.fallback.LauncherActivity", directAct.name);
            assertEquals("com.example.fallback", directAct.packageName);
            assertNotNull(directAct.applicationInfo);
            assertEquals("ok", directAct.metaData.getString("act_meta"));

            ApplicationInfo directApp = PackageParserCompat.generateApplicationInfoFallback(pkg, PackageManager.GET_META_DATA);
            assertNotNull(directApp);
            assertEquals("enabled", directApp.metaData.getString("feature"));

            PackageInfo directPkg = PackageParserCompat.generatePackageInfoFallback(
                    pkg, PackageManager.GET_ACTIVITIES | PackageManager.GET_SERVICES | PackageManager.GET_PROVIDERS,
                    1234L, 5678L);
            assertNotNull(directPkg);
            assertEquals("7.7.0", directPkg.versionName);
            assertEquals(77, directPkg.versionCode);
            assertEquals(1, directPkg.activities.length);
            assertEquals(1, directPkg.services.length);
            assertEquals(1, directPkg.providers.length);
        } finally {
            PackageParserV33.generateActivityInfo = savedAct;
            PackageParserV33.generateApplicationInfo = savedApp;
            PackageParserV33.generateServiceInfo = savedSvc;
            PackageParserV33.generateProviderInfo = savedProv;
            PackageParserV33.generatePackageInfo = savedPkg;
        }
    }

    @Test
    public void test3_virtualDocsLauncherActivityResolvesPurelyFromVirtualCacheWithoutHostPmFallback() throws Throwable {
        VPackageManagerService.systemReady();
        VPackageManagerService pm = VPackageManagerService.get();

        // Confirm host PackageManager has NO com.google.android.apps.docs installed
        PackageManager hostPm = ApplicationProvider.getApplicationContext().getPackageManager();
        assertTrue("Host PM should not know about uncloned test package",
                hostPm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).setPackage("com.google.android.apps.docs"), 0).isEmpty());

        VPackage docsPkg = new VPackage();
        docsPkg.packageName = "com.google.android.apps.docs";
        docsPkg.applicationInfo = new ApplicationInfo();
        docsPkg.applicationInfo.packageName = docsPkg.packageName;
        docsPkg.applicationInfo.processName = docsPkg.packageName;
        docsPkg.activities = new ArrayList<>();
        docsPkg.receivers = new ArrayList<>();
        docsPkg.services = new ArrayList<>();
        docsPkg.providers = new ArrayList<>();
        docsPkg.requestedPermissions = new ArrayList<>();
        docsPkg.protectedBroadcasts = new ArrayList<>();

        ActivityInfo docsMain = new ActivityInfo();
        docsMain.packageName = docsPkg.packageName;
        docsMain.name = "com.google.android.apps.docs.app.NewMainProxyActivity";
        docsMain.processName = docsPkg.packageName;
        docsMain.applicationInfo = docsPkg.applicationInfo;
        docsMain.exported = true;
        VPackage.ActivityComponent mainComp = new VPackage.ActivityComponent(docsMain);
        mainComp.owner = docsPkg;
        docsPkg.activities.add(mainComp);

        String manifest = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" "
                + "package=\"com.google.android.apps.docs\">\n"
                + "  <application>\n"
                + "    <activity android:name=\".app.NewMainProxyActivity\">\n"
                + "      <intent-filter>\n"
                + "        <action android:name=\"android.intent.action.MAIN\" />\n"
                + "        <category android:name=\"android.intent.category.LAUNCHER\" />\n"
                + "      </intent-filter>\n"
                + "    </activity>\n"
                + "  </application>\n"
                + "</manifest>\n";
        XmlPullParserFactory factory = XmlPullParserFactory.newInstance();
        factory.setNamespaceAware(true);
        XmlPullParser parser = factory.newPullParser();
        parser.setInput(new StringReader(manifest));
        java.lang.reflect.Method parseMethod = PackageParserEx.class.getDeclaredMethod(
                "parseManifestXml", VPackage.class, XmlPullParser.class);
        parseMethod.setAccessible(true);
        parseMethod.invoke(null, docsPkg, parser);

        PackageSetting ps = new PackageSetting();
        ps.packageName = docsPkg.packageName;
        ps.appId = 10077;
        ps.apkPath = "/data/user/0/io.virtualapp.sandvxposed/virtual/data/app/com.google.android.apps.docs/base.apk";
        ps.libPath = "/data/user/0/io.virtualapp.sandvxposed/virtual/data/app/com.google.android.apps.docs/lib";
        ps.setInstalled(0, true);

        PackageCacheManager.put(docsPkg, ps);

        Intent launcherQuery = new Intent(Intent.ACTION_MAIN);
        launcherQuery.addCategory(Intent.CATEGORY_LAUNCHER);
        launcherQuery.setPackage("com.google.android.apps.docs");

        ResolveInfo resolved = pm.resolveIntent(launcherQuery, null, 0, 0);
        assertNotNull("Expected virtual Docs launcher ActivityInfo purely from virtual cache", resolved);
        assertNotNull(resolved.activityInfo);
        assertEquals("com.google.android.apps.docs", resolved.activityInfo.packageName);
        assertEquals("com.google.android.apps.docs.app.NewMainProxyActivity", resolved.activityInfo.name);

        // Also ensure PackageParserEx never calls PackageManager.getPackageInfo fallback when parsing fails
        VPackage broken = PackageParserEx.parsePackage(new java.io.File("/nonexistent/docs/base.apk"));
        assertNull("Unreadable APK must return null rather than falling back to host PackageManager", broken);
    }

    @Test
    public void test4_validationRecordsPackageParseFailedOnMissingSignaturesAndBuildsCapabilityReport() {
        RefStaticMethod<ActivityInfo> savedAct = PackageParserV33.generateActivityInfo;
        try {
            PackageParserV33.generateActivityInfo = null;
            PackageParserCompat.ValidationResult failed = PackageParserCompat.validateInitialization();
            assertFalse("Expected missing signature when generateActivityInfo is null",
                    failed.missingSignatures.isEmpty());
            assertTrue("Expected reflect/metadata fallback to remain operational",
                    failed.fallbackOperational);

            Diagnostics.DiagnosticRecord rec = Diagnostics.getLastError(Diagnostics.PACKAGE_PARSE_FAILED);
            assertNotNull("Expected PACKAGE_PARSE_FAILED diagnostic emitted on missing mirror signature", rec);
            assertTrue(rec.summary.contains("PackageParserV33"));
        } finally {
            PackageParserV33.generateActivityInfo = savedAct;
        }

        String report = PackageParserCompat.getPackageParserCapabilityReport(35);
        assertTrue(report.contains("TargetTierAPI=35"));
        assertTrue(report.contains("ActiveMirror=PackageParserV33"));
        assertTrue(report.contains("FrameworkPackageUserState"));
    }
}
