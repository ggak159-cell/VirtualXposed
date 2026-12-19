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

import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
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

import io.virtualapp.home.models.AppInfo;

/**
 * StorageScanManager handles APK discovery across default shared storage paths
 * and custom directories selected via Android Storage Access Framework (SAF).
 * Compliant with Android 8 through Android 16 scoped storage.
 */
public class StorageScanManager {

    private static final String TAG = "StorageScanManager";
    public static final int DEFAULT_MAX_DEPTH = 4;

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
                    // Tree URI may have document child permissions or direct grant
                    DocumentFile doc = DocumentFile.fromTreeUri(context, uri);
                    return doc != null && doc.canRead();
                }
            }
            DocumentFile doc = DocumentFile.fromTreeUri(context, uri);
            return doc != null && doc.canRead();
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
            DocumentFile doc = DocumentFile.fromTreeUri(context, treeUri);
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
     * Scans storage for APK files.
     * If customTreeUri is provided and accessible, scans the tree.
     * Otherwise scans the standard default storage locations.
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

        // If no custom tree was specified, or if custom tree produced no results, scan default locations
        if (results.isEmpty()) {
            scanDefaultLocations(context, rootDir, maxDepth, results, seenPathsOrUris);
        }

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
        List<File> targetDirs = new ArrayList<>();
        File primaryStorage = rootDir != null ? rootDir : new File("/storage/emulated/0");

        // 1. Specific subfolders first
        for (String sub : DEFAULT_SUBPATHS) {
            File subDir = new File(primaryStorage, sub);
            if (subDir.exists() && subDir.isDirectory() && !targetDirs.contains(subDir)) {
                targetDirs.add(subDir);
            }
        }

        // 2. Standard public directories
        try {
            File publicDownload = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (publicDownload != null && publicDownload.exists() && !targetDirs.contains(publicDownload)) {
                targetDirs.add(publicDownload);
            }
            File publicDocs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS);
            if (publicDocs != null && publicDocs.exists() && !targetDirs.contains(publicDocs)) {
                targetDirs.add(publicDocs);
            }
        } catch (Throwable ignored) {
        }

        // 3. Primary shared storage root itself
        if (primaryStorage.exists() && primaryStorage.isDirectory() && !targetDirs.contains(primaryStorage)) {
            targetDirs.add(primaryStorage);
        }

        for (File dir : targetDirs) {
            try {
                if (dir.canRead()) {
                    scanDirectoryFile(context, dir, 0, maxDepth, results, seenPaths);
                }
            } catch (Throwable t) {
                Log.w(TAG, "Cannot read directory: " + dir.getAbsolutePath(), t);
            }
        }
    }

    /**
     * Recursively traverses a filesystem directory up to maxDepth.
     */
    public static void scanDirectoryFile(Context context, File dir, int depth, int maxDepth, Map<String, AppInfo> results, Set<String> seenPaths) {
        if (dir == null || !dir.isDirectory() || depth > maxDepth) {
            return;
        }
        File[] files = null;
        try {
            files = dir.listFiles();
        } catch (Throwable ignored) {
        }
        if (files == null) {
            return;
        }

        for (File f : files) {
            if (f == null) continue;
            if (f.isDirectory()) {
                String name = f.getName();
                if (!name.startsWith(".") && !"Android".equalsIgnoreCase(name)) {
                    scanDirectoryFile(context, f, depth + 1, maxDepth, results, seenPaths);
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
        if (context == null || treeUri == null) return;
        DocumentFile root = null;
        try {
            if ("file".equalsIgnoreCase(treeUri.getScheme()) && treeUri.getPath() != null) {
                root = DocumentFile.fromFile(new File(treeUri.getPath()));
            } else {
                root = DocumentFile.fromTreeUri(context, treeUri);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Cannot resolve DocumentFile from tree URI: " + treeUri, t);
        }
        if (root == null || !root.exists() || !root.canRead()) {
            return;
        }
        scanDocumentFile(context, root, 0, maxDepth, results, seenUris);
    }

    private static void scanDocumentFile(Context context, DocumentFile dir, int depth, int maxDepth, Map<String, AppInfo> results, Set<String> seenUris) {
        if (dir == null || !dir.isDirectory() || depth > maxDepth) {
            return;
        }
        DocumentFile[] files = null;
        try {
            files = dir.listFiles();
        } catch (SecurityException se) {
            throw se;
        } catch (Throwable ignored) {
        }
        if (files == null) {
            return;
        }

        for (DocumentFile f : files) {
            if (f == null) continue;
            if (f.isDirectory()) {
                String name = f.getName();
                if (name != null && !name.startsWith(".") && !"Android".equalsIgnoreCase(name)) {
                    scanDocumentFile(context, f, depth + 1, maxDepth, results, seenUris);
                }
            } else if (f.isFile()) {
                String name = f.getName();
                if (name != null && name.toLowerCase(Locale.US).endsWith(".apk")) {
                    String uriStr = f.getUri().toString();
                    if (seenUris.add(uriStr)) {
                        AppInfo info = parseDocumentFileApk(context, f);
                        if (info != null) {
                            if (info.isSplit) {
                                // Skip split APK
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
            // If the package has zero activities, zero services, zero providers, and filename or splitNames match split pattern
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
