package com.lody.virtual.server.pm;

import android.os.Parcel;

import com.lody.virtual.helper.PersistenceLayer;
import com.lody.virtual.os.VEnvironment;
import com.lody.virtual.server.pm.parser.VPackage;

import java.util.Arrays;

/**
 * @author Lody
 */

class PackagePersistenceLayer extends PersistenceLayer {

    private static final char[] MAGIC = {'v', 'p', 'k', 'g'};
    private static final int VERSION_V3 = 3;
    private static final int CURRENT_VERSION = 4;

    private VAppManagerService mService;
    private int mLoadedVersion = CURRENT_VERSION;

    PackagePersistenceLayer(VAppManagerService service) {
        super(VEnvironment.getPackageListFile());
        mService = service;
    }

    @Override
    public int getCurrentVersion() {
        return CURRENT_VERSION;
    }

    @Override
    public void writeMagic(Parcel p) {
        p.writeCharArray(MAGIC);
    }

    @Override
    public boolean verifyMagic(Parcel p) {
        char[] magic = p.createCharArray();
        return Arrays.equals(magic, MAGIC);
    }


    @Override
    public void writePersistenceData(Parcel p) {
        synchronized (PackageCacheManager.PACKAGE_CACHE) {
            p.writeInt(PackageCacheManager.PACKAGE_CACHE.size());
            for (VPackage pkg : PackageCacheManager.PACKAGE_CACHE.values()) {
                PackageSetting ps = (PackageSetting) pkg.mExtras;
                ps.writeToParcel(p, 0);
            }
        }
    }

    @Override
    public void readPersistenceData(Parcel p) {
        int count = p.readInt();
        if (count <= 0 || count > 10000) {
            mLoadedVersion = CURRENT_VERSION;
            return;
        }
        boolean readTimestamps = mLoadedVersion >= CURRENT_VERSION;
        mLoadedVersion = CURRENT_VERSION;
        java.util.List<PackageSetting> settings = new java.util.ArrayList<>(count);
        while (count-- > 0) {
            try {
                PackageSetting setting = new PackageSetting(p, readTimestamps);
                settings.add(setting);
            } catch (Throwable t) {
                t.printStackTrace();
                break;
            }
        }
        for (PackageSetting setting : settings) {
            try {
                mService.loadPackage(setting);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }
    }

    @Override
    public boolean onVersionConflict(int fileVersion, int currentVersion) {
        if (fileVersion == VERSION_V3 && currentVersion == CURRENT_VERSION) {
            mLoadedVersion = fileVersion;
            return true;
        }
        return false;
    }

    @Override
    public void onPersistenceFileDamage() {
        getPersistenceFile().delete();
        java.io.File backup = new java.io.File(getPersistenceFile().getPath() + ".bak");
        if (backup.exists()) {
            backup.delete();
        }
        mService.recoverPackagesFromDisk();
    }
}
