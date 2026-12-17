package com.lody.virtual.server.accounts;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.ServiceInfo;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.os.Bundle;

import com.lody.virtual.server.pm.PackageCacheManager;
import com.lody.virtual.server.pm.PackageSetting;

public class RegisteredServicesParser {

    public XmlResourceParser getParser(Context context, ServiceInfo serviceInfo, String name) {
        if (context == null || serviceInfo == null || serviceInfo.applicationInfo == null || name == null) {
            return null;
        }
        Bundle meta = serviceInfo.metaData;
        if (meta != null) {
            int xmlId = meta.getInt(name);
            if (xmlId != 0) {
                try {
                    Resources resources = getResources(context, serviceInfo.applicationInfo);
                    return resources != null ? resources.getXml(xmlId) : null;
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }
        return null;
    }

    public Resources getResources(Context context, ApplicationInfo appInfo) throws Exception {
        if (context == null || appInfo == null || appInfo.packageName == null) {
            return null;
        }
        PackageSetting ps = PackageCacheManager.getSetting(appInfo.packageName);
        if (ps != null && ps.apkPath != null
                && mirror.android.content.res.AssetManager.ctor != null
                && mirror.android.content.res.AssetManager.addAssetPath != null) {
            try {
                AssetManager assets = mirror.android.content.res.AssetManager.ctor.newInstance();
                if (assets != null) {
                    mirror.android.content.res.AssetManager.addAssetPath.call(assets, ps.apkPath);
                    Resources hostRes = context.getResources();
                    if (hostRes != null) {
                        return new Resources(assets, hostRes.getDisplayMetrics(), hostRes.getConfiguration());
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            return context.getPackageManager() != null
                    ? context.getPackageManager().getResourcesForApplication(appInfo)
                    : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}