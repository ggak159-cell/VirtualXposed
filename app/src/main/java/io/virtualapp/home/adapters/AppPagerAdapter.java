package io.virtualapp.home.adapters;

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentPagerAdapter;

import com.lody.virtual.helper.utils.Reflect;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.virtualapp.R;
import io.virtualapp.VApp;
import io.virtualapp.home.ListAppFragment;

/**
 * @author Lody
 */
public class AppPagerAdapter extends FragmentPagerAdapter {
    private List<String> titles = new ArrayList<>();
    private List<File> dirs = new ArrayList<>();

    public AppPagerAdapter(FragmentManager fm) {
        super(fm);
        Context ctx = VApp.getApp();
        titles.add(ctx.getResources().getString(R.string.clone_apps));
        dirs.add(null);
        Set<String> addedPaths = new HashSet<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            StorageManager storage = (StorageManager) ctx.getSystemService(Context.STORAGE_SERVICE);
            if (storage != null) {
                List<StorageVolume> volumes = storage.getStorageVolumes();
                if (volumes != null) {
                    for (StorageVolume volume : volumes) {
                        File dir = null;
                        String label = null;
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            dir = volume.getDirectory();
                            label = volume.getDescription(ctx);
                        } else {
                            try {
                                dir = Reflect.on(volume).call("getPathFile").get();
                            } catch (Throwable ignored) {
                                if (volume.isPrimary()) {
                                    dir = Environment.getExternalStorageDirectory();
                                }
                            }
                            try {
                                label = Reflect.on(volume).call("getUserLabel").get();
                            } catch (Throwable ignored) {
                                label = volume.getDescription(ctx);
                            }
                        }
                        if (label == null || label.isEmpty()) {
                            label = ctx.getResources().getString(R.string.external_storage);
                        }
                        if (dir != null && dir.isDirectory() && dir.listFiles() != null) {
                            String path = dir.getAbsolutePath();
                            if (addedPaths.add(path)) {
                                titles.add(label);
                                dirs.add(dir);
                            }
                        }
                    }
                }
            }
        } else {
            // Fallback: only support the default storage sources
            File storageDir = Environment.getExternalStorageDirectory();
            if (storageDir != null && storageDir.isDirectory() && storageDir.listFiles() != null) {
                titles.add(ctx.getResources().getString(R.string.external_storage));
                dirs.add(storageDir);
            }
        }
    }

    @Override
    public Fragment getItem(int position) {
        return ListAppFragment.newInstance(dirs.get(position));
    }

    @Override
    public int getCount() {
        return titles.size();
    }

    @Override
    public CharSequence getPageTitle(int position) {
        return titles.get(position);
    }
}
