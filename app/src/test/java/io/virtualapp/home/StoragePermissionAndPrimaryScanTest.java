package io.virtualapp.home;

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import androidx.documentfile.provider.DocumentFile;
import androidx.fragment.app.FragmentActivity;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowEnvironment;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import io.virtualapp.R;
import io.virtualapp.home.models.AppInfo;
import io.virtualapp.home.storage.StoragePermissionManager;
import io.virtualapp.home.storage.StorageScanManager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class StoragePermissionAndPrimaryScanTest {

    @Rule
    public TemporaryFolder mTempFolder = new TemporaryFolder();

    private Application mApp;

    @Before
    public void setUp() {
        mApp = RuntimeEnvironment.getApplication();
        StorageScanManager.clearCustomDirectory(mApp);
        StoragePermissionManager.setExternalStorageManagerOverrideForTesting(null);
        ShadowEnvironment.reset();
    }

    @After
    public void tearDown() {
        StoragePermissionManager.setExternalStorageManagerOverrideForTesting(null);
        ShadowEnvironment.reset();
    }

    private File createDummyApk(File dir, String name, String bytes) throws IOException {
        if (!dir.exists()) {
            assertTrue(dir.mkdirs());
        }
        File file = new File(dir, name);
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(bytes.getBytes());
        }
        return file;
    }

    private void drainAsyncTasks() {
        for (int i = 0; i < 10; i++) {
            try {
                Thread.sleep(25);
            } catch (InterruptedException ignored) {
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    @Test
    @Config(sdk = 34)
    public void manifest_android13Plus_declaresManageExternalStorageAndExcludesLegacyAndMediaPermissions() throws Exception {
        PackageInfo info = mApp.getPackageManager().getPackageInfo(
                mApp.getPackageName(), PackageManager.GET_PERMISSIONS);
        assertNotNull(info.requestedPermissions);
        List<String> perms = Arrays.asList(info.requestedPermissions);

        assertTrue("Manifest must declare MANAGE_EXTERNAL_STORAGE",
                perms.contains(Manifest.permission.MANAGE_EXTERNAL_STORAGE));
        assertFalse("READ_EXTERNAL_STORAGE with maxSdkVersion=32 should not apply on API 34",
                perms.contains(Manifest.permission.READ_EXTERNAL_STORAGE));

        assertFalse("Manifest must not request READ_MEDIA_IMAGES",
                perms.contains("android.permission.READ_MEDIA_IMAGES"));
        assertFalse("Manifest must not request READ_MEDIA_VIDEO",
                perms.contains("android.permission.READ_MEDIA_VIDEO"));
        assertFalse("Manifest must not request READ_MEDIA_AUDIO",
                perms.contains("android.permission.READ_MEDIA_AUDIO"));
    }

    @Test
    @Config(sdk = 29)
    public void manifest_android10_declaresReadExternalStorageAndRequestLegacyExternalStorage() throws Exception {
        PackageInfo info = mApp.getPackageManager().getPackageInfo(
                mApp.getPackageName(), PackageManager.GET_PERMISSIONS);
        assertNotNull(info.requestedPermissions);
        List<String> perms = Arrays.asList(info.requestedPermissions);

        assertTrue("Manifest must declare READ_EXTERNAL_STORAGE on Android 10",
                perms.contains(Manifest.permission.READ_EXTERNAL_STORAGE));
        assertTrue("Manifest must declare MANAGE_EXTERNAL_STORAGE",
                perms.contains(Manifest.permission.MANAGE_EXTERNAL_STORAGE));
    }

    @Test
    @Config(sdk = 28)
    public void android8To9_runtimeReadPermissionStateTransitions() {
        ShadowApplication shadowApp = Shadows.shadowOf(mApp);
        shadowApp.denyPermissions(Manifest.permission.READ_EXTERNAL_STORAGE);

        assertEquals(StoragePermissionManager.PermissionStatus.DENIED_READ_STORAGE,
                StoragePermissionManager.getPermissionStatus(mApp));
        assertFalse(StoragePermissionManager.hasPrimaryStoragePermission(mApp));

        shadowApp.grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE);
        assertEquals(StoragePermissionManager.PermissionStatus.GRANTED,
                StoragePermissionManager.getPermissionStatus(mApp));
        assertTrue(StoragePermissionManager.hasPrimaryStoragePermission(mApp));
    }

    @Test
    @Config(sdk = 29)
    public void android10_legacyStorageBehaviorAndScopedRestriction() {
        ShadowApplication shadowApp = Shadows.shadowOf(mApp);
        shadowApp.denyPermissions(Manifest.permission.READ_EXTERNAL_STORAGE);
        assertEquals(StoragePermissionManager.PermissionStatus.DENIED_READ_STORAGE,
                StoragePermissionManager.getPermissionStatus(mApp));

        shadowApp.grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE);
        ShadowEnvironment.setIsExternalStorageLegacy(true);
        assertEquals(StoragePermissionManager.PermissionStatus.GRANTED,
                StoragePermissionManager.getPermissionStatus(mApp));
        assertTrue(StoragePermissionManager.hasPrimaryStoragePermission(mApp));

        ShadowEnvironment.setIsExternalStorageLegacy(false);
        assertEquals(StoragePermissionManager.PermissionStatus.RESTRICTED_SCOPED_ANDROID_10,
                StoragePermissionManager.getPermissionStatus(mApp));
        assertFalse(StoragePermissionManager.hasPrimaryStoragePermission(mApp));
    }

    @Test
    @Config(sdk = 34)
    public void android11Plus_allFilesAccessDetectionAndRevocation() {
        // Default state without test override queries Environment.isExternalStorageManager()
        StoragePermissionManager.setExternalStorageManagerOverrideForTesting(null);
        assertEquals(StoragePermissionManager.PermissionStatus.DENIED_MANAGE_EXTERNAL_STORAGE,
                StoragePermissionManager.getPermissionStatus(mApp));
        assertFalse(StoragePermissionManager.hasPrimaryStoragePermission(mApp));

        StoragePermissionManager.setExternalStorageManagerOverrideForTesting(true);
        assertEquals(StoragePermissionManager.PermissionStatus.GRANTED,
                StoragePermissionManager.getPermissionStatus(mApp));
        assertTrue(StoragePermissionManager.hasPrimaryStoragePermission(mApp));

        // Revoked later
        StoragePermissionManager.setExternalStorageManagerOverrideForTesting(false);
        assertEquals(StoragePermissionManager.PermissionStatus.DENIED_MANAGE_EXTERNAL_STORAGE,
                StoragePermissionManager.getPermissionStatus(mApp));
        assertFalse(StoragePermissionManager.hasPrimaryStoragePermission(mApp));
    }

    @Test
    @Config(sdk = 35)
    public void android15Plus_settingsLaunchAndFallbackBehavior() {
        try (ActivityController<FragmentActivity> controller = Robolectric.buildActivity(FragmentActivity.class)) {
            FragmentActivity activity = controller.setup().get();

            StoragePermissionManager.SettingsLaunchResult result =
                    StoragePermissionManager.openAllFilesAccessSettings(activity);
            assertEquals(StoragePermissionManager.SettingsLaunchResult.LAUNCHED_APP_SETTINGS, result);

            ShadowActivity shadowActivity = Shadows.shadowOf(activity);
            Intent started = shadowActivity.getNextStartedActivity();
            assertNotNull(started);
            assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, started.getAction());
            assertEquals(Uri.parse("package:" + activity.getPackageName()), started.getData());
        }

        // Simulate device where per-app All files access settings throws ActivityNotFoundException -> fallback
        AtomicInteger callCount = new AtomicInteger(0);
        Intent[] capturedIntents = new Intent[2];
        Context fallbackCtx = new ContextWrapper(mApp) {
            @Override
            public void startActivity(Intent intent) {
                int idx = callCount.getAndIncrement();
                capturedIntents[idx] = intent;
                if (idx == 0) {
                    throw new ActivityNotFoundException("No app-specific all files settings");
                }
            }
        };

        StoragePermissionManager.SettingsLaunchResult fallbackResult =
                StoragePermissionManager.openAllFilesAccessSettings(fallbackCtx);
        assertEquals(StoragePermissionManager.SettingsLaunchResult.LAUNCHED_FALLBACK_SETTINGS, fallbackResult);
        assertEquals(2, callCount.get());
        assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, capturedIntents[0].getAction());
        assertEquals(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION, capturedIntents[1].getAction());

        // Simulate device where both fail
        Context failingCtx = new ContextWrapper(mApp) {
            @Override
            public void startActivity(Intent intent) {
                throw new ActivityNotFoundException("Unavailable");
            }
        };
        assertEquals(StoragePermissionManager.SettingsLaunchResult.FAILED,
                StoragePermissionManager.openAllFilesAccessSettings(failingCtx));
    }

    @Test
    @Config(sdk = 34)
    public void primaryRootVerification_acceptsPrimaryAndRejectsSecondaryVolumes() {
        assertTrue(StorageScanManager.isPrimarySharedStorageRoot(new File("/storage/emulated/0")));
        assertTrue(StorageScanManager.isPrimarySharedStorageRoot(StorageScanManager.getPrimarySharedStorageRoot()));

        assertFalse(StorageScanManager.isPrimarySharedStorageRoot(new File("/storage/1234-5678")));
        assertFalse(StorageScanManager.isPrimarySharedStorageRoot(new File("/mnt/media_rw/usb_drive")));
        assertFalse(StorageScanManager.isPrimarySharedStorageRoot(new File("/data/local/tmp")));
        assertFalse(StorageScanManager.isPrimarySharedStorageRoot(null));

        StoragePermissionManager.setExternalStorageManagerOverrideForTesting(true);
        StorageScanManager.ScanResult rejected = StorageScanManager.scanPrimaryStorage(
                mApp, new File("/storage/1234-5678"), null, StorageScanManager.DEFAULT_MAX_DEPTH);
        assertTrue(rejected.apps.isEmpty());
        assertNotNull(rejected.errorMessage);
        assertTrue(rejected.errorMessage.contains("primary shared storage"));
    }

    @Test
    @Config(sdk = 34)
    public void scanPrimaryStorage_discoversDefaultSubdirsWhenGrantedAndBlocksWhenDenied() throws Exception {
        File primaryRoot = StorageScanManager.getPrimarySharedStorageRoot();
        File downloadDir = new File(primaryRoot, "Download");
        File downloadsDir = new File(primaryRoot, "Downloads");
        File docsDir = new File(primaryRoot, "Documents");
        File apkDir = new File(primaryRoot, "apk");
        File apksDir = new File(primaryRoot, "apks");
        File androidDataDir = new File(primaryRoot, "Android/data/com.secret");
        File androidObbDir = new File(primaryRoot, "Android/obb/com.game");

        createDummyApk(primaryRoot, "root_level.apk", "PK\003\004root");
        createDummyApk(downloadDir, "from_download.apk", "PK\003\004dl");
        createDummyApk(downloadsDir, "from_downloads.apk", "PK\003\004dls");
        createDummyApk(docsDir, "from_docs.apk", "PK\003\004docs");
        createDummyApk(apkDir, "from_apk.apk", "PK\003\004apk");
        createDummyApk(apksDir, "from_apks.apk", "PK\003\004apks");
        createDummyApk(androidDataDir, "excluded_data.apk", "PK\003\004data");
        createDummyApk(androidObbDir, "excluded_obb.apk", "PK\003\004obb");

        // Denied -> must report permission missing and NOT discover APKs
        StoragePermissionManager.setExternalStorageManagerOverrideForTesting(false);
        StorageScanManager.ScanResult deniedResult = StorageScanManager.scanPrimaryStorage(
                mApp, primaryRoot, null, StorageScanManager.DEFAULT_MAX_DEPTH);
        assertFalse(deniedResult.permissionGranted);
        assertEquals(StoragePermissionManager.PermissionStatus.DENIED_MANAGE_EXTERNAL_STORAGE,
                deniedResult.permissionStatus);
        assertTrue(deniedResult.apps.isEmpty());

        // Granted -> discovers all 6 primary locations, skips Android/data and Android/obb
        StoragePermissionManager.setExternalStorageManagerOverrideForTesting(true);
        StorageScanManager.ScanResult grantedResult = StorageScanManager.scanPrimaryStorage(
                mApp, primaryRoot, null, StorageScanManager.DEFAULT_MAX_DEPTH);
        assertTrue(grantedResult.permissionGranted);
        assertEquals(StoragePermissionManager.PermissionStatus.GRANTED, grantedResult.permissionStatus);
        assertFalse(grantedResult.usedCustomDirectory);
        assertEquals(6, grantedResult.apps.size());
        for (AppInfo app : grantedResult.apps) {
            assertFalse("Android/data must be excluded", app.path.contains("/Android/data/"));
            assertFalse("Android/obb must be excluded", app.path.contains("/Android/obb/"));
        }
    }

    @Test
    @Config(sdk = 34)
    public void scanDirectoryFile_preventsSymlinkAndCycleInfiniteLoops() throws Exception {
        File root = mTempFolder.newFolder("symlink_test");
        File subDir = new File(root, "real_folder");
        assertTrue(subDir.mkdirs());
        createDummyApk(subDir, "inside.apk", "PK\003\004inside");

        // Create symlink pointing back to parent root (filesystem cycle!)
        Path cycleLink = new File(subDir, "cycle_to_root").toPath();
        Files.createSymbolicLink(cycleLink, root.toPath());

        // Create symlinked APK that should not be followed
        File externalApk = createDummyApk(mTempFolder.newFolder("outside"), "symlinked.apk", "PK\003\004outside");
        Files.createSymbolicLink(new File(root, "link.apk").toPath(), externalApk.toPath());

        Map<String, AppInfo> results = new LinkedHashMap<>();
        Set<String> seenPaths = new HashSet<>();
        StorageScanManager.scanDirectoryFile(mApp, root, 0, 10, results, seenPaths);

        assertEquals(1, seenPaths.size());
        assertTrue(seenPaths.iterator().next().endsWith("inside.apk"));
    }

    @Test
    @Config(sdk = 34)
    public void customSafDirectoryScan_worksWithoutAllFilesPermission() throws Exception {
        StoragePermissionManager.setExternalStorageManagerOverrideForTesting(false);

        File safFolder = mTempFolder.newFolder("saf_folder");
        createDummyApk(safFolder, "saf_app.apk", "PK\003\004saf");
        DocumentFile docTree = DocumentFile.fromFile(safFolder);

        StorageScanManager.ScanResult result = StorageScanManager.scanPrimaryStorage(
                mApp, null, docTree.getUri(), StorageScanManager.DEFAULT_MAX_DEPTH);
        assertFalse(result.permissionGranted);
        assertTrue(result.usedCustomDirectory);
        assertFalse(result.customDirectoryRevoked);
        assertEquals(1, result.apps.size());
        assertNull(result.errorMessage);
    }

    @Test
    @Config(sdk = 34)
    public void listAppFragment_permissionPromptAndSettingsReturnAutoRefreshAndRevocation() throws Exception {
        StoragePermissionManager.setExternalStorageManagerOverrideForTesting(false);
        File primaryRoot = StorageScanManager.getPrimarySharedStorageRoot();
        createDummyApk(new File(primaryRoot, "Download"), "discovered_after_grant.apk", "PK\003\004ok");

        try (ActivityController<ListAppActivity> controller = Robolectric.buildActivity(ListAppActivity.class)) {
            ListAppActivity activity = controller.setup().get();
            ShadowActivity shadowActivity = Shadows.shadowOf(activity);

            // Opening ListAppActivity must NOT automatically open Settings before user interaction
            assertNull("Must not auto-open Settings on launch", shadowActivity.getNextStartedActivity());

            ListAppFragment storageFragment = ListAppFragment.newInstance(primaryRoot);
            activity.getSupportFragmentManager()
                    .beginTransaction()
                    .add(android.R.id.content, storageFragment, "storage_tab_test")
                    .commitNow();
            drainAsyncTasks();

            View rootView = storageFragment.getView();
            assertNotNull(rootView);
            View permissionContainer = rootView.findViewById(R.id.storage_permission_container);
            View emptyContainer = rootView.findViewById(R.id.select_app_empty_container);
            TextView permTitle = rootView.findViewById(R.id.storage_permission_title);
            TextView permDesc = rootView.findViewById(R.id.storage_permission_desc);
            Button grantBtn = rootView.findViewById(R.id.storage_grant_permission_btn);
            Button refreshBtn = rootView.findViewById(R.id.storage_refresh_btn);
            Button browseBtn = rootView.findViewById(R.id.storage_browse_btn);

            assertEquals(View.VISIBLE, permissionContainer.getVisibility());
            assertEquals(View.GONE, emptyContainer.getVisibility());
            assertEquals("Storage permission required", permTitle.getText().toString());
            assertEquals("Allow access to all files to automatically discover APK files in your internal shared storage.",
                    permDesc.getText().toString());
            assertEquals("Grant Storage Access", grantBtn.getText().toString());
            assertTrue(refreshBtn.isEnabled());
            assertTrue(browseBtn.isEnabled());

            // Click "Grant Storage Access" -> opens app-specific All files access Settings
            grantBtn.performClick();
            Intent settingsIntent = shadowActivity.getNextStartedActivity();
            assertNotNull(settingsIntent);
            assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, settingsIntent.getAction());

            // User returns from Settings WITHOUT granting permission -> no Settings loop, prompt remains
            controller.pause().resume();
            drainAsyncTasks();
            assertNull("Must not re-open Settings automatically on resume", shadowActivity.getNextStartedActivity());
            assertEquals(View.VISIBLE, permissionContainer.getVisibility());
            assertEquals(View.GONE, emptyContainer.getVisibility());

            // User opens Settings again and GRANTS permission, then returns -> auto-scans & finds APK
            grantBtn.performClick();
            assertNotNull(shadowActivity.getNextStartedActivity());
            StoragePermissionManager.setExternalStorageManagerOverrideForTesting(true);
            controller.pause().resume();
            drainAsyncTasks();

            assertEquals(View.GONE, permissionContainer.getVisibility());
            assertEquals(View.GONE, emptyContainer.getVisibility());
            View recyclerView = rootView.findViewById(R.id.select_app_recycler_view);
            assertEquals(View.VISIBLE, recyclerView.getVisibility());

            // Permission REVOKED later -> onResume clears stale list & restores permission prompt
            StoragePermissionManager.setExternalStorageManagerOverrideForTesting(false);
            controller.pause().resume();
            drainAsyncTasks();

            assertEquals(View.VISIBLE, permissionContainer.getVisibility());
            assertEquals(View.GONE, recyclerView.getVisibility());
            assertEquals(View.GONE, emptyContainer.getVisibility());
        }
    }

    @Test
    @Config(sdk = 34)
    public void listAppFragment_emptyDirectoryWithPermissionGrantedShowsEmptyStateNotPermissionError() throws Exception {
        StoragePermissionManager.setExternalStorageManagerOverrideForTesting(true);
        File primaryRoot = StorageScanManager.getPrimarySharedStorageRoot();
        // Ensure clean empty primary root
        if (primaryRoot.exists()) {
            deleteRecursively(primaryRoot);
        }
        assertTrue(primaryRoot.mkdirs());

        try (ActivityController<ListAppActivity> controller = Robolectric.buildActivity(ListAppActivity.class)) {
            ListAppActivity activity = controller.setup().get();
            ListAppFragment storageFragment = ListAppFragment.newInstance(primaryRoot);
            activity.getSupportFragmentManager()
                    .beginTransaction()
                    .add(android.R.id.content, storageFragment, "storage_empty_test")
                    .commitNow();
            drainAsyncTasks();

            View rootView = storageFragment.getView();
            assertNotNull(rootView);
            View permissionContainer = rootView.findViewById(R.id.storage_permission_container);
            View emptyContainer = rootView.findViewById(R.id.select_app_empty_container);
            TextView emptyText = rootView.findViewById(R.id.select_app_empty_text);

            assertEquals(View.GONE, permissionContainer.getVisibility());
            assertEquals(View.VISIBLE, emptyContainer.getVisibility());
            assertEquals("No APK files found", emptyText.getText().toString());
        }
    }

    @Test
    @Config(sdk = 28)
    public void listAppFragment_android8RuntimePermissionResultTriggersScan() throws Exception {
        ShadowApplication shadowApp = Shadows.shadowOf(mApp);
        shadowApp.denyPermissions(Manifest.permission.READ_EXTERNAL_STORAGE);

        File primaryRoot = StorageScanManager.getPrimarySharedStorageRoot();
        createDummyApk(new File(primaryRoot, "Download"), "legacy_app.apk", "PK\003\004legacy");

        try (ActivityController<ListAppActivity> controller = Robolectric.buildActivity(ListAppActivity.class)) {
            ListAppActivity activity = controller.setup().get();
            ListAppFragment storageFragment = ListAppFragment.newInstance(primaryRoot);
            activity.getSupportFragmentManager()
                    .beginTransaction()
                    .add(android.R.id.content, storageFragment, "storage_legacy_test")
                    .commitNow();
            drainAsyncTasks();

            View rootView = storageFragment.getView();
            assertNotNull(rootView);
            View permissionContainer = rootView.findViewById(R.id.storage_permission_container);
            View recyclerView = rootView.findViewById(R.id.select_app_recycler_view);
            assertEquals(View.VISIBLE, permissionContainer.getVisibility());
            assertEquals(View.GONE, recyclerView.getVisibility());

            // Simulate user granting runtime READ_EXTERNAL_STORAGE permission
            shadowApp.grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE);
            storageFragment.onRequestPermissionsResult(
                    StoragePermissionManager.REQUEST_CODE_READ_EXTERNAL_STORAGE,
                    new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                    new int[]{PackageManager.PERMISSION_GRANTED});
            drainAsyncTasks();

            assertEquals(View.GONE, permissionContainer.getVisibility());
            assertEquals(View.VISIBLE, recyclerView.getVisibility());
        }
    }

    @Test
    @Config(sdk = 34)
    public void scanPrimaryStorage_handlesMissingAndInaccessibleDirectoriesGracefully() throws Exception {
        StoragePermissionManager.setExternalStorageManagerOverrideForTesting(true);
        File primaryRoot = StorageScanManager.getPrimarySharedStorageRoot();
        if (primaryRoot.exists()) {
            deleteRecursively(primaryRoot);
        }

        // Primary root does not exist yet -> returns cleanly with empty list and no crash
        StorageScanManager.ScanResult missingResult = StorageScanManager.scanPrimaryStorage(
                mApp, primaryRoot, null, StorageScanManager.DEFAULT_MAX_DEPTH);
        assertTrue(missingResult.permissionGranted);
        assertTrue(missingResult.apps.isEmpty());
        assertNull(missingResult.errorMessage);

        // Passing a file instead of readable directory to scanDirectoryFile exits safely
        File notADir = mTempFolder.newFile("not_a_dir.txt");
        Map<String, AppInfo> results = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        java.util.List<String> inaccessible = new java.util.ArrayList<>();
        StorageScanManager.scanDirectoryFile(mApp, notADir, 0, 4, results, seen, new HashSet<>(), inaccessible);
        assertTrue(results.isEmpty());
    }

    private void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        file.delete();
    }
}
