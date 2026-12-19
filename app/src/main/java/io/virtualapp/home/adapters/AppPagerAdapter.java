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
import io.virtualapp.home.storage.StorageScanManager;

/**
 * @author Lody
 */
public class AppPagerAdapter extends FragmentPagerAdapter {
    private final List<String> titles = new ArrayList<>();
    private final List<File> dirs = new ArrayList<>();

    public AppPagerAdapter(FragmentManager fm) {
        super(fm);
        Context ctx = VApp.getApp();
        String cloneApps = (ctx != null) ? ctx.getString(R.string.clone_apps) : "Clone Apps";
        String storage = (ctx != null) ? ctx.getString(R.string.internal_shared_storage) : "Internal Shared Storage";
        titles.add(cloneApps);
        dirs.add(null);
        titles.add(storage);
        dirs.add(StorageScanManager.getPrimarySharedStorageRoot());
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
