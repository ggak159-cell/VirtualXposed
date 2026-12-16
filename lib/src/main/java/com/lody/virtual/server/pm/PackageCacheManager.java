package com.lody.virtual.server.pm;

import com.lody.virtual.helper.collection.ArrayMap;
import com.lody.virtual.server.pm.parser.PackageParserEx;
import com.lody.virtual.server.pm.parser.VPackage;

/**
 * @author Lody
 */

public class PackageCacheManager {

    static final ArrayMap<String, VPackage> PACKAGE_CACHE = new ArrayMap<>();

    public static int size() {
        synchronized (PackageCacheManager.class) {
            return PACKAGE_CACHE.size();
        }
    }

    public static void put(VPackage pkg, PackageSetting ps) {
        if (pkg == null) {
            return;
        }
        synchronized (PackageCacheManager.class) {
            if (ps != null) {
                PackageParserEx.initApplicationInfoBase(ps, pkg);
                pkg.mExtras = ps;
            }
            if (pkg.packageName != null) {
                PACKAGE_CACHE.put(pkg.packageName, pkg);
            }
            VPackageManagerService pm = VPackageManagerService.get();
            if (pm != null) {
                pm.analyzePackageLocked(pkg);
            }
        }
    }

    public static VPackage get(String packageName) {
        if (packageName == null) {
            return null;
        }
        synchronized (PackageCacheManager.class) {
            return PACKAGE_CACHE.get(packageName);
        }
    }

    public static PackageSetting getSetting(String packageName) {
        if (packageName == null) {
            return null;
        }
        synchronized (PackageCacheManager.class) {
            VPackage p = PACKAGE_CACHE.get(packageName);
            if (p != null && p.mExtras instanceof PackageSetting) {
                return (PackageSetting) p.mExtras;
            }
            return null;
        }
    }

    public static VPackage remove(String packageName) {
        if (packageName == null) {
            return null;
        }
        synchronized (PackageCacheManager.class) {
            VPackageManagerService pm = VPackageManagerService.get();
            if (pm != null) {
                pm.deletePackageLocked(packageName);
            }
            return PACKAGE_CACHE.remove(packageName);
        }
    }

    public static void resetForTesting() {
        synchronized (PackageCacheManager.class) {
            PACKAGE_CACHE.clear();
        }
    }
}
