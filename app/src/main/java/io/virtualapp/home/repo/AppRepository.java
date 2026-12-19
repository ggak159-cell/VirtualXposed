package io.virtualapp.home.repo;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Environment;

import com.lody.virtual.GmsSupport;
import com.lody.virtual.client.core.InstallStrategy;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.remote.InstallResult;
import com.lody.virtual.remote.InstalledAppInfo;

import org.jdeferred.Promise;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.virtualapp.abs.ui.VUiKit;
import io.virtualapp.home.models.AppData;
import io.virtualapp.home.models.AppInfo;
import io.virtualapp.home.models.AppInfoLite;
import io.virtualapp.home.models.MultiplePackageAppData;
import io.virtualapp.home.models.PackageAppData;
import io.virtualapp.home.storage.StorageScanManager;

/**
 * @author Lody
 */
public class AppRepository implements AppDataSource {

    private static final Collator COLLATOR = Collator.getInstance(Locale.CHINA);
    private static final List<String> SCAN_PATH_LIST = Arrays.asList(
            ".",
            "Download",
            "Downloads",
            "Documents",
            "apk",
            "apks",
            "Bluetooth",
            "wandoujia/app",
            "tencent/tassistant/apk",
            "BaiduAsa9103056",
            "360Download",
            "pp/downloader",
            "pp/downloader/apk",
            "pp/downloader/silent/apk");

    private Context mContext;

    public AppRepository(Context context) {
        mContext = context;
    }

    private static boolean shouldIncludeApp(PackageManager pm, PackageInfo pkg, String hostPkg, boolean onlyXposedModules) {
        if (pkg == null || pkg.packageName == null) {
            return false;
        }
        String pkgName = pkg.packageName;
        if ("android".equals(pkgName) || pkgName.equals(hostPkg)) {
            return false;
        }
        ApplicationInfo ai = pkg.applicationInfo;
        boolean isXposed = (ai != null && ai.metaData != null && ai.metaData.getBoolean("xposedmodule", false));
        if (onlyXposedModules) {
            return isXposed;
        }
        if (isXposed) {
            return true;
        }
        if (GmsSupport.isGmsFamilyPackage(pkgName)) {
            return true;
        }
        if (ai != null) {
            // Non-system user app
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0) {
                return true;
            }
            // Updated system app
            if ((ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) {
                return true;
            }
        }
        // System app with launch intent (e.g. Chrome, Calculator, Camera, Clock, YouTube)
        try {
            if (pm.getLaunchIntentForPackage(pkgName) != null) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    public Promise<List<AppData>, Throwable, Void> getVirtualApps() {
        return VUiKit.defer().when(() -> {
            List<InstalledAppInfo> infos = VirtualCore.get().getInstalledApps(InstalledAppInfo.FLAG_EXCLUDE_XPOSED_MODULE);
            List<AppData> models = new ArrayList<>();
            if (infos == null) {
                return models;
            }
            for (InstalledAppInfo info : infos) {
                try {
                    if (info == null || !VirtualCore.get().isPackageLaunchable(info.packageName)) {
                        continue;
                    }
                    PackageAppData data = new PackageAppData(mContext, info);
                    if (VirtualCore.get().isAppInstalledAsUser(0, info.packageName)) {
                        models.add(data);
                    }
                    int[] userIds = info.getInstalledUsers();
                    if (userIds != null) {
                        for (int userId : userIds) {
                            if (userId != 0) {
                                models.add(new MultiplePackageAppData(data, userId));
                            }
                        }
                    }
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
            return models;
        });
    }

    @Override
    public Promise<List<AppData>, Throwable, Void> getVirtualXposedModules() {
        return VUiKit.defer().when(() -> {
            List<InstalledAppInfo> infos = VirtualCore.get().getInstalledApps(InstalledAppInfo.FLAG_XPOSED_MODULE);
            List<AppData> models = new ArrayList<>();
            if (infos == null) {
                return models;
            }
            for (InstalledAppInfo info : infos) {
                try {
                    if (info == null) {
                        continue;
                    }
                    PackageAppData data = new PackageAppData(mContext, info);
                    if (VirtualCore.get().isAppInstalledAsUser(0, info.packageName)) {
                        models.add(data);
                    }
                    int[] userIds = info.getInstalledUsers();
                    if (userIds != null) {
                        for (int userId : userIds) {
                            if (userId != 0) {
                                models.add(new MultiplePackageAppData(data, userId));
                            }
                        }
                    }
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
            return models;
        });
    }

    @Override
    public Promise<List<AppInfo>, Throwable, Void> getInstalledApps(Context context) {
        return VUiKit.defer().when(() -> {
            PackageManager pm = context.getPackageManager();
            List<PackageInfo> allPackages = new ArrayList<>();
            Set<String> seen = new HashSet<>();

            try {
                List<PackageInfo> pkgs = pm.getInstalledPackages(PackageManager.GET_META_DATA);
                if (pkgs != null) {
                    for (PackageInfo pi : pkgs) {
                        if (pi != null && pi.packageName != null && seen.add(pi.packageName)) {
                            allPackages.add(pi);
                        }
                    }
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }

            try {
                Intent launcherIntent = new Intent(Intent.ACTION_MAIN, null);
                launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> resolveInfos = pm.queryIntentActivities(launcherIntent, 0);
                if (resolveInfos != null) {
                    for (ResolveInfo ri : resolveInfos) {
                        if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                            String pName = ri.activityInfo.packageName;
                            if (seen.add(pName)) {
                                try {
                                    PackageInfo pi = pm.getPackageInfo(pName, PackageManager.GET_META_DATA);
                                    if (pi != null) {
                                        allPackages.add(pi);
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }

            return convertPackageInfoToAppData(context, allPackages, true, false);
        });
    }

    @Override
    public Promise<List<AppInfo>, Throwable, Void> getInstalledXposedModules(Context context) {
        return VUiKit.defer().when(() -> {
            PackageManager pm = context.getPackageManager();
            List<PackageInfo> allPackages = new ArrayList<>();
            try {
                List<PackageInfo> pkgs = pm.getInstalledPackages(PackageManager.GET_META_DATA);
                if (pkgs != null) {
                    allPackages.addAll(pkgs);
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
            return convertPackageInfoToAppData(context, allPackages, true, true);
        });
    }

    @Override
    public Promise<List<AppInfo>, Throwable, Void> getStorageApps(Context context, File rootDir) {
        return getStorageApps(context, rootDir, StorageScanManager.getCustomDirectoryUri(context));
    }

    public Promise<List<AppInfo>, Throwable, Void> getStorageApps(Context context, File rootDir, Uri customTreeUri) {
        return VUiKit.defer().when(() -> StorageScanManager.scanStorage(context, rootDir, customTreeUri, StorageScanManager.DEFAULT_MAX_DEPTH));
    }

    public Promise<StorageScanManager.ScanResult, Throwable, Void> getStorageScanResult(Context context, File rootDir, Uri customTreeUri) {
        return VUiKit.defer().when(() -> StorageScanManager.scanPrimaryStorage(context, rootDir, customTreeUri, StorageScanManager.DEFAULT_MAX_DEPTH));
    }

    private List<PackageInfo> findAndParseAPKs(Context context, File rootDir, List<String> paths) {
        List<PackageInfo> packageList = new ArrayList<>();
        if (rootDir == null) {
            return packageList;
        }
        Set<String> scannedFiles = new HashSet<>();
        List<File> targetDirs = new ArrayList<>();
        if (paths != null) {
            for (String p : paths) {
                File dir = ".".equals(p) ? rootDir : new File(rootDir, p);
                if (dir.exists() && dir.isDirectory()) {
                    targetDirs.add(dir);
                }
            }
        }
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

        PackageManager pm = context.getPackageManager();
        for (File dir : targetDirs) {
            scanDirectoryForApks(pm, dir, packageList, scannedFiles, 0);
        }
        return packageList;
    }

    private void scanDirectoryForApks(PackageManager pm, File dir, List<PackageInfo> packageList, Set<String> scannedFiles, int depth) {
        if (dir == null || !dir.isDirectory() || depth > 2) {
            return;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            if (f.isDirectory()) {
                String name = f.getName();
                if (!name.startsWith(".") && !"Android".equalsIgnoreCase(name)) {
                    scanDirectoryForApks(pm, f, packageList, scannedFiles, depth + 1);
                }
            } else if (f.isFile() && f.getName().toLowerCase(Locale.US).endsWith(".apk")) {
                String path = f.getAbsolutePath();
                if (scannedFiles.add(path)) {
                    try {
                        PackageInfo pkgInfo = pm.getPackageArchiveInfo(path, PackageManager.GET_META_DATA);
                        if (pkgInfo != null) {
                            if (pkgInfo.applicationInfo == null) {
                                pkgInfo.applicationInfo = new ApplicationInfo();
                                pkgInfo.applicationInfo.packageName = pkgInfo.packageName;
                            }
                            pkgInfo.applicationInfo.sourceDir = path;
                            pkgInfo.applicationInfo.publicSourceDir = path;
                            packageList.add(pkgInfo);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private List<AppInfo> convertPackageInfoToAppData(Context context, List<PackageInfo> pkgList, boolean fastOpen, boolean onlyXposed) {
        if (pkgList == null || pkgList.isEmpty()) {
            return new ArrayList<>();
        }
        PackageManager pm = context.getPackageManager();
        List<AppInfo> list = new ArrayList<>();
        String hostPkg = VirtualCore.get().getHostPkg();

        // Query all installed virtual apps once to avoid sequential IPC calls in loop
        Map<String, InstalledAppInfo> virtualAppsMap = new HashMap<>();
        try {
            List<InstalledAppInfo> virtualApps = VirtualCore.get().getInstalledApps(0);
            if (virtualApps != null) {
                for (InstalledAppInfo vInfo : virtualApps) {
                    if (vInfo != null && vInfo.packageName != null) {
                        virtualAppsMap.put(vInfo.packageName, vInfo);
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        for (PackageInfo pkg : pkgList) {
            if (!shouldIncludeApp(pm, pkg, hostPkg, onlyXposed)) {
                continue;
            }
            ApplicationInfo ai = pkg.applicationInfo;
            String path = (ai != null && ai.publicSourceDir != null) ? ai.publicSourceDir : (ai != null ? ai.sourceDir : null);
            if (path == null) {
                try {
                    ApplicationInfo fullAi = pm.getApplicationInfo(pkg.packageName, 0);
                    if (fullAi != null) {
                        ai = fullAi;
                        path = fullAi.publicSourceDir != null ? fullAi.publicSourceDir : fullAi.sourceDir;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (path == null) {
                continue;
            }

            AppInfo info = new AppInfo();
            info.packageName = pkg.packageName;
            info.fastOpen = fastOpen;
            info.path = path;

            if (ai != null) {
                try {
                    info.name = ai.loadLabel(pm);
                } catch (Throwable ignored) {
                }
            }
            if (info.name == null || info.name.length() == 0) {
                try {
                    File apkFile = new File(path);
                    String fileName = apkFile.getName();
                    if (fileName.toLowerCase(Locale.US).endsWith(".apk")) {
                        info.name = fileName.substring(0, fileName.length() - 4);
                    } else {
                        info.name = fileName;
                    }
                } catch (Throwable ignored) {
                    info.name = pkg.packageName;
                }
            }

            if (ai != null) {
                try {
                    info.icon = ai.loadIcon(pm);
                } catch (Throwable ignored) {
                }
            }
            if (info.icon == null) {
                try {
                    info.icon = pm.getDefaultActivityIcon();
                } catch (Throwable ignored) {
                }
            }

            InstalledAppInfo installedAppInfo = virtualAppsMap.get(pkg.packageName);
            if (installedAppInfo != null) {
                int[] users = installedAppInfo.getInstalledUsers();
                info.cloneCount = users != null ? users.length : 0;
            }

            list.add(info);
        }

        try {
            Collections.sort(list, (o1, o2) -> {
                String n1 = o1.name != null ? o1.name.toString() : "";
                String n2 = o2.name != null ? o2.name.toString() : "";
                return COLLATOR.compare(n1, n2);
            });
        } catch (Throwable ignored) {
        }

        return list;
    }

    @Override
    public InstallResult addVirtualApp(AppInfoLite info) {
        int flags = InstallStrategy.COMPARE_VERSION | InstallStrategy.SKIP_DEX_OPT;
        if (info.fastOpen) {
            flags |= InstallStrategy.DEPEND_SYSTEM_IF_EXIST;
        }
        String installPath = info.path;
        if (installPath != null && (installPath.startsWith("content://") || installPath.startsWith("file://"))) {
            File staged = StorageScanManager.stageContentUri(mContext, Uri.parse(installPath), info.packageName);
            if (staged != null && staged.exists()) {
                installPath = staged.getAbsolutePath();
            }
        }
        return VirtualCore.get().installPackage(installPath, flags);
    }

    @Override
    public boolean removeVirtualApp(String packageName, int userId) {
        return VirtualCore.get().uninstallPackageAsUser(packageName, userId);
    }

}
