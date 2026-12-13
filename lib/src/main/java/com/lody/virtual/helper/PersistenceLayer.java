package com.lody.virtual.helper;

import android.os.Parcel;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * @author Lody
 */
public abstract class PersistenceLayer {

    private File mPersistenceFile;

    public PersistenceLayer(File persistenceFile) {
        this.mPersistenceFile = persistenceFile;
    }

    public final File getPersistenceFile() {
        return mPersistenceFile;
    }

    public abstract int getCurrentVersion();

    public void writeMagic(Parcel p) {
    }

    public boolean verifyMagic(Parcel p) {
        return true;
    }

    public abstract void writePersistenceData(Parcel p);

    public abstract void readPersistenceData(Parcel p);

    public boolean onVersionConflict(int fileVersion, int currentVersion) {
        return false;
    }

    public void onPersistenceFileDamage() {
    }

    public void save() {
        Parcel p = Parcel.obtain();
        FileOutputStream fos = null;
        File tempFile = new File(mPersistenceFile.getPath() + ".tmp");
        File backupFile = new File(mPersistenceFile.getPath() + ".bak");
        try {
            File parent = mPersistenceFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            writeMagic(p);
            p.writeInt(getCurrentVersion());
            writePersistenceData(p);
            fos = new FileOutputStream(tempFile);
            fos.write(p.marshall());
            fos.flush();
            try {
                fos.getFD().sync();
            } catch (Throwable ignored) {
            }
            fos.close();
            fos = null;

            if (mPersistenceFile.exists()) {
                if (backupFile.exists()) {
                    backupFile.delete();
                }
                if (!mPersistenceFile.renameTo(backupFile)) {
                    mPersistenceFile.delete();
                }
            }
            if (!tempFile.renameTo(mPersistenceFile)) {
                FileOutputStream directFos = new FileOutputStream(mPersistenceFile);
                directFos.write(p.marshall());
                directFos.flush();
                directFos.close();
                tempFile.delete();
            }
        } catch (Exception e) {
            e.printStackTrace();
            if (tempFile.exists()) {
                tempFile.delete();
            }
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (IOException ignored) {
                }
            }
            p.recycle();
        }
    }

    public void read() {
        File primary = mPersistenceFile;
        File backup = new File(mPersistenceFile.getPath() + ".bak");
        if (readFromFile(primary, !backup.exists())) {
            return;
        }
        if (backup.exists() && readFromFile(backup, true)) {
            backup.renameTo(primary);
        }
    }

    private boolean readFromFile(File file, boolean notifyDamage) {
        if (file == null || !file.exists() || !file.isFile()) {
            return false;
        }
        Parcel p = Parcel.obtain();
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(file);
            int fileLen = (int) file.length();
            if (fileLen <= 0) {
                throw new IOException("Empty persistence file: " + file);
            }
            byte[] bytes = new byte[fileLen];
            int total = 0;
            while (total < fileLen) {
                int len = fis.read(bytes, total, fileLen - total);
                if (len < 0) {
                    break;
                }
                total += len;
            }
            fis.close();
            fis = null;
            if (total != bytes.length) {
                throw new IOException("Unable to read Persistence file.");
            }
            p.unmarshall(bytes, 0, bytes.length);
            p.setDataPosition(0);
            if (!verifyMagic(p)) {
                if (notifyDamage) {
                    onPersistenceFileDamage();
                }
                throw new IOException("Invalid persistence file.");
            }
            int fileVersion = p.readInt();
            int currentVersion = getCurrentVersion();
            if (fileVersion != currentVersion) {
                if (!onVersionConflict(fileVersion, currentVersion)) {
                    if (notifyDamage) {
                        onPersistenceFileDamage();
                    }
                    throw new IOException("Unable to process the bad version persistence file.");
                }
            }
            readPersistenceData(p);
            return true;
        } catch (Exception e) {
            if (!(e instanceof FileNotFoundException)) {
                e.printStackTrace();
            }
            return false;
        } finally {
            if (fis != null) {
                try {
                    fis.close();
                } catch (IOException ignored) {
                }
            }
            p.recycle();
        }
    }
}
