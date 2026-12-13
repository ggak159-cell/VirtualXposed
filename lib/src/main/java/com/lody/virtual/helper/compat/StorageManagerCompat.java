package com.lody.virtual.helper.compat;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

public class StorageManagerCompat {

    private StorageManagerCompat() {
    }

    public static String[] getAllPoints(Context context) {
        StorageManager manager = (StorageManager)
                context.getSystemService(Activity.STORAGE_SERVICE);
        if (manager == null) {
            return null;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            List<StorageVolume> volumes = manager.getStorageVolumes();
            if (volumes != null) {
                ArrayList<String> list = new ArrayList<>();
                for (StorageVolume vol : volumes) {
                    File dir = vol.getDirectory();
                    if (dir != null) {
                        list.add(dir.getAbsolutePath());
                    }
                }
                if (!list.isEmpty()) {
                    return list.toArray(new String[0]);
                }
            }
            return null;
        }
        String[] points = null;
        try {
            Method method = manager.getClass().getMethod("getVolumePaths");
            points = (String[]) method.invoke(manager);
        } catch (Exception e) {
            // Ignored on newer Android versions
        }
        return points;
    }

    public static boolean isMounted(Context context, String point) {
        if (point == null)
            return false;
        StorageManager manager = (StorageManager)
                context.getSystemService(Activity.STORAGE_SERVICE);
        try {
            Method method = manager.getClass().getMethod("getVolumeState", String.class);
            String state = (String) method.invoke(manager, point);
            return Environment.MEDIA_MOUNTED.equals(state);
        } catch (Exception e) {
            e.printStackTrace();
        }
        return false;
    }

    public static ArrayList<String> getMountedPoints(Context context) {
        StorageManager manager = (StorageManager)
                context.getSystemService(Activity.STORAGE_SERVICE);
        ArrayList<String> mountedPoints = new ArrayList<String>();
        try {
            Method getVolumePaths = manager.getClass().getMethod("getVolumePaths");
            String[] points = (String[]) getVolumePaths.invoke(manager);
            if (points != null && points.length > 0) {
                Method getVolumeState = manager.getClass().getMethod("getVolumeState", String.class);
                for (String point : points) {
                    String state = (String) getVolumeState.invoke(manager, point);
                    if (Environment.MEDIA_MOUNTED.equals(state))
                        mountedPoints.add(point);
                }
                return mountedPoints;
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }
}