package io.virtualapp.home.models;

import android.graphics.drawable.Drawable;

import com.lody.virtual.server.pm.parser.VPackage;

/**
 * @author Lody
 */

public class AppInfo {
    public String packageName;
    public String path;
    public boolean fastOpen;
    public Drawable icon;
    public CharSequence name;
    public int cloneCount;
    public VPackage.XposedModule xposedModule;

    public String versionName;
    public int versionCode;
    public boolean isCorrupted;
    public boolean isSplit;
    public String errorReason;
    public String stagedPath;
    public String uri;
}
