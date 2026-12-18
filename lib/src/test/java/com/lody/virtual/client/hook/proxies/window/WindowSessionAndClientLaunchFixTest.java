package com.lody.virtual.client.hook.proxies.window;

import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.view.WindowManager;

import com.lody.virtual.client.VClientImpl;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.fixer.AttributionSourceUtils;
import com.lody.virtual.client.hook.base.MethodInvocationStub;
import com.lody.virtual.client.hook.base.MethodProxy;
import com.lody.virtual.client.hook.providers.ExternalProviderHook;
import com.lody.virtual.client.hook.proxies.window.session.WindowSessionPatch;
import com.lody.virtual.helper.utils.Reflect;
import com.lody.virtual.server.pm.parser.PackageParserEx;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class WindowSessionAndClientLaunchFixTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalHostPkg;

    public interface FakeWindowSession extends IInterface {
        int addToDisplay(IBinder window, WindowManager.LayoutParams attrs, int viewVisibility, int displayId);

        int addToDisplayAsUser(IBinder window, WindowManager.LayoutParams attrs, int viewVisibility, int displayId, int userId);

        int addToDisplayWithoutInputChannelAsUser(IBinder window, WindowManager.LayoutParams attrs, int viewVisibility, int displayId, int userId);

        int relayoutAsync(IBinder window, WindowManager.LayoutParams attrs, int width, int height);
    }

    @Before
    public void setUp() throws Exception {
        Field hostPkgField = VirtualCore.class.getDeclaredField("hostPkgName");
        hostPkgField.setAccessible(true);
        originalHostPkg = (String) hostPkgField.get(VirtualCore.get());
        hostPkgField.set(VirtualCore.get(), "io.virtualapp.sandvxposed");
    }

    @After
    public void tearDown() throws Exception {
        Field hostPkgField = VirtualCore.class.getDeclaredField("hostPkgName");
        hostPkgField.setAccessible(true);
        hostPkgField.set(VirtualCore.get(), originalHostPkg);
    }

    @Test
    public void windowSessionPatchRewritesPackageOnAndroid15SessionTransactions() {
        AtomicReference<String> seenPkg = new AtomicReference<>();
        FakeWindowSession rawSession = (FakeWindowSession) Proxy.newProxyInstance(
                FakeWindowSession.class.getClassLoader(),
                new Class<?>[]{FakeWindowSession.class},
                (proxy, method, args) -> {
                    if (args != null) {
                        for (Object arg : args) {
                            if (arg instanceof WindowManager.LayoutParams) {
                                seenPkg.set(((WindowManager.LayoutParams) arg).packageName);
                            }
                        }
                    }
                    return 0;
                }
        );

        assertFalse(WindowSessionPatch.isWrapped(rawSession));
        WindowSessionPatch patch = new WindowSessionPatch(rawSession);
        assertFalse("isEnvBad() must be false when proxy interface exists", patch.isEnvBad());

        IInterface wrapped = WindowSessionPatch.wrap(rawSession);
        assertNotNull(wrapped);
        assertTrue(WindowSessionPatch.isWrapped(wrapped));
        assertSame("Wrapping an already wrapped session must be idempotent",
                wrapped, WindowSessionPatch.wrap(wrapped));

        FakeWindowSession session = (FakeWindowSession) wrapped;

        WindowManager.LayoutParams params1 = new WindowManager.LayoutParams();
        params1.packageName = "com.android.chrome";
        session.addToDisplayAsUser(null, params1, 0, 0, 0);
        assertEquals("io.virtualapp.sandvxposed", seenPkg.get());
        assertEquals("io.virtualapp.sandvxposed", params1.packageName);

        WindowManager.LayoutParams params2 = new WindowManager.LayoutParams();
        params2.packageName = "com.android.chrome";
        session.relayoutAsync(null, params2, 1080, 2400);
        assertEquals("io.virtualapp.sandvxposed", seenPkg.get());
        assertEquals("io.virtualapp.sandvxposed", params2.packageName);

        WindowManager.LayoutParams params3 = new WindowManager.LayoutParams();
        params3.packageName = "com.android.chrome";
        session.addToDisplayWithoutInputChannelAsUser(null, params3, 0, 0, 0);
        assertEquals("io.virtualapp.sandvxposed", seenPkg.get());
        assertEquals("io.virtualapp.sandvxposed", params3.packageName);
    }

    @Test
    public void buildDexAndNativeLibraryPathsIncludeSplitsSharedLibsAndApkNativeDirs() {
        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = "com.android.chrome";
        ai.sourceDir = "/data/app/chrome/base.apk";
        ai.publicSourceDir = "/data/app/chrome/base.apk";
        ai.splitSourceDirs = new String[]{
                "/data/app/chrome/split_chrome.apk",
                "/data/app/chrome/split_config.arm64_v8a.apk"
        };
        ai.sharedLibraryFiles = new String[]{
                "/data/app/trichrome/TrichromeLibrary.apk"
        };
        ai.nativeLibraryDir = "/data/user/0/io.virtualapp/virtual/data/app/com.android.chrome/lib";

        String dexPath = VClientImpl.buildDexPath(ai, ai.sourceDir);
        assertNotNull(dexPath);
        assertTrue(dexPath.contains("/data/app/chrome/base.apk"));
        assertTrue(dexPath.contains("/data/app/chrome/split_chrome.apk"));
        assertTrue(dexPath.contains("/data/app/chrome/split_config.arm64_v8a.apk"));
        assertTrue(dexPath.contains("/data/app/trichrome/TrichromeLibrary.apk"));
        assertEquals(dexPath.indexOf("/data/app/chrome/base.apk"), dexPath.lastIndexOf("/data/app/chrome/base.apk"));

        String libSearchPath = VClientImpl.buildNativeLibrarySearchPath(
                ai, "/data/app/chrome/lib/arm64", ai.sourceDir, new String[]{"arm64-v8a"});
        assertNotNull(libSearchPath);
        assertTrue(libSearchPath.contains(ai.nativeLibraryDir));
        assertTrue(libSearchPath.contains("/data/app/chrome/lib/arm64"));
        assertTrue(libSearchPath.contains("/data/app/chrome/split_config.arm64_v8a.apk!/lib/arm64-v8a"));
        assertTrue(libSearchPath.contains("/data/app/trichrome/TrichromeLibrary.apk!/lib/arm64-v8a"));
    }

    @Test
    public void ioRedirectRulesRegisterLibPrefixesBeforePackageDataDir() {
        List<String[]> rules = VClientImpl.buildIoRedirectRules(
                "com.android.chrome",
                "/data/user/0/io.virtualapp/virtual/data/user/0/com.android.chrome",
                "/data/user/0/io.virtualapp/virtual/data/app/com.android.chrome/lib",
                "/data/user/0/io.virtualapp/virtual/data/user/0/com.android.chrome/lib",
                35
        );

        int firstDataRuleIdx = -1;
        int lastLibRuleIdx = -1;
        for (int i = 0; i < rules.size(); i++) {
            String src = rules.get(i)[0];
            if (src.endsWith("/lib") || src.endsWith("/lib/")) {
                lastLibRuleIdx = i;
            } else if ((src.equals("/data/data/com.android.chrome")
                    || src.equals("/data/user/0/com.android.chrome")
                    || src.equals("/data/user_de/0/com.android.chrome"))
                    && firstDataRuleIdx == -1) {
                firstDataRuleIdx = i;
            }
        }
        assertTrue("Expected /lib rules to be present", lastLibRuleIdx >= 0);
        assertTrue("Expected parent data dir rules to be present", firstDataRuleIdx >= 0);
        assertTrue("All /lib redirect rules must precede parent data dir rules so relocate_path matches first",
                lastLibRuleIdx < firstDataRuleIdx);
    }

    @Test
    public void applyHostSplitAndLibraryInfoPreservesSplitsAndFallsBackNativeLibDir() throws Exception {
        File hostBase = tempFolder.newFile("base.apk");
        File hostLibDir = tempFolder.newFolder("host_lib_arm64");
        File emptyLocalLibDir = tempFolder.newFolder("empty_local_lib");

        ApplicationInfo virtualAi = new ApplicationInfo();
        virtualAi.packageName = "com.android.chrome";
        virtualAi.nativeLibraryDir = emptyLocalLibDir.getAbsolutePath();

        ApplicationInfo hostInfo = new ApplicationInfo();
        hostInfo.packageName = "com.android.chrome";
        hostInfo.sourceDir = hostBase.getAbsolutePath();
        hostInfo.publicSourceDir = hostBase.getAbsolutePath();
        hostInfo.splitSourceDirs = new String[]{"/data/app/chrome/split_chrome.apk"};
        hostInfo.splitPublicSourceDirs = new String[]{"/data/app/chrome/split_chrome.apk"};
        hostInfo.sharedLibraryFiles = new String[]{"/data/app/trichrome/TrichromeLibrary.apk"};
        hostInfo.nativeLibraryDir = hostLibDir.getAbsolutePath();

        PackageParserEx.applyHostSplitAndLibraryInfo(virtualAi, hostInfo);

        assertEquals(hostBase.getAbsolutePath(), virtualAi.sourceDir);
        assertArrayEquals(new String[]{"/data/app/chrome/split_chrome.apk"}, virtualAi.splitSourceDirs);
        assertArrayEquals(new String[]{"/data/app/trichrome/TrichromeLibrary.apk"}, virtualAi.sharedLibraryFiles);
        assertEquals(hostLibDir.getAbsolutePath(), virtualAi.nativeLibraryDir);
    }

    @Test
    public void attributionSourceRewriteSanitizesUidPidPackageAndNextChain() {
        AttributionSource nextSource = new AttributionSource.Builder(10008)
                .setPackageName("com.android.chrome")
                .build();
        AttributionSource rootSource = new AttributionSource.Builder(10008)
                .setPackageName("com.android.chrome")
                .setNext(nextSource)
                .build();

        assertEquals(10008, rootSource.getUid());
        assertEquals("com.android.chrome", rootSource.getPackageName());
        assertNotNull(rootSource.getNext());
        assertEquals(10008, rootSource.getNext().getUid());
        assertEquals("com.android.chrome", rootSource.getNext().getPackageName());

        AttributionSourceUtils.rewriteAttributionSource(rootSource, "io.virtualapp.sandvxposed", 10215, 6039);

        assertEquals(10215, rootSource.getUid());
        assertEquals("io.virtualapp.sandvxposed", rootSource.getPackageName());
        assertEquals(6039, rootSource.getPid());

        AttributionSource rewrittenNext = rootSource.getNext();
        assertNotNull(rewrittenNext);
        assertEquals(10215, rewrittenNext.getUid());
        assertEquals("io.virtualapp.sandvxposed", rewrittenNext.getPackageName());
        assertEquals(6039, rewrittenNext.getPid());
    }

    @Test
    public void attributionSourceUtilsScansBundlesAndArrays() {
        AttributionSource source = new AttributionSource.Builder(10008)
                .setPackageName("com.android.chrome")
                .build();
        Bundle bundle = new Bundle();
        bundle.putParcelable("source_key", source);

        Object[] args = new Object[]{"other_arg", bundle, new Object[]{source}};
        AttributionSourceUtils.rewriteAllAttributionSources(args, "io.virtualapp.sandvxposed", 10215, 6039);

        assertEquals(10215, source.getUid());
        assertEquals("io.virtualapp.sandvxposed", source.getPackageName());
        assertEquals(6039, source.getPid());
    }

    public static class FakeContextImpl extends ContextWrapper {
        public Object mAttributionSource;

        public FakeContextImpl(Object attr) {
            super(null);
            this.mAttributionSource = attr;
        }
    }

    @Test
    public void attributionSourceUtilsFixContextUpdatesContextImplAndWrappers() {
        AttributionSource source = new AttributionSource.Builder(10008)
                .setPackageName("com.android.chrome")
                .build();

        FakeContextImpl baseContext = new FakeContextImpl(source);
        ContextWrapper wrapper = new ContextWrapper(baseContext);

        AttributionSourceUtils.fixContext(wrapper, "io.virtualapp.sandvxposed", 10215, 6039);

        assertEquals(10215, source.getUid());
        assertEquals("io.virtualapp.sandvxposed", source.getPackageName());
        assertEquals(6039, source.getPid());
    }

    @Test
    public void externalProviderHookProcessArgsRewritesAttributionSourceAndAppPackage() throws Exception {
        AttributionSource source = new AttributionSource.Builder(10008)
                .setPackageName("com.android.chrome")
                .build();

        ExternalProviderHook hook = new ExternalProviderHook(null);
        Object[] args = new Object[]{source, "com.android.chrome", 123};

        java.lang.reflect.Method processArgsMethod = ExternalProviderHook.class.getDeclaredMethod(
                "processArgs", java.lang.reflect.Method.class, Object[].class);
        processArgsMethod.setAccessible(true);
        processArgsMethod.invoke(hook, null, (Object) args);

        assertEquals(VirtualCore.get().myUid(), source.getUid());
        assertEquals("io.virtualapp.sandvxposed", source.getPackageName());
    }

    @Test
    public void serviceProcessNameNormalizationNormalizesSandboxedServices() {
        android.content.pm.ServiceInfo serviceInfo = new android.content.pm.ServiceInfo();
        serviceInfo.packageName = "com.android.chrome";
        serviceInfo.processName = "com.android.chrome:sandboxed_process0";

        String normalized = com.lody.virtual.helper.utils.ComponentUtils.getProcessName(serviceInfo);
        assertEquals("com.android.chrome", normalized);
    }
}
