package io.virtualapp.home.storage;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.virtualapp.R;
import io.virtualapp.home.models.AppInfo;

/**
 * StorageScanManager handles APK discovery across default primary shared storage paths
 * and custom directories selected via Android Storage Access Framework (SAF).
 * Compliant with Android 8 through Android 16 scoped storage.
 */
public class StorageScanManager {

    private static final String TAG = "StorageScanManager";
    public static final int DEFAULT_MAX_DEPTH = 4;
    public static final String PRIMARY_SHARED_STORAGE_PATH = "/storage/emulated/0";

    private static final String PREF_NAME = "storage_scan_prefs";
    private static final String KEY_CUSTOM_TREE_URI = "custom_storage_tree_uri";
    private static final String KEY_CUSTOM_TREE_NAME = "custom_storage_tree_name";

    private static final Collator COLLATOR = Collator.getInstance(Locale.CHINA);

    private static final List<String> DEFAULT_SUBPATHS = Arrays.asList(
            "Download",
            "Downloads",
            "Documents",
            "apk",
            "apks"
    );

    /**
     * Structured outcome of an APK storage scan, distinguishing permission denials,
     * empty directories, revoked SAF permissions, and partial scan warnings.
     */
    public static final class ScanResult {
        @NonNull
        public final List<AppInfo> apps;
        @NonNull
        public final StoragePermissionManager.PermissionStatus permissionStatus;
        public final boolean permissionGranted;
        public final boolean usedCustomDirectory;
        public final boolean customDirectoryRevoked;
        @NonNull
        public final List<String> scannedDirectories;
        @NonNull
        public final List<String> inaccessibleDirectories;
        @Nullable
        public final String errorMessage;

        public ScanResult(
                @Nullable List<AppInfo> apps,
                @NonNull StoragePermissionManager.PermissionStatus permissionStatus,
                boolean permissionGranted,
                boolean usedCustomDirectory,
                boolean customDirectoryRevoked,
                @Nullable List<String> scannedDirectories,
                @Nullable List<String> inaccessibleDirectories,
                @Nullable String errorMessage) {
            this.apps = apps != null ? Collections.unmodifiableList(new ArrayList<>(apps)) : Collections.emptyList();
            this.permissionStatus = permissionStatus;
            this.permissionGranted = permissionGranted;
            this.usedCustomDirectory = usedCustomDirectory;
            this.customDirectoryRevoked = customDirectoryRevoked;
            this.scannedDirectories = scannedDirectories != null
                    ? Collections.unmodifiableList(new ArrayList<>(scannedDirectories))
                    : Collections.emptyList();
            this.inaccessibleDirectories = inaccessibleDirectories != null
                    ? Collections.unmodifiableList(new ArrayList<>(inaccessibleDirectories))
                    : Collections.emptyList();
            this.errorMessage = errorMessage;
        }
    }

    /**
     * Returns the primary shared storage root directory (/storage/emulated/0 or Environment primary external root).
     */
    @NonNull
    public static File getPrimarySharedStorageRoot() {
        File envRoot = null;
        try {
            envRoot = Environment.getExternalStorageDirectory();
        } catch (Throwable ignored) {
        }
        File defaultRoot = new File(PRIMARY_SHARED_STORAGE_PATH);
        if (envRoot != null) {
            if (PRIMARY_SHARED_STORAGE_PATH.equals(envRoot.getAbsolutePath()) || envRoot.exists()) {
                return envRoot;
            }
        }
        return defaultRoot;
    }

    /**
     * Verifies that the supplied directory represents the primary shared storage root rather
     * than a secondary/removable storage volume or arbitrary directory.
     */
    public static boolean isPrimarySharedStorageRoot(@Nullable File dir) {
        if (dir == null) {
            return false;
        }
        String absPath = normalizePath(dir.getAbsolutePath());
        String canonPath = normalizePath(getCanonicalOrAbsolutePath(dir));

        if (PRIMARY_SHARED_STORAGE_PATH.equals(absPath) || PRIMARY_SHARED_STORAGE_PATH.equals(canonPath)) {
            return true;
        }
        File defaultRoot = new File(PRIMARY_SHARED_STORAGE_PATH);
        String defaultCanon = normalizePath(getCanonicalOrAbsolutePath(defaultRoot));
        if (defaultCanon.equals(canonPath)) {
            return true;
        }

        File envRoot = null;
        try {
            envRoot = Environment.getExternalStorageDirectory();
        } catch (Throwable ignored) {
        }
        if (envRoot != null) {
            String envAbs = normalizePath(envRoot.getAbsolutePath());
            String envCanon = normalizePath(getCanonicalOrAbsolutePath(envRoot));
            if (envAbs.equals(absPath) || envCanon.equals(canonPath)) {
                return true;
            }
        }

        // /sdcard is only primary root when it points to the primary emulated root
        if ("/sdcard".equals(absPath) && canonPath.startsWith("/storage/emulated/")) {
            return true;
        }
        return false;
    }

    /**
     * Retrieves the persisted custom directory tree URI, or null if not set or invalid.
     */
    public static Uri getCustomDirectoryUri(Context context) {
        if (context == null) return null;
        SharedPreferences sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        String uriStr = sp.getString(KEY_CUSTOM_TREE_URI, null);
        if (uriStr == null || uriStr.trim().isEmpty()) {
            return null;
        }
        try {
            Uri uri = Uri.parse(uriStr);
            if (isUriPermissionValid(context, uri)) {
                return uri;
            } else {
                Log.w(TAG, "Persisted URI permission revoked or invalid: " + uri);
                return null;
            }
        } catch (Throwable e) {
            Log.e(TAG, "Failed to parse persisted tree URI", e);
            return null;
        }
    }

    /**
     * Retrieves the raw persisted custom directory URI string even if permission was revoked.
     */
    public static boolean hasSavedCustomDirectory(Context context) {
        if (context == null) return false;
        SharedPreferences sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        String uriStr = sp.getString(KEY_CUSTOM_TREE_URI, null);
        return uriStr != null && !uriStr.trim().isEmpty();
    }

    /**
     * Retrieves the display name of the selected custom directory.
     */
    public static String getCustomDirectoryName(Context context) {
        if (context == null) return "";
        SharedPreferences sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        return sp.getString(KEY_CUSTOM_TREE_NAME, "");
    }

    /**
     * Persists the selected directory URI and its display name.
     */
    public static void setCustomDirectory(Context context, Uri uri, String displayName) {
        if (context == null) return;
        SharedPreferences sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        sp.edit()
                .putString(KEY_CUSTOM_TREE_URI, uri != null ? uri.toString() : null)
                .putString(KEY_CUSTOM_TREE_NAME, displayName != null ? displayName : "")
                .apply();
    }

    /**
     * Clears the custom directory selection.
     */
    public static void clearCustomDirectory(Context context) {
        if (context == null) return;
        SharedPreferences sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        sp.edit()
                .remove(KEY_CUSTOM_TREE_URI)
                .remove(KEY_CUSTOM_TREE_NAME)
                .apply();
    }

    /**
     * Persists read URI permission using takePersistableUriPermission().
     */
    public static void persistUriPermission(Context context, Uri uri, Intent data) {
        if (context == null || uri == null) return;
        try {
            int takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION;
            if (data != null && (data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
                takeFlags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            }
            context.getContentResolver().takePersistableUriPermission(uri, takeFlags);
        } catch (SecurityException se) {
            Log.w(TAG, "SecurityException while persisting URI permission: " + se.getMessage());
        } catch (Throwable t) {
            Log.w(TAG, "Failed to take persistable URI permission", t);
        }
    }

    /**
     * Checks if the persisted URI permission is still valid and readable.
     */
    public static boolean isUriPermissionValid(Context context, Uri uri) {
        if (context == null || uri == null) return false;
        try {
            if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
                File f = new File(uri.getPath());
                return f.exists() && f.isDirectory() && f.canRead();
            }
            List<UriPermission> permissions = context.getContentResolver().getPersistedUriPermissions();
            if (permissions != null) {
                boolean hasPersisted = false;
                for (UriPermission p : permissions) {
                    if (p != null && uri.equals(p.getUri()) && p.isReadPermission()) {
                        hasPersisted = true;
                        break;
                    }
                }
                if (!hasPersisted) {
                    DocumentFile doc = DocumentFile.fromTreeUri(context, uri);
                    return doc != null && doc.exists() && doc.canRead();
                }
            }
            DocumentFile doc = DocumentFile.fromTreeUri(context, uri);
            return doc != null && doc.exists() && doc.canRead();
        } catch (SecurityException se) {
            Log.w(TAG, "URI permission revoked: " + se.getMessage());
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Resolves human-readable directory name from a tree URI.
     */
    public static String resolveDirectoryDisplayName(Context context, Uri treeUri) {
        if (context == null || treeUri == null) return "Folder";
        try {
            DocumentFile doc = "file".equalsIgnoreCase(treeUri.getScheme()) && treeUri.getPath() != null
                    ? DocumentFile.fromFile(new File(treeUri.getPath()))
                    : DocumentFile.fromTreeUri(context, treeUri);
            if (doc != null && doc.getName() != null && !doc.getName().isEmpty()) {
                return doc.getName();
            }
        } catch (Throwable ignored) {
        }
        String path = treeUri.getPath();
        if (path != null) {
            int idx = path.lastIndexOf(':');
            if (idx != -1 && idx < path.length() - 1) {
                return path.substring(idx + 1);
            }
            idx = path.lastIndexOf('/');
            if (idx != -1 && idx < path.length() - 1) {
                return path.substring(idx + 1);
            }
        }
        return "Custom Folder";
    }

    /**
     * Performs a permission-aware scan of either a user-selected SAF directory or the primary
     * shared storage directories, returning rich status metadata.
     */
    @NonNull
    public static ScanResult scanPrimaryStorage(
            @Nullable Context context,
            @Nullable File rootDir,
            @Nullable Uri customTreeUri,
            int maxDepth) {
        StoragePermissionManager.PermissionStatus permStatus = StoragePermissionManager.getPermissionStatus(context);
        boolean permGranted = permStatus == StoragePermissionManager.PermissionStatus.GRANTED;

        Map<String, AppInfo> results = new LinkedHashMap<>();
        Set<String> seenPathsOrUris = new HashSet<>();
        Set<String> visitedDirs = new HashSet<>();
        List<String> scannedDirs = new ArrayList<>();
        List<String> inaccessibleDirs = new ArrayList<>();

        if (customTreeUri != null) {
            if (!isUriPermissionValid(context, customTreeUri)) {
                String msg = context != null
                        ? context.getString(R.string.permission_revoked)
                        : "Storage permission was revoked. Please select a folder using 'Browse Folder'.";
                return new ScanResult(
                        Collections.emptyList(),
                        permStatus,
                        permGranted,
                        true,
                        true,
                        scannedDirs,
                        inaccessibleDirs,
                        msg
                );
            }
            try {
                scanDocumentTree(context, customTreeUri, maxDepth, results, seenPathsOrUris, inaccessibleDirs);
                scannedDirs.add(customTreeUri.toString());
            } catch (SecurityException se) {
                Log.w(TAG, "Revoked permission scanning custom tree: " + se.getMessage());
                String msg = context != null
                        ? context.getString(R.string.permission_revoked)
                        : "Storage permission was revoked.";
                return new ScanResult(
                        Collections.emptyList(),
                        permStatus,
                        permGranted,
                        true,
                        true,
                        scannedDirs,
                        inaccessibleDirs,
                        msg
                );
            } catch (Throwable t) {
                Log.e(TAG, "Error scanning custom tree URI", t);
                return new ScanResult(
                        Collections.emptyList(),
                        permStatus,
                        permGranted,
                        true,
                        false,
                        scannedDirs,
                        inaccessibleDirs,
                        t.getMessage()
                );
            }

            List<AppInfo> customApps = sortAppList(results);
            String warning = null;
            if (!inaccessibleDirs.isEmpty() && customApps.isEmpty()) {
                warning = "Selected folder contains unreadable subdirectories.";
            }
            return new ScanResult(
                    customApps,
                    permStatus,
                    permGranted,
                    true,
                    false,
                    scannedDirs,
                    inaccessibleDirs,
                    warning
            );
        }

        if (!permGranted) {
            String msg = context != null
                    ? context.getString(R.string.storage_permission_required_desc)
                    : "Allow access to all files to automatically discover APK files in your internal shared storage.";
            return new ScanResult(
                    Collections.emptyList(),
                    permStatus,
                    false,
                    false,
                    false,
                    scannedDirs,
                    inaccessibleDirs,
                    msg
            );
        }

        File targetRoot = rootDir != null ? rootDir : getPrimarySharedStorageRoot();
        if (!isPrimarySharedStorageRoot(targetRoot)) {
            Log.w(TAG, "Rejected non-primary shared storage root for automatic scan: " + targetRoot.getAbsolutePath());
            return new ScanResult(
                    Collections.emptyList(),
                    permStatus,
                    true,
                    false,
                    false,
                    scannedDirs,
                    inaccessibleDirs,
                    "Automatic scan only supports primary shared storage (" + PRIMARY_SHARED_STORAGE_PATH + ")."
            );
        }

        scanDefaultLocations(context, targetRoot, maxDepth, results, seenPathsOrUris, visitedDirs, scannedDirs, inaccessibleDirs);
        List<AppInfo> apps = sortAppList(results);

        String scanError = null;
        if (apps.isEmpty() && scannedDirs.isEmpty() && !inaccessibleDirs.isEmpty()) {
            scanError = "Primary shared storage directories could not be read.";
        }
        return new ScanResult(
                apps,
                permStatus,
                true,
                false,
                false,
                scannedDirs,
                inaccessibleDirs,
                scanError
        );
    }

    /**
     * Scans storage for APK files.
     * If customTreeUri is provided and accessible, scans the tree.
     * Otherwise scans the specified/default storage locations.
     */
    public static List<AppInfo> scanStorage(Context context, File rootDir, Uri customTreeUri, int maxDepth) {
        Map<String, AppInfo> results = new LinkedHashMap<>();
        Set<String> seenPathsOrUris = new HashSet<>();

        if (customTreeUri != null) {
            try {
                scanDocumentTree(context, customTreeUri, maxDepth, results, seenPathsOrUris);
            } catch (SecurityException se) {
                Log.w(TAG, "Revoked permission scanning custom tree: " + se.getMessage());
            } catch (Throwable t) {
                Log.e(TAG, "Error scanning custom tree URI", t);
            }
        }

        if (results.isEmpty()) {
            scanDefaultLocations(context, rootDir, maxDepth, results, seenPathsOrUris);
        }

        return sortAppList(results);
    }

    private static List<AppInfo> sortAppList(Map<String, AppInfo> results) {
        List<AppInfo> appList = new ArrayList<>(results.values());
        try {
            Collections.sort(appList, (o1, o2) -> {
                String n1 = o1.name != null ? o1.name.toString() : "";
                String n2 = o2.name != null ? o2.name.toString() : "";
                return COLLATOR.compare(n1, n2);
            });
        } catch (Throwable ignored) {
        }
        return appList;
    }

    /**
     * Scans the primary shared storage locations:
     * - /storage/emulated/0/Download/
     * - /storage/emulated/0/Downloads/
     * - /storage/emulated/0/Documents/
     * - /storage/emulated/0/apk/
     * - /storage/emulated/0/apks/
     * - /storage/emulated/0/
     */
    public static void scanDefaultLocations(Context context, File rootDir, int maxDepth, Map<String, AppInfo> results, Set<String> seenPaths) {
        scanDefaultLocations(context, rootDir, maxDepth, results, seenPaths, new HashSet<>(), null, null);
    }

    public static void scanDefaultLocations(
            Context context,
            File rootDir,
            int maxDepth,
            Map<String, AppInfo> results,
            Set<String> seenPaths,
            Set<String> visitedDirs,
            @Nullable List<String> scannedDirs,
            @Nullable List<String> inaccessibleDirs) {
        List<File> targetDirs = new ArrayList<>();
        File primaryStorage = rootDir != null ? rootDir : getPrimarySharedStorageRoot();
        String primaryCanon = normalizePath(getCanonicalOrAbsolutePath(primaryStorage));

        // 1. Specific subfolders first
        for (String sub : DEFAULT_SUBPATHS) {
            File subDir = new File(primaryStorage, sub);
            if (subDir.exists() && subDir.isDirectory() && !isSymbolicLink(subDir) && !targetDirs.contains(subDir)) {
                targetDirs.add(subDir);
            }
        }

        // 2. Standard public directories only when contained inside the target storage root
        try {
            File publicDownload = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (isChildOrSameDirectory(primaryCanon, publicDownload)
                    && publicDownload.exists()
                    && publicDownload.isDirectory()
                    && !isSymbolicLink(publicDownload)
                    && !targetDirs.contains(publicDownload)) {
                targetDirs.add(publicDownload);
            }
            File publicDocs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS);
            if (isChildOrSameDirectory(primaryCanon, publicDocs)
                    && publicDocs.exists()
                    && publicDocs.isDirectory()
                    && !isSymbolicLink(publicDocs)
                    && !targetDirs.contains(publicDocs)) {
                targetDirs.add(publicDocs);
            }
        } catch (Throwable ignored) {
        }

        // 3. Primary shared storage root itself
        if (primaryStorage.exists() && primaryStorage.isDirectory() && !isSymbolicLink(primaryStorage) && !targetDirs.contains(primaryStorage)) {
            targetDirs.add(primaryStorage);
        }

        for (File dir : targetDirs) {
            try {
                if (dir.canRead()) {
                    if (scannedDirs != null && !scannedDirs.contains(dir.getAbsolutePath())) {
                        scannedDirs.add(dir.getAbsolutePath());
                    }
                    scanDirectoryFile(context, dir, 0, maxDepth, results, seenPaths, visitedDirs, inaccessibleDirs);
                } else if (inaccessibleDirs != null) {
                    inaccessibleDirs.add(dir.getAbsolutePath());
                }
            } catch (Throwable t) {
                Log.w(TAG, "Cannot read directory: " + dir.getAbsolutePath(), t);
                if (inaccessibleDirs != null) {
                    inaccessibleDirs.add(dir.getAbsolutePath());
                }
            }
        }
    }

    /**
     * Recursively traverses a filesystem directory up to maxDepth.
     */
    public static void scanDirectoryFile(Context context, File dir, int depth, int maxDepth, Map<String, AppInfo> results, Set<String> seenPaths) {
        scanDirectoryFile(context, dir, depth, maxDepth, results, seenPaths, new HashSet<>(), null);
    }

    public static void scanDirectoryFile(
            Context context,
            File dir,
            int depth,
            int maxDepth,
            Map<String, AppInfo> results,
            Set<String> seenPaths,
            Set<String> visitedDirs,
            @Nullable List<String> inaccessibleDirs) {
        if (dir == null || !dir.exists() || !dir.isDirectory() || depth > maxDepth) {
            return;
        }
        if (isSymbolicLink(dir) || isExcludedAndroidDirectory(dir)) {
            return;
        }
        String canonicalDir = getCanonicalOrAbsolutePath(dir);
        if (visitedDirs != null && !visitedDirs.add(canonicalDir)) {
            return;
        }
        if (!dir.canRead()) {
            if (inaccessibleDirs != null) {
                inaccessibleDirs.add(dir.getAbsolutePath());
            }
            return;
        }
        File[] files = null;
        try {
            files = dir.listFiles();
        } catch (Throwable ignored) {
        }
        if (files == null) {
            if (inaccessibleDirs != null) {
                inaccessibleDirs.add(dir.getAbsolutePath());
            }
            return;
        }

        for (File f : files) {
            if (f == null || isSymbolicLink(f)) continue;
            if (f.isDirectory()) {
                String name = f.getName();
                if (!name.startsWith(".") && !isExcludedAndroidDirectory(f)) {
                    scanDirectoryFile(context, f, depth + 1, maxDepth, results, seenPaths, visitedDirs, inaccessibleDirs);
                }
            } else if (f.isFile() && f.getName().toLowerCase(Locale.US).endsWith(".apk")) {
                String path = f.getAbsolutePath();
                if (seenPaths.add(path)) {
                    AppInfo info = parseApkFile(context, f);
                    if (info != null) {
                        if (info.isSplit) {
                            // Skip split APKs so they are not treated as independent standalone apps
                            continue;
                        }
                        if (info.isCorrupted) {
                            results.put(path, info);
                        } else {
                            AppInfo existing = results.get(info.packageName);
                            if (existing == null || info.versionCode > existing.versionCode) {
                                results.put(info.packageName, info);
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Traverses a DocumentFile tree hierarchy recursively up to maxDepth.
     */
    public static void scanDocumentTree(Context context, Uri treeUri, int maxDepth, Map<String, AppInfo> results, Set<String> seenUris) {
        scanDocumentTree(context, treeUri, maxDepth, results, seenUris, null);
    }

    public static void scanDocumentTree(
            Context context,
            Uri treeUri,
            int maxDepth,
            Map<String, AppInfo> results,
            Set<String> seenUris,
            @Nullable List<String> inaccessibleDirs) {
        if (context == null || treeUri == null) return;
        DocumentFile root = null;
        try {
            if ("file".equalsIgnoreCase(treeUri.getScheme()) && treeUri.getPath() != null) {
                File rootFile = new File(treeUri.getPath());
                if (isSymbolicLink(rootFile)) {
                    return;
                }
                root = DocumentFile.fromFile(rootFile);
            } else {
                root = DocumentFile.fromTreeUri(context, treeUri);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Cannot resolve DocumentFile from tree URI: " + treeUri, t);
        }
        if (root == null || !root.exists() || !root.canRead()) {
            if (inaccessibleDirs != null) {
                inaccessibleDirs.add(treeUri.toString());
            }
            return;
        }
        Set<String> visitedUris = new HashSet<>();
        scanDocumentFile(context, root, 0, maxDepth, results, seenUris, visitedUris, inaccessibleDirs);
    }

    private static void scanDocumentFile(
            Context context,
            DocumentFile dir,
            int depth,
            int maxDepth,
            Map<String, AppInfo> results,
            Set<String> seenUris,
            Set<String> visitedUris,
            @Nullable List<String> inaccessibleDirs) {
        if (dir == null || !dir.isDirectory() || depth > maxDepth) {
            return;
        }
        Uri dirUri = dir.getUri();
        if (dirUri != null) {
            if ("file".equalsIgnoreCase(dirUri.getScheme()) && dirUri.getPath() != null) {
                File f = new File(dirUri.getPath());
                if (isSymbolicLink(f) || isExcludedAndroidDirectory(f)) {
                    return;
                }
                if (!visitedUris.add(getCanonicalOrAbsolutePath(f))) {
                    return;
                }
            } else if (!visitedUris.add(dirUri.toString())) {
                return;
            }
        }

        DocumentFile[] files = null;
        try {
            files = dir.listFiles();
        } catch (SecurityException se) {
            throw se;
        } catch (Throwable ignored) {
        }
        if (files == null) {
            if (inaccessibleDirs != null && dirUri != null) {
                inaccessibleDirs.add(dirUri.toString());
            }
            return;
        }

        for (DocumentFile f : files) {
            if (f == null) continue;
            Uri childUri = f.getUri();
            if (childUri != null && "file".equalsIgnoreCase(childUri.getScheme()) && childUri.getPath() != null) {
                if (isSymbolicLink(new File(childUri.getPath()))) {
                    continue;
                }
            }
            if (f.isDirectory()) {
                String name = f.getName();
                if (name != null && !name.startsWith(".") && !isRestrictedDocumentDirName(dir, name)) {
                    scanDocumentFile(context, f, depth + 1, maxDepth, results, seenUris, visitedUris, inaccessibleDirs);
                }
            } else if (f.isFile()) {
                String name = f.getName();
                if (name != null && name.toLowerCase(Locale.US).endsWith(".apk")) {
                    String uriStr = childUri.toString();
                    if (seenUris.add(uriStr)) {
                        AppInfo info = parseDocumentFileApk(context, f);
                        if (info != null) {
                            if (info.isSplit) {
                                continue;
                            }
                            if (info.isCorrupted) {
                                results.put(uriStr, info);
                            } else {
                                AppInfo existing = results.get(info.packageName);
                                if (existing == null || info.versionCode > existing.versionCode) {
                                    results.put(info.packageName, info);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Checks whether a File is a symbolic link so directory traversals never follow symlinks or cycles.
     */
    public static boolean isSymbolicLink(@Nullable File file) {
        if (file == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                if (Files.isSymbolicLink(file.toPath())) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            File canon;
            if (file.getParent() == null) {
                canon = file;
            } else {
                File canonDir = file.getParentFile().getCanonicalFile();
                canon = new File(canonDir, file.getName());
            }
            return !canon.getCanonicalFile().equals(canon.getAbsoluteFile());
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Excludes restricted Android app-private storage directories (Android, Android/data, Android/obb).
     */
    static boolean isExcludedAndroidDirectory(@Nullable File dir) {
        if (dir == null) {
            return false;
        }
        String name = dir.getName();
        if ("Android".equalsIgnoreCase(name)) {
            return true;
        }
        String pathLower = dir.getAbsolutePath().toLowerCase(Locale.US).replace('\\', '/');
        return pathLower.endsWith("/android/data")
                || pathLower.endsWith("/android/obb")
                || pathLower.contains("/android/data/")
                || pathLower.contains("/android/obb/");
    }

    private static boolean isRestrictedDocumentDirName(@Nullable DocumentFile parent, @NonNull String name) {
        if ("Android".equalsIgnoreCase(name)) {
            return true;
        }
        String parentName = parent != null ? parent.getName() : null;
        if ("Android".equalsIgnoreCase(parentName)
                && ("data".equalsIgnoreCase(name) || "obb".equalsIgnoreCase(name))) {
            return true;
        }
        return false;
    }

    private static boolean isChildOrSameDirectory(@NonNull String rootCanon, @Nullable File candidate) {
        if (candidate == null) {
            return false;
        }
        String candCanon = normalizePath(getCanonicalOrAbsolutePath(candidate));
        return candCanon.equals(rootCanon) || candCanon.startsWith(rootCanon + File.separator);
    }

    @NonNull
    private static String getCanonicalOrAbsolutePath(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (IOException e) {
            return file.getAbsolutePath();
        }
    }

    @NonNull
    private static String normalizePath(@NonNull String path) {
        if (path.length() > 1 && path.endsWith(File.separator)) {
            return path.substring(0, path.length() - 1);
        }
        return path;
    }

    /**
     * Validates and parses package metadata for an APK file on disk.
     */
    public static AppInfo parseApkFile(Context context, File file) {
        if (file == null) return null;
        String path = file.getAbsolutePath();
        String fileName = file.getName();

        if (!file.exists() || !file.canRead() || file.length() == 0) {
            AppInfo corrupt = new AppInfo();
            corrupt.path = path;
            corrupt.name = getBaseName(fileName);
            corrupt.packageName = "corrupt." + sanitize(fileName);
            corrupt.isCorrupted = true;
            corrupt.errorReason = "Unreadable or empty APK file";
            if (context != null) {
                try {
                    corrupt.icon = context.getPackageManager().getDefaultActivityIcon();
                } catch (Throwable ignored) {
                }
            }
            return corrupt;
        }

        PackageManager pm = context != null ? context.getPackageManager() : null;
        if (pm == null) return null;

        PackageInfo pkgInfo = null;
        try {
            pkgInfo = pm.getPackageArchiveInfo(path, PackageManager.GET_META_DATA | PackageManager.GET_ACTIVITIES | PackageManager.GET_SERVICES);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to parse package archive info for: " + path, t);
        }

        if (pkgInfo == null || pkgInfo.packageName == null) {
            AppInfo corrupt = new AppInfo();
            corrupt.path = path;
            corrupt.name = getBaseName(fileName);
            corrupt.packageName = "corrupt." + sanitize(fileName);
            corrupt.isCorrupted = true;
            corrupt.errorReason = "Corrupted or invalid APK manifest";
            try {
                corrupt.icon = pm.getDefaultActivityIcon();
            } catch (Throwable ignored) {
            }
            return corrupt;
        }

        if (isSplitApk(pkgInfo, fileName)) {
            AppInfo splitInfo = new AppInfo();
            splitInfo.isSplit = true;
            splitInfo.packageName = pkgInfo.packageName;
            return splitInfo;
        }

        AppInfo info = new AppInfo();
        info.packageName = pkgInfo.packageName;
        info.path = path;
        info.versionCode = pkgInfo.versionCode;
        info.versionName = pkgInfo.versionName;

        ApplicationInfo ai = pkgInfo.applicationInfo;
        if (ai != null) {
            ai.sourceDir = path;
            ai.publicSourceDir = path;
            try {
                info.name = ai.loadLabel(pm);
            } catch (Throwable ignored) {
            }
            try {
                info.icon = ai.loadIcon(pm);
            } catch (Throwable ignored) {
            }
        }
        if (info.name == null || info.name.length() == 0) {
            info.name = getBaseName(fileName);
        }
        if (info.icon == null) {
            try {
                info.icon = pm.getDefaultActivityIcon();
            } catch (Throwable ignored) {
            }
        }
        return info;
    }

    /**
     * Validates and parses package metadata for an APK accessed via SAF DocumentFile.
     */
    public static AppInfo parseDocumentFileApk(Context context, DocumentFile docFile) {
        if (docFile == null) return null;
        String fileName = docFile.getName() != null ? docFile.getName() : "app.apk";
        String uriStr = docFile.getUri().toString();

        if (!docFile.exists() || !docFile.canRead() || docFile.length() == 0) {
            AppInfo corrupt = new AppInfo();
            corrupt.path = uriStr;
            corrupt.uri = uriStr;
            corrupt.name = getBaseName(fileName);
            corrupt.packageName = "corrupt." + sanitize(fileName);
            corrupt.isCorrupted = true;
            corrupt.errorReason = "Unreadable or empty DocumentFile APK";
            if (context != null) {
                try {
                    corrupt.icon = context.getPackageManager().getDefaultActivityIcon();
                } catch (Throwable ignored) {
                }
            }
            return corrupt;
        }

        PackageManager pm = context != null ? context.getPackageManager() : null;
        if (pm == null) return null;

        File stagedApk = getOrStageScanApk(context, docFile);
        if (stagedApk == null || !stagedApk.exists() || stagedApk.length() == 0) {
            AppInfo corrupt = new AppInfo();
            corrupt.path = uriStr;
            corrupt.uri = uriStr;
            corrupt.name = getBaseName(fileName);
            corrupt.packageName = "corrupt." + sanitize(fileName);
            corrupt.isCorrupted = true;
            corrupt.errorReason = "Failed to stream APK data from storage provider";
            try {
                corrupt.icon = pm.getDefaultActivityIcon();
            } catch (Throwable ignored) {
            }
            return corrupt;
        }

        PackageInfo pkgInfo = null;
        try {
            pkgInfo = pm.getPackageArchiveInfo(stagedApk.getAbsolutePath(), PackageManager.GET_META_DATA | PackageManager.GET_ACTIVITIES | PackageManager.GET_SERVICES);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to parse staged APK: " + stagedApk.getAbsolutePath(), t);
        }

        if (pkgInfo == null || pkgInfo.packageName == null) {
            AppInfo corrupt = new AppInfo();
            corrupt.path = uriStr;
            corrupt.uri = uriStr;
            corrupt.stagedPath = stagedApk.getAbsolutePath();
            corrupt.name = getBaseName(fileName);
            corrupt.packageName = "corrupt." + sanitize(fileName);
            corrupt.isCorrupted = true;
            corrupt.errorReason = "Corrupted or invalid APK manifest";
            try {
                corrupt.icon = pm.getDefaultActivityIcon();
            } catch (Throwable ignored) {
            }
            return corrupt;
        }

        if (isSplitApk(pkgInfo, fileName)) {
            AppInfo splitInfo = new AppInfo();
            splitInfo.isSplit = true;
            splitInfo.packageName = pkgInfo.packageName;
            return splitInfo;
        }

        AppInfo info = new AppInfo();
        info.packageName = pkgInfo.packageName;
        info.path = uriStr;
        info.uri = uriStr;
        info.stagedPath = stagedApk.getAbsolutePath();
        info.versionCode = pkgInfo.versionCode;
        info.versionName = pkgInfo.versionName;

        ApplicationInfo ai = pkgInfo.applicationInfo;
        if (ai != null) {
            ai.sourceDir = stagedApk.getAbsolutePath();
            ai.publicSourceDir = stagedApk.getAbsolutePath();
            try {
                info.name = ai.loadLabel(pm);
            } catch (Throwable ignored) {
            }
            try {
                info.icon = ai.loadIcon(pm);
            } catch (Throwable ignored) {
            }
        }
        if (info.name == null || info.name.length() == 0) {
            info.name = getBaseName(fileName);
        }
        if (info.icon == null) {
            try {
                info.icon = pm.getDefaultActivityIcon();
            } catch (Throwable ignored) {
            }
        }
        return info;
    }

    /**
     * Checks if the APK is a feature or configuration split APK rather than a standalone base APK.
     */
    public static boolean isSplitApk(PackageInfo pkgInfo, String fileName) {
        if (fileName != null) {
            String lower = fileName.toLowerCase(Locale.US);
            if (lower.startsWith("split_") || lower.startsWith("config.") || lower.contains(".config.") || lower.endsWith(".split.apk")) {
                return true;
            }
        }
        if (pkgInfo != null) {
            try {
                java.lang.reflect.Field field = PackageInfo.class.getField("splitName");
                Object val = field.get(pkgInfo);
                if (val instanceof String && !((String) val).isEmpty()) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
            boolean noComponents = (pkgInfo.activities == null || pkgInfo.activities.length == 0)
                    && (pkgInfo.services == null || pkgInfo.services.length == 0);
            if (noComponents && pkgInfo.splitNames != null && pkgInfo.splitNames.length > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Stages a content URI to a temporary cache file for installation by VirtualCore.
     */
    public static File stageContentUri(Context context, Uri uri, String packageName) {
        if (context == null || uri == null) return null;
        try {
            File stagingDir = new File(context.getCacheDir(), "apk_install_staging");
            if (!stagingDir.exists()) {
                stagingDir.mkdirs();
            }
            String safePkg = sanitize(packageName != null && !packageName.isEmpty() ? packageName : "app");
            File targetFile = new File(stagingDir, safePkg + "_" + System.currentTimeMillis() + ".apk");

            InputStream in = null;
            if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
                in = new FileInputStream(new File(uri.getPath()));
            } else {
                in = context.getContentResolver().openInputStream(uri);
            }

            if (in == null) {
                return null;
            }

            try (InputStream is = in;
                 OutputStream out = new FileOutputStream(targetFile)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = is.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                out.flush();
            }

            if (targetFile.exists() && targetFile.length() > 0) {
                return targetFile;
            }
        } catch (Throwable t) {
            Log.e(TAG, "Failed to stage content URI: " + uri, t);
        }
        return null;
    }

    /**
     * Retrieves or creates a temporary cached APK file for metadata extraction during scanning.
     */
    private static File getOrStageScanApk(Context context, DocumentFile docFile) {
        if (context == null || docFile == null) return null;
        try {
            File cacheDir = new File(context.getCacheDir(), "apk_scan_cache");
            if (!cacheDir.exists()) {
                cacheDir.mkdirs();
            }
            String hash = String.valueOf(Math.abs(docFile.getUri().toString().hashCode()));
            String name = sanitize(docFile.getName() != null ? docFile.getName() : "cached.apk");
            File cachedFile = new File(cacheDir, hash + "_" + name);

            if (cachedFile.exists() && cachedFile.length() == docFile.length() && cachedFile.length() > 0) {
                return cachedFile;
            }

            InputStream in = null;
            Uri uri = docFile.getUri();
            if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
                in = new FileInputStream(new File(uri.getPath()));
            } else {
                in = context.getContentResolver().openInputStream(uri);
            }

            if (in == null) return null;

            try (InputStream is = in;
                 OutputStream out = new FileOutputStream(cachedFile)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = is.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                out.flush();
            }

            if (cachedFile.exists() && cachedFile.length() > 0) {
                return cachedFile;
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to cache DocumentFile APK: " + docFile.getUri(), t);
        }
        return null;
    }

    private static String getBaseName(String fileName) {
        if (fileName == null) return "";
        if (fileName.toLowerCase(Locale.US).endsWith(".apk") && fileName.length() > 4) {
            return fileName.substring(0, fileName.length() - 4);
        }
        return fileName;
    }

    private static String sanitize(String input) {
        if (input == null) return "app";
        return input.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}
