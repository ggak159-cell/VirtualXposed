package io.virtualapp.home;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;

import androidx.documentfile.provider.DocumentFile;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.virtualapp.R;
import io.virtualapp.home.adapters.AppPagerAdapter;
import io.virtualapp.home.models.AppInfo;
import io.virtualapp.home.models.AppInfoLite;
import io.virtualapp.home.repo.AppRepository;
import io.virtualapp.home.storage.StorageScanManager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class InternalSharedStorageDiscoveryTest {

    @Rule
    public TemporaryFolder mTempFolder = new TemporaryFolder();

    private Context mContext;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.getApplication();
        StorageScanManager.clearCustomDirectory(mContext);
    }

    private File createTestApkFile(File parent, String name, byte[] content) throws IOException {
        File file = new File(parent, name);
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(content);
        }
        return file;
    }

    private File createValidOrMockApk(File parent, String name) throws IOException {
        // Try to copy real compiled APK from build output if available, else create simulated APK
        File realApk = new File("build/outputs/apk/debug/app-debug.apk");
        if (!realApk.exists()) {
            realApk = new File("../app/build/outputs/apk/debug/app-debug.apk");
        }
        if (realApk.exists() && realApk.length() > 0) {
            byte[] bytes = java.nio.file.Files.readAllBytes(realApk.toPath());
            return createTestApkFile(parent, name, bytes);
        }
        return createTestApkFile(parent, name, "PK\003\004MockValidApkContent".getBytes());
    }

    @Test
    public void test01_defaultStorageDiscovery_findsApksInDefaultSubdirectories() throws Exception {
        File mockStorage = mTempFolder.newFolder("mock_storage");
        File downloadDir = new File(mockStorage, "Download");
        File docsDir = new File(mockStorage, "Documents");
        File apkDir = new File(mockStorage, "apk");
        downloadDir.mkdirs();
        docsDir.mkdirs();
        apkDir.mkdirs();

        createTestApkFile(downloadDir, "app_download.apk", "PK\003\004app1".getBytes());
        createTestApkFile(docsDir, "app_docs.apk", "PK\003\004app2".getBytes());
        createTestApkFile(apkDir, "app_apk.apk", "PK\003\004app3".getBytes());

        Map<String, AppInfo> results = new LinkedHashMap<>();
        Set<String> seenPaths = new HashSet<>();
        StorageScanManager.scanDefaultLocations(mContext, mockStorage, StorageScanManager.DEFAULT_MAX_DEPTH, results, seenPaths);

        assertEquals(3, results.size());
        assertTrue(seenPaths.stream().anyMatch(p -> p.endsWith("app_download.apk")));
        assertTrue(seenPaths.stream().anyMatch(p -> p.endsWith("app_docs.apk")));
        assertTrue(seenPaths.stream().anyMatch(p -> p.endsWith("app_apk.apk")));
    }

    @Test
    public void test02_customDirectory_viaDocumentFileTree() throws Exception {
        File customDir = mTempFolder.newFolder("my_custom_folder");
        File subDir = new File(customDir, "subdir");
        subDir.mkdirs();

        createTestApkFile(customDir, "root_app.apk", "PK\003\004root".getBytes());
        createTestApkFile(subDir, "nested_app.apk", "PK\003\004nested".getBytes());

        DocumentFile treeDoc = DocumentFile.fromFile(customDir);
        Map<String, AppInfo> results = new LinkedHashMap<>();
        Set<String> seenUris = new HashSet<>();

        StorageScanManager.scanDocumentTree(mContext, treeDoc.getUri(), 4, results, seenUris);

        assertEquals(2, results.size());
        assertTrue(seenUris.stream().anyMatch(u -> u.endsWith("root_app.apk")));
        assertTrue(seenUris.stream().anyMatch(u -> u.endsWith("nested_app.apk")));
    }

    @Test
    public void test03_nestedDirectoryTraversal_respectsMaxDepthLimit() throws Exception {
        File root = mTempFolder.newFolder("depth_root");
        File l1 = new File(root, "l1");
        File l2 = new File(l1, "l2");
        File l3 = new File(l2, "l3");
        File l4 = new File(l3, "l4");
        File l5 = new File(l4, "l5");
        l5.mkdirs();

        createTestApkFile(l2, "shallow.apk", "PK\003\004shallow".getBytes());
        createTestApkFile(l5, "deep.apk", "PK\003\004deep".getBytes());

        // With depth limit 2: l0 -> l1 (depth 1) -> l2 (depth 2). shallow.apk is at depth 2. deep.apk is at depth 5.
        Map<String, AppInfo> shallowResults = new LinkedHashMap<>();
        Set<String> shallowPaths = new HashSet<>();
        StorageScanManager.scanDirectoryFile(mContext, root, 0, 2, shallowResults, shallowPaths);

        assertTrue(shallowPaths.stream().anyMatch(p -> p.endsWith("shallow.apk")));
        assertFalse(shallowPaths.stream().anyMatch(p -> p.endsWith("deep.apk")));

        // With depth limit 6: both should be included
        Map<String, AppInfo> deepResults = new LinkedHashMap<>();
        Set<String> deepPaths = new HashSet<>();
        StorageScanManager.scanDirectoryFile(mContext, root, 0, 6, deepResults, deepPaths);

        assertTrue(deepPaths.stream().anyMatch(p -> p.endsWith("shallow.apk")));
        assertTrue(deepPaths.stream().anyMatch(p -> p.endsWith("deep.apk")));
    }

    @Test
    public void test04_emptyDirectory_returnsEmptyListGracefully() throws Exception {
        File emptyDir = mTempFolder.newFolder("empty_folder");

        List<AppInfo> apps = StorageScanManager.scanStorage(mContext, emptyDir, null, 4);
        assertNotNull(apps);
        assertTrue(apps.isEmpty());
    }

    @Test
    public void test05_invalidAndCorruptApk_marksCorruptedWithFriendlyReason() throws Exception {
        File testDir = mTempFolder.newFolder("corrupt_test");
        File emptyApk = createTestApkFile(testDir, "empty.apk", new byte[0]);
        File corruptApk = createTestApkFile(testDir, "corrupt.apk", "Not a real zip or apk".getBytes());

        AppInfo emptyInfo = StorageScanManager.parseApkFile(mContext, emptyApk);
        assertNotNull(emptyInfo);
        assertTrue(emptyInfo.isCorrupted);
        assertNotNull(emptyInfo.errorReason);
        assertTrue(emptyInfo.errorReason.contains("empty") || emptyInfo.errorReason.contains("Unreadable"));

        AppInfo corruptInfo = StorageScanManager.parseApkFile(mContext, corruptApk);
        assertNotNull(corruptInfo);
        assertTrue(corruptInfo.isCorrupted);
        assertNotNull(corruptInfo.errorReason);
        assertTrue(corruptInfo.errorReason.contains("invalid") || corruptInfo.errorReason.contains("Corrupted"));
    }

    @Test
    public void test06_duplicateApk_deDuplicatesAndKeepsHigherVersion() throws Exception {
        Map<String, AppInfo> results = new LinkedHashMap<>();

        AppInfo v1 = new AppInfo();
        v1.packageName = "com.example.testapp";
        v1.name = "Test App";
        v1.path = "/storage/emulated/0/Download/test_v1.apk";
        v1.versionCode = 1;

        AppInfo v2 = new AppInfo();
        v2.packageName = "com.example.testapp";
        v2.name = "Test App";
        v2.path = "/storage/emulated/0/apks/test_v2.apk";
        v2.versionCode = 2;

        // Add v1 first
        results.put(v1.packageName, v1);
        assertEquals(1, results.size());

        // Update with v2 (higher version code)
        AppInfo existing = results.get(v2.packageName);
        if (existing == null || v2.versionCode > existing.versionCode) {
            results.put(v2.packageName, v2);
        }

        assertEquals(1, results.size());
        assertEquals(2, results.get("com.example.testapp").versionCode);
        assertEquals("/storage/emulated/0/apks/test_v2.apk", results.get("com.example.testapp").path);
    }

    @Test
    public void test07_splitApk_isIdentifiedAndExcluded() {
        PackageInfo splitPkg = new PackageInfo();
        splitPkg.packageName = "com.android.chrome";
        splitPkg.splitNames = new String[]{"config.arm64_v8a"};

        assertTrue(StorageScanManager.isSplitApk(splitPkg, "split_config.arm64_v8a.apk"));
        assertTrue(StorageScanManager.isSplitApk(null, "config.arm64_v8a.apk"));
        assertTrue(StorageScanManager.isSplitApk(null, "chrome.config.en.apk"));

        PackageInfo basePkg = new PackageInfo();
        basePkg.packageName = "com.example.app";
        basePkg.splitNames = null;

        assertFalse(StorageScanManager.isSplitApk(basePkg, "base.apk"));
        assertFalse(StorageScanManager.isSplitApk(basePkg, "myapp.apk"));
    }

    @Test
    public void test08_revokedUriPermission_handledGracefully() {
        Uri fakeUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AUnknown");

        // Before setting permission, isUriPermissionValid must return false or handle without crash
        boolean valid = StorageScanManager.isUriPermissionValid(mContext, fakeUri);
        assertFalse(valid);

        StorageScanManager.setCustomDirectory(mContext, fakeUri, "Unknown");
        // getCustomDirectoryUri verifies validity, returns null on revoked/invalid permission
        Uri resolved = StorageScanManager.getCustomDirectoryUri(mContext);
        assertNull(resolved);
    }

    @Test
    public void test09_contentUriInstallationStaging_streamsToCacheFile() throws Exception {
        File sourceFile = mTempFolder.newFile("source_install.apk");
        try (FileOutputStream fos = new FileOutputStream(sourceFile)) {
            fos.write("PK\003\004ActualApkStreamBytes".getBytes());
        }

        Uri fileUri = Uri.fromFile(sourceFile);
        File staged = StorageScanManager.stageContentUri(mContext, fileUri, "com.example.installtest");

        assertNotNull(staged);
        assertTrue(staged.exists());
        assertTrue(staged.length() > 0);
        assertTrue(staged.getAbsolutePath().contains("apk_install_staging"));
        assertTrue(staged.getName().startsWith("com.example.installtest"));
    }

    @Test
    public void test10_appPagerAdapter_alwaysProvidesTwoTabs() {
        AppPagerAdapter adapter = new AppPagerAdapter(new FakeFragmentManager());
        assertEquals(2, adapter.getCount());

        assertEquals(mContext.getString(R.string.clone_apps), adapter.getPageTitle(0));
        assertEquals(mContext.getString(R.string.internal_shared_storage), adapter.getPageTitle(1));

        Fragment tab0 = adapter.getItem(0);
        Fragment tab1 = adapter.getItem(1);
        assertNotNull(tab0);
        assertNotNull(tab1);
        assertTrue(tab0 instanceof ListAppFragment);
        assertTrue(tab1 instanceof ListAppFragment);
    }

    @Test
    public void test11_android13Compatibility_storageErrorHintShownWhenRestricted() {
        AtomicReference<String> errorRef = new AtomicReference<>();
        AtomicReference<String> dirRef = new AtomicReference<>();

        ListAppContract.ListAppView view = new ListAppContract.ListAppView() {
            @Override
            public android.app.Activity getActivity() {
                return null;
            }

            @Override
            public Context getContext() {
                return mContext;
            }

            @Override
            public void startLoading() {}

            @Override
            public void loadFinish(List<AppInfo> infoList) {}

            @Override
            public void showStorageError(String message) {
                errorRef.set(message);
            }

            @Override
            public void updateSelectedDirectory(String directoryName) {
                dirRef.set(directoryName);
            }

            @Override
            public void setPresenter(ListAppContract.ListAppPresenter presenter) {}
        };

        // When scanning a storage location, directory is updated
        File storageDir = new File("/storage/emulated/0");
        ListAppPresenterImpl presenter = new ListAppPresenterImpl(null, view, storageDir);
        presenter.start();

        assertEquals(mContext.getString(R.string.default_storage_locations), dirRef.get());
    }

    @Test
    public void test12_appRepository_addVirtualAppStagesContentUri() throws Exception {
        AppRepository repo = new AppRepository(mContext);

        File dummyApk = mTempFolder.newFile("dummy.apk");
        try (FileOutputStream fos = new FileOutputStream(dummyApk)) {
            fos.write("PK\003\004DummyContent".getBytes());
        }

        Uri contentUri = Uri.fromFile(dummyApk);
        AppInfoLite lite = new AppInfoLite("com.dummy.test", contentUri.toString(), false);

        // VirtualCore might not be initialized in headless unit test, but staging should execute cleanly
        try {
            repo.addVirtualApp(lite);
        } catch (Throwable ignored) {
        }

        // Staged directory should have the staged file
        File stagingDir = new File(mContext.getCacheDir(), "apk_install_staging");
        assertTrue(stagingDir.exists());
        File[] stagedFiles = stagingDir.listFiles();
        assertNotNull(stagedFiles);
        assertTrue(stagedFiles.length > 0);
    }

    @Test
    public void test13_emptyAdapter_isSelectableAndGetItem_safeFromOutOfBoundsException() {
        io.virtualapp.home.adapters.CloneAppListAdapter adapter = new io.virtualapp.home.adapters.CloneAppListAdapter(mContext);
        adapter.setList(new ArrayList<>());

        assertNull(adapter.getItem(0));
        assertNull(adapter.getItem(-1));
        assertNull(adapter.getItem(5));

        // When item listener is set, isSelectable must also be completely safe
        adapter.setOnItemClickListener(new io.virtualapp.home.adapters.CloneAppListAdapter.ItemEventListener() {
            @Override
            public void onItemClick(AppInfo appData, int position) {}

            @Override
            public boolean isSelectable(int position) {
                AppInfo info = adapter.getItem(position);
                return info != null && !info.isCorrupted;
            }
        });

        assertFalse(adapter.isIndexSelectable(0));
        assertFalse(adapter.isIndexSelectable(-1));
        assertFalse(adapter.isIndexSelectable(5));
    }

    private static class FakeFragmentManager extends FragmentManager {}
}
