package com.lody.virtual.server.pm;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.RemoteCallbackList;
import android.os.RemoteException;
import android.util.Log;

import com.lody.virtual.GmsSupport;
import com.lody.virtual.client.core.InstallStrategy;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.env.VirtualRuntime;
import com.lody.virtual.helper.ArtDexOptimizer;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.collection.IntArray;
import com.lody.virtual.helper.compat.NativeLibraryHelperCompat;
import com.lody.virtual.helper.utils.ArrayUtils;
import com.lody.virtual.helper.utils.FileUtils;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.os.VEnvironment;
import com.lody.virtual.os.VUserHandle;
import com.lody.virtual.remote.InstallResult;
import com.lody.virtual.remote.InstalledAppInfo;
import com.lody.virtual.sandxposed.XposedModuleProfile;
import com.lody.virtual.server.accounts.VAccountManagerService;
import com.lody.virtual.server.am.BroadcastSystem;
import com.lody.virtual.server.am.UidSystem;
import com.lody.virtual.server.am.VActivityManagerService;
import com.lody.virtual.server.interfaces.IAppManager;
import com.lody.virtual.server.interfaces.IAppRequestListener;
import com.lody.virtual.server.interfaces.IPackageObserver;
import com.lody.virtual.server.pm.parser.PackageParserEx;
import com.lody.virtual.server.pm.parser.VPackage;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import dalvik.system.DexFile;

/**
 * @author Lody
 */
public class VAppManagerService implements IAppManager {

    private static final String TAG = VAppManagerService.class.getSimpleName();
    private static final AtomicReference<VAppManagerService> sService = new AtomicReference<>();
    private final UidSystem mUidSystem = new UidSystem();
    private final PackagePersistenceLayer mPersistenceLayer = new PackagePersistenceLayer(this);
    private final Set<String> mVisibleOutsidePackages = new HashSet<>();
    private boolean mBooting;
    private boolean mNeedsPersistenceSave;
    private RemoteCallbackList<IPackageObserver> mRemoteCallbackList = new RemoteCallbackList<>();
    private IAppRequestListener mAppRequestListener;

    public static VAppManagerService get() {
        return sService.get();
    }

    public static void resetForTesting() {
        sService.set(null);
    }

    public static void systemReady() {
        VEnvironment.systemReady();
        VAppManagerService instance = new VAppManagerService();
        instance.mUidSystem.initUidList();
        sService.set(instance);
        com.lody.virtual.helper.SubsystemState.markInitialized(
                com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_APP_MANAGER,
                "VAppManagerService",
                "Virtual app manager ready.");
    }

    public boolean isBooting() {
        return mBooting;
    }

    @Override
    public void scanApps() {
        if (mBooting) {
            return;
        }
        if (VPackageManagerService.get() == null || VUserManagerService.get() == null) {
            boolean pmReady = VPackageManagerService.get() != null;
            boolean umReady = VUserManagerService.get() != null;
            Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "VAppManagerService",
                    "Aborting scanApps: critical dependencies not ready (PM=" + pmReady + ", UM=" + umReady + ")", (Throwable) null);
            com.lody.virtual.helper.SubsystemState.markFailed(
                    com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_APP_MANAGER,
                    "VAppManagerService",
                    "scanApps aborted: Package Manager or User Manager not ready");
            return;
        }
        synchronized (this) {
            mBooting = true;
            try {
                mPersistenceLayer.read();
                if (PackageCacheManager.PACKAGE_CACHE.isEmpty()) {
                    recoverPackagesFromDisk();
                }
                ensureGmsEnabledForAllUsersLocked();
                PrivilegeAppOptimizer.get().performOptimizeAllApps();
                com.lody.virtual.helper.SubsystemState.markInitialized(
                        com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_APP_MANAGER,
                        "VAppManagerService",
                        "Scanned " + PackageCacheManager.PACKAGE_CACHE.size() + " virtual package(s).");
            } catch (Throwable t) {
                com.lody.virtual.helper.SubsystemState.markFailed(
                        com.lody.virtual.helper.SubsystemState.Subsystem.VIRTUAL_APP_MANAGER,
                        "VAppManagerService",
                        "scanApps failed: " + t.getMessage());
                throw t;
            } finally {
                mBooting = false;
            }
            if (mNeedsPersistenceSave) {
                mNeedsPersistenceSave = false;
                mPersistenceLayer.save();
            }
        }
    }

    private int[] getUserIdsSafely() {
        VUserManagerService um = VUserManagerService.get();
        if (um != null) {
            int[] ids = um.getUserIds();
            if (ids != null && ids.length > 0) {
                return ids;
            }
        }
        return new int[]{0};
    }

    private boolean userExistsSafely(int userId) {
        VUserManagerService um = VUserManagerService.get();
        if (um != null) {
            return um.exists(userId);
        }
        return userId == 0;
    }

    private void ensureGmsEnabledForAllUsersLocked() {
        if (!isAnyGmsInstalledLocked()) {
            return;
        }
        int[] userIds = getUserIdsSafely();
        if (userIds == null) {
            return;
        }
        for (int userId : userIds) {
            enableInstalledGmsForUserLocked(userId, false);
        }
    }

    private boolean isAnyGmsInstalledLocked() {
        return PackageCacheManager.PACKAGE_CACHE.containsKey("com.google.android.gms")
                || PackageCacheManager.PACKAGE_CACHE.containsKey("com.google.android.gsf")
                || PackageCacheManager.PACKAGE_CACHE.containsKey("com.android.vending");
    }

    private void enableInstalledGmsForUserLocked(int userId, boolean notify) {
        if (!userExistsSafely(userId)) {
            return;
        }
        for (String gmsPkg : GmsSupport.getGmsPackages()) {
            PackageSetting ps = PackageCacheManager.getSetting(gmsPkg);
            if (ps != null && !ps.isInstalled(userId)) {
                ps.setInstalled(userId, true);
                mNeedsPersistenceSave = true;
                if (notify) {
                    notifyAppInstalled(ps, userId);
                }
            }
        }
    }

    public synchronized void onUserCreated(int userId) {
        if (!isAnyGmsInstalledLocked()) {
            return;
        }
        enableInstalledGmsForUserLocked(userId, true);
        if (mNeedsPersistenceSave) {
            mNeedsPersistenceSave = false;
            mPersistenceLayer.save();
        }
    }

    private void cleanUpResidualFiles(PackageSetting ps) {
        File dataAppDir = VEnvironment.getDataAppPackageDirectory(ps.packageName);
        FileUtils.deleteDir(dataAppDir);
        for (int userId : getUserIdsSafely()) {
            FileUtils.deleteDir(VEnvironment.getDataUserPackageDirectory(userId, ps.packageName));
        }
    }


    synchronized void loadPackage(PackageSetting setting) {
        if (!loadPackageInnerLocked(setting)) {
            if (setting != null && setting.packageName != null) {
                boolean hasLocalApk = new File(VEnvironment.getDataAppPackageDirectory(setting.packageName), "base.apk").isFile();
                if (!hasLocalApk && (!setting.dependSystem || !VirtualCore.get().isOutsideInstalled(setting.packageName))) {
                    cleanUpResidualFiles(setting);
                    mNeedsPersistenceSave = true;
                }
            }
        }
    }

    private boolean loadPackageInnerLocked(PackageSetting ps) {
        if (ps == null || ps.packageName == null) {
            return false;
        }
        if (ps.dependSystem) {
            if (!VirtualCore.get().isOutsideInstalled(ps.packageName)) {
                return false;
            }
            try {
                android.content.pm.ApplicationInfo hostAi = VirtualCore.get().getUnHookPackageManager()
                        .getApplicationInfo(ps.packageName, 0);
                if (hostAi != null && hostAi.sourceDir != null && !hostAi.sourceDir.equals(ps.apkPath)) {
                    ps.apkPath = hostAi.sourceDir;
                    mNeedsPersistenceSave = true;
                }
            } catch (Throwable ignored) {
            }
        }
        File cacheFile = VEnvironment.getPackageCacheFile(ps.packageName);
        VPackage pkg = null;
        try {
            if (cacheFile.exists() && cacheFile.isFile()) {
                pkg = PackageParserEx.readPackageCache(ps.packageName);
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
        if (pkg == null || pkg.packageName == null) {
            pkg = repairPackageCacheLocked(ps);
        }
        if (pkg == null || pkg.packageName == null) {
            return false;
        }
        chmodPackageDictionary(cacheFile);
        if (!ps.dependSystem && ps.apkPath != null) {
            chmodPackageDictionary(new File(ps.apkPath));
        }
        PackageCacheManager.put(pkg, ps);
        try {
            BroadcastSystem.get().startApp(pkg);
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return true;
    }

    private VPackage repairPackageCacheLocked(PackageSetting ps) {
        File apkFile = null;
        if (ps.apkPath != null) {
            File candidate = new File(ps.apkPath);
            if (candidate.exists() && candidate.isFile()) {
                apkFile = candidate;
            }
        }
        if (apkFile == null && !ps.dependSystem) {
            File baseApk = new File(VEnvironment.getDataAppPackageDirectory(ps.packageName), "base.apk");
            if (baseApk.exists() && baseApk.isFile()) {
                apkFile = baseApk;
            }
        }
        if (apkFile == null && ps.dependSystem) {
            try {
                android.content.pm.ApplicationInfo hostAi = VirtualCore.get().getUnHookPackageManager()
                        .getApplicationInfo(ps.packageName, 0);
                if (hostAi != null && hostAi.sourceDir != null) {
                    File hostApk = new File(hostAi.sourceDir);
                    if (hostApk.exists() && hostApk.isFile()) {
                        apkFile = hostApk;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (apkFile == null) {
            return null;
        }
        try {
            VPackage repaired = PackageParserEx.parsePackage(apkFile);
            if (repaired != null && repaired.packageName != null) {
                ps.apkPath = apkFile.getPath();
                if (ps.libPath == null) {
                    ps.libPath = new File(VEnvironment.getDataAppPackageDirectory(ps.packageName), "lib").getPath();
                }
                if (ps.appId <= 0) {
                    ps.appId = VUserHandle.getAppId(mUidSystem.getOrCreateUid(repaired));
                }
                PackageParserEx.savePackageCache(repaired);
                mNeedsPersistenceSave = true;
                VLog.w(TAG, "Auto-repaired package cache for " + ps.packageName);
                return repaired;
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return null;
    }

    synchronized void recoverPackagesFromDisk() {
        File dataAppDir = VEnvironment.getDataAppDirectory();
        File[] pkgDirs = dataAppDir != null ? dataAppDir.listFiles() : null;
        if (pkgDirs == null || pkgDirs.length == 0) {
            return;
        }
        int[] userIds = getUserIdsSafely();
        boolean recoveredAny = false;
        for (File pkgDir : pkgDirs) {
            if (!pkgDir.isDirectory()) {
                continue;
            }
            String pkgName = pkgDir.getName();
            if (PackageCacheManager.PACKAGE_CACHE.containsKey(pkgName)) {
                continue;
            }
            File baseApk = new File(pkgDir, "base.apk");
            boolean dependSystem = false;
            File apkFile = null;
            if (baseApk.exists() && baseApk.isFile()) {
                apkFile = baseApk;
            } else if (VirtualCore.get().isOutsideInstalled(pkgName)) {
                try {
                    android.content.pm.ApplicationInfo hostAi = VirtualCore.get().getUnHookPackageManager()
                            .getApplicationInfo(pkgName, 0);
                    if (hostAi != null && hostAi.sourceDir != null) {
                        File hostApk = new File(hostAi.sourceDir);
                        if (hostApk.exists() && hostApk.isFile()) {
                            apkFile = hostApk;
                            dependSystem = true;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (apkFile == null) {
                continue;
            }
            try {
                VPackage pkg = null;
                File cacheFile = VEnvironment.getPackageCacheFile(pkgName);
                if (cacheFile.exists() && cacheFile.isFile()) {
                    try {
                        pkg = PackageParserEx.readPackageCache(pkgName);
                    } catch (Throwable ignored) {
                    }
                }
                if (pkg == null || pkg.packageName == null) {
                    pkg = PackageParserEx.parsePackage(apkFile);
                    if (pkg != null && pkg.packageName != null) {
                        PackageParserEx.savePackageCache(pkg);
                    }
                }
                if (pkg == null || pkg.packageName == null) {
                    continue;
                }
                PackageSetting ps = new PackageSetting();
                ps.packageName = pkg.packageName;
                ps.dependSystem = dependSystem;
                ps.apkPath = apkFile.getPath();
                ps.libPath = new File(pkgDir, "lib").getPath();
                ps.appId = VUserHandle.getAppId(mUidSystem.getOrCreateUid(pkg));
                if (userIds != null) {
                    for (int userId : userIds) {
                        File userPkgDir = VEnvironment.getDataUserPackageDirectory(userId, pkgName);
                        boolean installed = userId == 0 || (userPkgDir != null && userPkgDir.exists());
                        ps.setUserState(userId, true, false, installed);
                    }
                } else {
                    ps.setUserState(0, true, false, true);
                }
                PackageCacheManager.put(pkg, ps);
                try {
                    BroadcastSystem.get().startApp(pkg);
                } catch (Throwable ignored) {
                }
                recoveredAny = true;
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }
        if (recoveredAny) {
            mNeedsPersistenceSave = true;
        }
    }

    @Override
    public boolean isOutsidePackageVisible(String pkg) {
        return pkg != null && mVisibleOutsidePackages.contains(pkg);
    }

    @Override
    public void addVisibleOutsidePackage(String pkg) {
        if (pkg != null) {
            mVisibleOutsidePackages.add(pkg);
        }
    }

    @Override
    public void removeVisibleOutsidePackage(String pkg) {
        if (pkg != null) {
            mVisibleOutsidePackages.remove(pkg);
        }
    }

    @Override
    public InstallResult installPackage(String path, int flags) {
        return installPackage(path, flags, true);
    }

    public synchronized InstallResult installPackage(String path, int flags, boolean notify) {
        long installTime = System.currentTimeMillis();
        if (path == null) {
            return InstallResult.makeFailure("path = NULL");
        }
        File packageFile = new File(path);
        if (!packageFile.exists() || !packageFile.isFile()) {
            return InstallResult.makeFailure("Package File is not exist.");
        }
        VPackage pkg = null;
        try {
            pkg = PackageParserEx.parsePackage(packageFile);
        } catch (Throwable e) {
            e.printStackTrace();
        }
        if (pkg == null || pkg.packageName == null) {
            return InstallResult.makeFailure("Unable to parse the package.");
        }
        InstallResult res = new InstallResult();
        res.packageName = pkg.packageName;
        // PackageCache holds all packages, try to check if we need to update.
        VPackage existOne = PackageCacheManager.get(pkg.packageName);
        PackageSetting existSetting = existOne != null ? (PackageSetting) existOne.mExtras : null;
        if (existOne != null) {
            if ((flags & InstallStrategy.IGNORE_NEW_VERSION) != 0) {
                res.isUpdate = true;
                return res;
            }
            if (!canUpdate(existOne, pkg, flags)) {
                return InstallResult.makeFailure("Not allowed to update the package.");
            }
            res.isUpdate = true;
        }
        File appDir = VEnvironment.getDataAppPackageDirectory(pkg.packageName);
        File libDir = new File(appDir, "lib");
        if (res.isUpdate) {
            FileUtils.deleteDir(libDir);
            VEnvironment.getOdexFile(pkg.packageName).delete();
            VActivityManagerService ams = VActivityManagerService.get();
            if (ams != null) {
                ams.killAppByPkg(pkg.packageName, VUserHandle.USER_ALL);
            }
        }
        if (!libDir.exists() && !libDir.mkdirs()) {
            return InstallResult.makeFailure("Unable to create lib dir.");
        }
        boolean dependSystem = (flags & InstallStrategy.DEPEND_SYSTEM_IF_EXIST) != 0
                && VirtualCore.get().isOutsideInstalled(pkg.packageName);

        //for sanvxposed disable inline
//        dependSystem = false;

        if (existSetting != null && existSetting.dependSystem) {
            dependSystem = false;
        }

        NativeLibraryHelperCompat.copyNativeBinaries(packageFile, libDir);
        copySplitNativeBinaries(pkg.packageName, packageFile, libDir);
        if (!dependSystem) {
            File privatePackageFile = new File(appDir, "base.apk");
            File parentFolder = privatePackageFile.getParentFile();
            if (!parentFolder.exists() && !parentFolder.mkdirs()) {
                VLog.w(TAG, "Warning: unable to create folder : " + privatePackageFile.getPath());
            } else if (privatePackageFile.exists() && !privatePackageFile.delete()) {
                VLog.w(TAG, "Warning: unable to delete file : " + privatePackageFile.getPath());
            }
            try {
                FileUtils.copyFile(packageFile, privatePackageFile);
            } catch (IOException e) {
                privatePackageFile.delete();
                return InstallResult.makeFailure("Unable to copy the package file.");
            }
            packageFile = privatePackageFile;
        }
        if (existOne != null) {
            PackageCacheManager.remove(pkg.packageName);
        }
        chmodPackageDictionary(packageFile);
        PackageSetting ps;
        if (existSetting != null) {
            ps = existSetting;
        } else {
            ps = new PackageSetting();
        }
        ps.dependSystem = dependSystem;
        ps.apkPath = packageFile.getPath();
        ps.libPath = libDir.getPath();
        ps.packageName = pkg.packageName;
        ps.appId = VUserHandle.getAppId(mUidSystem.getOrCreateUid(pkg));
        if (res.isUpdate) {
            ps.lastUpdateTime = installTime;
        } else {
            ps.firstInstallTime = installTime;
            ps.lastUpdateTime = installTime;
            boolean isGmsPkg = GmsSupport.isGmsPackage(pkg.packageName);
            for (int userId : VUserManagerService.get().getUserIds()) {
                boolean installed = userId == 0 || isGmsPkg;
                ps.setUserState(userId, false/*launched*/, false/*hidden*/, installed);
            }
        }
        PackageParserEx.savePackageCache(pkg);
        PackageCacheManager.put(pkg, ps);
        mPersistenceLayer.save();
        if (!dependSystem) {
            boolean runDexOpt = false;
            if (VirtualRuntime.isArt()) {
                try {
                    Log.e("ArtDexOptimizer", "run dex2oat");
                    ArtDexOptimizer.interpretDex2Oat(ps.apkPath, VEnvironment.getOdexFile(ps.packageName).getPath());
                } catch (Throwable e) {
                    e.printStackTrace();
                    runDexOpt = true;
                    Log.e("ArtDexOptimizer", "dex2oat error");
                }
            } else {
                runDexOpt = true;
            }
            if (runDexOpt) {
                try {
                    DexFile.loadDex(ps.apkPath, VEnvironment.getOdexFile(ps.packageName).getPath(), 0).close();
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }
        BroadcastSystem.get().startApp(pkg);
        if (notify) {
            notifyAppInstalled(ps, -1);
        }
        res.isSuccess = true;
        return res;
    }


    @Override
    public synchronized boolean installPackageAsUser(int userId, String packageName) {
        if (VUserManagerService.get().exists(userId)) {
            PackageSetting ps = PackageCacheManager.getSetting(packageName);
            if (ps != null) {
                if (!ps.isInstalled(userId)) {
                    ps.setInstalled(userId, true);
                    notifyAppInstalled(ps, userId);
                    mPersistenceLayer.save();
                    return true;
                }
            }
        }
        return false;
    }

    private void copySplitNativeBinaries(String packageName, File primaryPackageFile, File libDir) {
        if (primaryPackageFile == null || libDir == null) {
            return;
        }
        java.util.LinkedHashSet<String> splitPaths = new java.util.LinkedHashSet<>();
        try {
            android.content.pm.PackageManager hostPm = VirtualCore.get().getUnHookPackageManager();
            if (hostPm != null && packageName != null) {
                android.content.pm.ApplicationInfo hostInfo = hostPm.getApplicationInfo(
                        packageName, android.content.pm.PackageManager.GET_SHARED_LIBRARY_FILES);
                if (hostInfo != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && hostInfo.splitSourceDirs != null) {
                        for (String s : hostInfo.splitSourceDirs) {
                            if (s != null && !s.isEmpty()) {
                                splitPaths.add(s);
                            }
                        }
                    }
                    if (hostInfo.sharedLibraryFiles != null) {
                        for (String s : hostInfo.sharedLibraryFiles) {
                            if (s != null && !s.isEmpty()) {
                                splitPaths.add(s);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        File parent = primaryPackageFile.getParentFile();
        if (parent != null && parent.isDirectory() && "base.apk".equals(primaryPackageFile.getName())) {
            File[] siblings = parent.listFiles();
            if (siblings != null) {
                for (File sibling : siblings) {
                    String name = sibling.getName();
                    if (sibling.isFile() && !"base.apk".equals(name)
                            && name.startsWith("split_") && name.endsWith(".apk")) {
                        splitPaths.add(sibling.getPath());
                    }
                }
            }
        }
        String primaryPath = primaryPackageFile.getAbsolutePath();
        for (String splitPath : splitPaths) {
            if (!primaryPath.equals(splitPath)) {
                File splitFile = new File(splitPath);
                if (splitFile.exists() && splitFile.isFile()) {
                    NativeLibraryHelperCompat.copyNativeBinaries(splitFile, libDir);
                }
            }
        }
    }

    private void chmodPackageDictionary(File packageFile) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                if (FileUtils.isSymlink(packageFile)) {
                    return;
                }
                FileUtils.chmod(packageFile.getParentFile().getAbsolutePath(), FileUtils.FileMode.MODE_755);
                if (Build.VERSION.SDK_INT >= 34 && packageFile.getName().endsWith(".apk")) {
                    packageFile.setReadOnly();
                    packageFile.setReadable(true, false);
                } else {
                    FileUtils.chmod(packageFile.getAbsolutePath(), FileUtils.FileMode.MODE_755);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private boolean canUpdate(VPackage existOne, VPackage newOne, int flags) {
        if ((flags & InstallStrategy.COMPARE_VERSION) != 0) {
            if (existOne.mVersionCode < newOne.mVersionCode) {
                return true;
            }
        }
        if ((flags & InstallStrategy.TERMINATE_IF_EXIST) != 0) {
            return false;
        }
        if ((flags & InstallStrategy.UPDATE_IF_EXIST) != 0) {
            return true;
        }
        return false;
    }


    @Override
    public synchronized boolean uninstallPackage(String packageName) {
        PackageSetting ps = PackageCacheManager.getSetting(packageName);
        if (ps != null) {
            uninstallPackageFully(ps);
            return true;
        }
        return false;
    }

    @Override
    public synchronized boolean uninstallPackageAsUser(String packageName, int userId) {
        if (!VUserManagerService.get().exists(userId)) {
            return false;
        }
        PackageSetting ps = PackageCacheManager.getSetting(packageName);
        if (ps != null) {
            int[] userIds = getPackageInstalledUsers(packageName);
            if (!ArrayUtils.contains(userIds, userId)) {
                return false;
            }
            if (userIds.length == 1) {
                uninstallPackageFully(ps);
            } else {
                // Just hidden it
                VActivityManagerService.get().killAppByPkg(packageName, userId);
                ps.setInstalled(userId, false);
                notifyAppUninstalled(ps, userId);
                mPersistenceLayer.save();
                FileUtils.deleteDir(VEnvironment.getDataUserPackageDirectory(userId, packageName));
            }
            return true;
        }
        return false;
    }

    private void uninstallPackageFully(PackageSetting ps) {
        String packageName = ps.packageName;
        try {
            BroadcastSystem.get().stopApp(packageName);
            VActivityManagerService.get().killAppByPkg(packageName, VUserHandle.USER_ALL);
            VEnvironment.getPackageResourcePath(packageName).delete();
            FileUtils.deleteDir(VEnvironment.getDataAppPackageDirectory(packageName));
            VEnvironment.getOdexFile(packageName).delete();
            for (int id : VUserManagerService.get().getUserIds()) {
                FileUtils.deleteDir(VEnvironment.getDataUserPackageDirectory(id, packageName));
            }
            PackageCacheManager.remove(packageName);
            mPersistenceLayer.save();
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            notifyAppUninstalled(ps, -1);
        }
    }

    @Override
    public int[] getPackageInstalledUsers(String packageName) {
        PackageSetting ps = PackageCacheManager.getSetting(packageName);
        if (ps != null) {
            IntArray installedUsers = new IntArray(5);
            int[] userIds = VUserManagerService.get().getUserIds();
            for (int userId : userIds) {
                if (ps.readUserState(userId).installed) {
                    installedUsers.add(userId);
                }
            }
            return installedUsers.getAll();
        }
        return new int[0];
    }

    @Override
    public List<InstalledAppInfo> getInstalledApps(int flags) {
        List<InstalledAppInfo> infoList = new ArrayList<>(getInstalledAppCount());
        boolean filterXposedModules = (flags & InstalledAppInfo.FLAG_XPOSED_MODULE) != 0;
        boolean excludeXposedModules = (flags & InstalledAppInfo.FLAG_EXCLUDE_XPOSED_MODULE) != 0;
        boolean enabledXposedModules = (flags & InstalledAppInfo.FLAG_ENABLED_XPOSED_MODULE) != 0;
        for (VPackage p : PackageCacheManager.PACKAGE_CACHE.values()) {
            if (excludeXposedModules) {
                if (p.xposedModule == null) {
                    PackageSetting setting = (PackageSetting) p.mExtras;
                    infoList.add(setting.getAppInfo());
                }
            } else if (!filterXposedModules || p.xposedModule != null) {
                if (!enabledXposedModules || (XposedModuleProfile.isXposedEnable() && XposedModuleProfile.isModuleEnable(p.packageName))) {
                    PackageSetting setting = (PackageSetting) p.mExtras;
                    infoList.add(setting.getAppInfo());
                }
            }
        }
        return infoList;
    }

    @Override
    public List<InstalledAppInfo> getInstalledAppsAsUser(int userId, int flags) {
        List<InstalledAppInfo> infoList = new ArrayList<>(getInstalledAppCount());
        for (VPackage p : PackageCacheManager.PACKAGE_CACHE.values()) {
            PackageSetting setting = (PackageSetting) p.mExtras;
            boolean visible = setting.isInstalled(userId);
            if ((flags & VirtualCore.GET_HIDDEN_APP) == 0 && setting.isHidden(userId)) {
                visible = false;
            }
            if (visible) {
                infoList.add(setting.getAppInfo());
            }
        }
        return infoList;
    }

    @Override
    public int getInstalledAppCount() {
        return PackageCacheManager.PACKAGE_CACHE.size();
    }

    @Override
    public boolean isAppInstalled(String packageName) {
        return packageName != null && PackageCacheManager.PACKAGE_CACHE.containsKey(packageName);
    }

    @Override
    public boolean isAppInstalledAsUser(int userId, String packageName) {
        if (packageName == null || !VUserManagerService.get().exists(userId)) {
            return false;
        }
        PackageSetting setting = PackageCacheManager.getSetting(packageName);
        if (setting == null) {
            return false;
        }
        return setting.isInstalled(userId);
    }

    private void notifyAppInstalled(PackageSetting setting, int userId) {
        final String pkg = setting.packageName;
        int N = mRemoteCallbackList.beginBroadcast();
        while (N-- > 0) {
            try {
                if (userId == -1) {
                    sendInstalledBroadcast(pkg);
                    mRemoteCallbackList.getBroadcastItem(N).onPackageInstalled(pkg);
                    mRemoteCallbackList.getBroadcastItem(N).onPackageInstalledAsUser(0, pkg);

                } else {
                    mRemoteCallbackList.getBroadcastItem(N).onPackageInstalledAsUser(userId, pkg);
                }
            } catch (RemoteException e) {
                e.printStackTrace();
            }
        }
        mRemoteCallbackList.finishBroadcast();
        refreshAuthenticatorCacheSafely();
    }

    private void notifyAppUninstalled(PackageSetting setting, int userId) {
        final String pkg = setting.packageName;
        int N = mRemoteCallbackList.beginBroadcast();
        while (N-- > 0) {
            try {
                if (userId == -1) {
                    sendUninstalledBroadcast(pkg);
                    mRemoteCallbackList.getBroadcastItem(N).onPackageUninstalled(pkg);
                    mRemoteCallbackList.getBroadcastItem(N).onPackageUninstalledAsUser(0, pkg);
                } else {
                    mRemoteCallbackList.getBroadcastItem(N).onPackageUninstalledAsUser(userId, pkg);
                }
            } catch (RemoteException e) {
                e.printStackTrace();
            }
        }
        mRemoteCallbackList.finishBroadcast();
        refreshAuthenticatorCacheSafely();
    }

    private void refreshAuthenticatorCacheSafely() {
        try {
            VAccountManagerService accountService = VAccountManagerService.get();
            if (accountService != null) {
                accountService.refreshAuthenticatorCache(null);
            } else {
                Diagnostics.record(
                        Diagnostics.APP_INSTALL_FAILED,
                        TAG,
                        "VAccountManagerService unavailable during package change; skipped authenticator cache refresh.",
                        (Throwable) null);
            }
        } catch (Throwable t) {
            Diagnostics.record(
                    Diagnostics.APP_INSTALL_FAILED,
                    TAG,
                    "Failed refreshing authenticator cache after package change; continuing.",
                    t);
        }
    }


    private void sendInstalledBroadcast(String packageName) {
        VActivityManagerService ams = VActivityManagerService.get();
        if (ams == null) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_PACKAGE_ADDED);
        intent.setData(Uri.parse("package:" + packageName));
        ams.sendBroadcastAsUser(intent, VUserHandle.ALL);
    }

    private void sendUninstalledBroadcast(String packageName) {
        VActivityManagerService ams = VActivityManagerService.get();
        if (ams == null) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_PACKAGE_REMOVED);
        intent.setData(Uri.parse("package:" + packageName));
        ams.sendBroadcastAsUser(intent, VUserHandle.ALL);
    }

    @Override
    public void registerObserver(IPackageObserver observer) {
        try {
            mRemoteCallbackList.register(observer);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    @Override
    public void unregisterObserver(IPackageObserver observer) {
        try {
            mRemoteCallbackList.unregister(observer);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    @Override
    public IAppRequestListener getAppRequestListener() {
        return mAppRequestListener;
    }

    @Override
    public void setAppRequestListener(final IAppRequestListener listener) {
        this.mAppRequestListener = listener;
        if (listener != null) {
            try {
                listener.asBinder().linkToDeath(new IBinder.DeathRecipient() {
                    @Override
                    public void binderDied() {
                        listener.asBinder().unlinkToDeath(this, 0);
                        VAppManagerService.this.mAppRequestListener = null;
                    }
                }, 0);
            } catch (RemoteException e) {
                e.printStackTrace();
            }
        }
    }

    @Override
    public void clearAppRequestListener() {
        this.mAppRequestListener = null;
    }

    @Override
    public InstalledAppInfo getInstalledAppInfo(String packageName, int flags) {
        synchronized (PackageCacheManager.class) {
            if (packageName != null) {
                PackageSetting setting = PackageCacheManager.getSetting(packageName);
                if (setting != null) {
                    return setting.getAppInfo();
                }
            }
            return null;
        }
    }

    public boolean isPackageLaunched(int userId, String packageName) {
        PackageSetting ps = PackageCacheManager.getSetting(packageName);
        return ps != null && ps.isLaunched(userId);
    }

    public void setPackageHidden(int userId, String packageName, boolean hidden) {
        PackageSetting ps = PackageCacheManager.getSetting(packageName);
        if (ps != null && VUserManagerService.get().exists(userId)) {
            ps.setHidden(userId, hidden);
            mPersistenceLayer.save();
        }
    }

    public int getAppId(String packageName) {
        PackageSetting setting = PackageCacheManager.getSetting(packageName);
        return setting != null ? setting.appId : -1;
    }


    void restoreFactoryState() {
        VLog.w(TAG, "Warning: Recovering packages while preserving app data...");
        recoverPackagesFromDisk();
    }

    public void savePersistenceData() {
        mPersistenceLayer.save();
    }
}
