package com.lody.virtual.server.pm.parser;

import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ConfigurationInfo;
import android.content.pm.FeatureInfo;
import android.content.pm.InstrumentationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.PermissionGroupInfo;
import android.content.pm.PermissionInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.content.res.AssetManager;
import android.content.res.XmlResourceParser;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcel;
import android.os.PatternMatcher;
import android.text.TextUtils;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.fixer.ComponentFixer;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.collection.ArrayMap;
import com.lody.virtual.helper.compat.PackageParserCompat;
import com.lody.virtual.helper.utils.FileUtils;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.os.VEnvironment;
import com.lody.virtual.server.pm.PackageSetting;
import com.lody.virtual.server.pm.PackageUserState;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import mirror.android.content.pm.ApplicationInfoL;
import mirror.android.content.pm.ApplicationInfoN;

/**
 * @author Lody
 */

public class PackageParserEx {

    private static final String TAG = PackageParserEx.class.getSimpleName();

    private static final ArrayMap<String, HostPackageLayout> sHostLayoutCache = new ArrayMap<>();

    private static final class HostPackageLayout {
        final String sourceDir;
        final String publicSourceDir;
        final String[] splitSourceDirs;
        final String[] splitPublicSourceDirs;
        final String[] sharedLibraryFiles;
        final String nativeLibraryDir;

        HostPackageLayout(ApplicationInfo hostInfo) {
            this.sourceDir = hostInfo.sourceDir;
            this.publicSourceDir = hostInfo.publicSourceDir;
            this.splitSourceDirs = hostInfo.splitSourceDirs != null ? hostInfo.splitSourceDirs.clone() : null;
            this.splitPublicSourceDirs = hostInfo.splitPublicSourceDirs != null ? hostInfo.splitPublicSourceDirs.clone() : null;
            this.sharedLibraryFiles = hostInfo.sharedLibraryFiles != null ? hostInfo.sharedLibraryFiles.clone() : new String[0];
            this.nativeLibraryDir = hostInfo.nativeLibraryDir;
        }
    }

    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";

    public static VPackage parsePackage(File packageFile) throws Throwable {
        Throwable parserError = null;
        try {
            PackageParser parser = PackageParserCompat.createParser(packageFile);
            if (parser != null) {
                PackageParser.Package p = PackageParserCompat.parsePackage(parser, packageFile, 0);
                if (p != null) {
                    if (p.requestedPermissions != null
                            && p.requestedPermissions.contains("android.permission.FAKE_PACKAGE_SIGNATURE")
                            && p.mAppMetaData != null
                            && p.mAppMetaData.containsKey("fake-signature")) {
                        String sig = p.mAppMetaData.getString("fake-signature");
                        p.mSignatures = new Signature[]{new Signature(sig)};
                        VLog.d(TAG, "Using fake-signature feature on : " + p.packageName);
                    } else {
                        try {
                            PackageParserCompat.collectCertificates(parser, p, PackageParser.PARSE_IS_SYSTEM, true);
                        } catch (Throwable certErr) {
                            VLog.w(TAG, "collectCertificates fallback for " + packageFile + ": " + certErr.getMessage());
                        }
                    }
                    VPackage parsed = buildPackageCache(p, packageFile);
                    com.lody.virtual.helper.SubsystemState.markInitialized(
                            com.lody.virtual.helper.SubsystemState.Subsystem.PACKAGE_PARSER,
                            "PackageParser",
                            "Parsed " + parsed.packageName);
                    return parsed;
                }
            }
        } catch (Throwable e) {
            parserError = e;
            VLog.w(TAG, "PackageParser failed, using PackageManager archive + XML fallback: " + e.getMessage());
        }
        VPackage fallback = parsePackageArchiveFallback(packageFile);
        if (fallback == null) {
            com.lody.virtual.helper.SubsystemState.markFailed(
                    com.lody.virtual.helper.SubsystemState.Subsystem.PACKAGE_PARSER,
                    "PackageParserEx",
                    "Failed to parse APK " + packageFile);
            Diagnostics.record(Diagnostics.PACKAGE_PARSE_FAILED,
                    "Failed to parse APK via PackageParser and archive fallback: " + packageFile, parserError);
        } else {
            com.lody.virtual.helper.SubsystemState.markInitialized(
                    com.lody.virtual.helper.SubsystemState.Subsystem.PACKAGE_PARSER,
                    "PackageArchiveFallback",
                    "Parsed " + fallback.packageName + " via archive + manifest XML fallback.");
        }
        return fallback;
    }

    private static VPackage parsePackageArchiveFallback(File packageFile) {
        PackageManager pm = VirtualCore.get().getUnHookPackageManager();
        if (pm == null || packageFile == null) {
            return null;
        }
        int flags = PackageManager.GET_ACTIVITIES
                | PackageManager.GET_SERVICES
                | PackageManager.GET_RECEIVERS
                | PackageManager.GET_PROVIDERS
                | PackageManager.GET_META_DATA
                | PackageManager.GET_PERMISSIONS
                | PackageManager.GET_SIGNATURES
                | PackageManager.GET_INSTRUMENTATION
                | PackageManager.GET_CONFIGURATIONS;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            flags |= PackageManager.GET_SIGNING_CERTIFICATES;
        }
        PackageInfo pkgInfo = pm.getPackageArchiveInfo(packageFile.getAbsolutePath(), flags);
        if (pkgInfo == null || pkgInfo.applicationInfo == null) {
            return null;
        }
        pkgInfo.applicationInfo.sourceDir = packageFile.getAbsolutePath();
        pkgInfo.applicationInfo.publicSourceDir = packageFile.getAbsolutePath();

        VPackage cache = new VPackage();
        cache.packageName = pkgInfo.packageName;
        cache.applicationInfo = pkgInfo.applicationInfo;
        cache.mAppMetaData = pkgInfo.applicationInfo.metaData;
        cache.mVersionName = pkgInfo.versionName;
        cache.mVersionCode = pkgInfo.versionCode;
        cache.mSharedUserId = pkgInfo.sharedUserId;
        cache.mSharedUserLabel = pkgInfo.sharedUserLabel;
        cache.mSignatures = extractArchiveSignatures(pkgInfo);
        cache.activities = new ArrayList<>();
        cache.services = new ArrayList<>();
        cache.receivers = new ArrayList<>();
        cache.providers = new ArrayList<>();
        cache.instrumentation = new ArrayList<>();
        cache.permissions = new ArrayList<>();
        cache.permissionGroups = new ArrayList<>();
        cache.requestedPermissions = new ArrayList<>();

        if (pkgInfo.requestedPermissions != null) {
            for (String perm : pkgInfo.requestedPermissions) {
                cache.requestedPermissions.add(perm);
            }
        }
        if (pkgInfo.activities != null) {
            for (ActivityInfo info : pkgInfo.activities) {
                VPackage.ActivityComponent comp = new VPackage.ActivityComponent(info);
                cache.activities.add(comp);
            }
        }
        if (pkgInfo.services != null) {
            for (ServiceInfo info : pkgInfo.services) {
                VPackage.ServiceComponent comp = new VPackage.ServiceComponent(info);
                cache.services.add(comp);
            }
        }
        if (pkgInfo.receivers != null) {
            for (ActivityInfo info : pkgInfo.receivers) {
                VPackage.ActivityComponent comp = new VPackage.ActivityComponent(info);
                cache.receivers.add(comp);
            }
        }
        if (pkgInfo.providers != null) {
            for (ProviderInfo info : pkgInfo.providers) {
                VPackage.ProviderComponent comp = new VPackage.ProviderComponent(info);
                cache.providers.add(comp);
            }
        }
        if (pkgInfo.instrumentation != null) {
            for (InstrumentationInfo info : pkgInfo.instrumentation) {
                VPackage.InstrumentationComponent comp = new VPackage.InstrumentationComponent(info);
                cache.instrumentation.add(comp);
            }
        }
        if (pkgInfo.configPreferences != null) {
            cache.configPreferences = new ArrayList<>();
            for (ConfigurationInfo ci : pkgInfo.configPreferences) {
                cache.configPreferences.add(ci);
            }
        }
        if (pkgInfo.reqFeatures != null) {
            cache.reqFeatures = new ArrayList<>();
            for (FeatureInfo fi : pkgInfo.reqFeatures) {
                cache.reqFeatures.add(fi);
            }
        }
        populateManifestFromApk(cache, packageFile);
        addOwner(cache);
        injectXposedModuleInfo(cache);
        return cache;
    }

    private static Signature[] extractArchiveSignatures(PackageInfo pkgInfo) {
        if (pkgInfo == null) {
            return null;
        }
        if (pkgInfo.signatures != null && pkgInfo.signatures.length > 0) {
            return pkgInfo.signatures;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && pkgInfo.signingInfo != null) {
            SigningInfo signingInfo = pkgInfo.signingInfo;
            Signature[] signers = signingInfo.getApkContentsSigners();
            if (signers != null && signers.length > 0) {
                return signers;
            }
            return signingInfo.getSigningCertificateHistory();
        }
        return null;
    }

    private static void populateManifestFromApk(VPackage cache, File packageFile) {
        if (cache == null || packageFile == null || mirror.android.content.res.AssetManager.ctor == null) {
            return;
        }
        AssetManager assets = null;
        XmlResourceParser parser = null;
        try {
            assets = mirror.android.content.res.AssetManager.ctor.newInstance();
            if (assets == null) {
                return;
            }
            Integer cookie = mirror.android.content.res.AssetManager.addAssetPath != null
                    ? mirror.android.content.res.AssetManager.addAssetPath.call(assets, packageFile.getAbsolutePath())
                    : null;
            if (cookie != null && cookie > 0) {
                parser = assets.openXmlResourceParser(cookie, "AndroidManifest.xml");
            } else {
                parser = assets.openXmlResourceParser("AndroidManifest.xml");
            }
            parseManifestXml(cache, parser);
        } catch (Throwable e) {
            VLog.w(TAG, "Manifest XML fallback parse failed for " + packageFile + ": " + e.getMessage());
        } finally {
            if (parser != null) {
                try {
                    parser.close();
                } catch (Throwable ignored) {
                }
            }
            if (assets != null) {
                try {
                    assets.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static void parseManifestXml(VPackage cache, XmlPullParser parser) throws Exception {
        if (cache == null || parser == null) {
            return;
        }
        String pkgName = cache.packageName;
        Map<String, VPackage.ActivityComponent> activityMap = new HashMap<>();
        for (VPackage.ActivityComponent c : cache.activities) {
            String key = ComponentFixer.fixComponentClassName(pkgName, c.className);
            if (key != null) {
                activityMap.put(key, c);
            }
        }
        Map<String, VPackage.ActivityComponent> receiverMap = new HashMap<>();
        for (VPackage.ActivityComponent c : cache.receivers) {
            String key = ComponentFixer.fixComponentClassName(pkgName, c.className);
            if (key != null) {
                receiverMap.put(key, c);
            }
        }
        Map<String, VPackage.ServiceComponent> serviceMap = new HashMap<>();
        for (VPackage.ServiceComponent c : cache.services) {
            String key = ComponentFixer.fixComponentClassName(pkgName, c.className);
            if (key != null) {
                serviceMap.put(key, c);
            }
        }
        Map<String, VPackage.ProviderComponent> providerMap = new HashMap<>();
        for (VPackage.ProviderComponent c : cache.providers) {
            String key = ComponentFixer.fixComponentClassName(pkgName, c.className);
            if (key != null) {
                providerMap.put(key, c);
            }
        }

        String currentCompTag = null;
        String currentCompName = null;
        String currentTargetActivity = null;
        boolean inApplication = false;
        IntentFilter currentFilter = null;
        boolean currentHasDefault = false;

        int eventType = parser.getEventType();
        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.START_TAG) {
                String tag = parser.getName();
                if ("manifest".equals(tag)) {
                    if (TextUtils.isEmpty(pkgName)) {
                        pkgName = parser.getAttributeValue(null, "package");
                        cache.packageName = pkgName;
                    }
                } else if ("application".equals(tag)) {
                    inApplication = true;
                } else if (inApplication && currentCompTag == null && "meta-data".equals(tag)) {
                    String metaName = parser.getAttributeValue(ANDROID_NS, "name");
                    if (!TextUtils.isEmpty(metaName)) {
                        if (cache.mAppMetaData == null) {
                            cache.mAppMetaData = new Bundle();
                        }
                        if (!cache.mAppMetaData.containsKey(metaName)) {
                            String rawValue = parser.getAttributeValue(ANDROID_NS, "value");
                            if (rawValue != null) {
                                cache.mAppMetaData.putString(metaName, rawValue);
                            }
                        }
                    }
                } else if ("activity".equals(tag) || "activity-alias".equals(tag)
                        || "service".equals(tag) || "receiver".equals(tag) || "provider".equals(tag)) {
                    currentCompTag = tag;
                    currentCompName = ComponentFixer.fixComponentClassName(
                            pkgName, parser.getAttributeValue(ANDROID_NS, "name"));
                    currentTargetActivity = "activity-alias".equals(tag)
                            ? ComponentFixer.fixComponentClassName(
                            pkgName, parser.getAttributeValue(ANDROID_NS, "targetActivity"))
                            : null;
                    if (currentTargetActivity != null && currentCompName != null) {
                        VPackage.ActivityComponent aliasComp = activityMap.get(currentCompName);
                        if (aliasComp != null && aliasComp.info != null && TextUtils.isEmpty(aliasComp.info.targetActivity)) {
                            aliasComp.info.targetActivity = currentTargetActivity;
                        }
                    }
                } else if ("intent-filter".equals(tag) && currentCompTag != null) {
                    currentFilter = new IntentFilter();
                    currentHasDefault = false;
                    String prio = parser.getAttributeValue(ANDROID_NS, "priority");
                    if (!TextUtils.isEmpty(prio)) {
                        try {
                            currentFilter.setPriority(Integer.parseInt(prio));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                } else if (currentFilter != null) {
                    if ("action".equals(tag)) {
                        String action = parser.getAttributeValue(ANDROID_NS, "name");
                        if (!TextUtils.isEmpty(action)) {
                            currentFilter.addAction(action);
                        }
                    } else if ("category".equals(tag)) {
                        String category = parser.getAttributeValue(ANDROID_NS, "name");
                        if (!TextUtils.isEmpty(category)) {
                            currentFilter.addCategory(category);
                            if (Intent.CATEGORY_DEFAULT.equals(category)) {
                                currentHasDefault = true;
                            }
                        }
                    } else if ("data".equals(tag)) {
                        String scheme = parser.getAttributeValue(ANDROID_NS, "scheme");
                        String host = parser.getAttributeValue(ANDROID_NS, "host");
                        String port = parser.getAttributeValue(ANDROID_NS, "port");
                        String path = parser.getAttributeValue(ANDROID_NS, "path");
                        String pathPrefix = parser.getAttributeValue(ANDROID_NS, "pathPrefix");
                        String pathPattern = parser.getAttributeValue(ANDROID_NS, "pathPattern");
                        String mimeType = parser.getAttributeValue(ANDROID_NS, "mimeType");
                        if (!TextUtils.isEmpty(scheme)) {
                            currentFilter.addDataScheme(scheme);
                        }
                        if (!TextUtils.isEmpty(host)) {
                            currentFilter.addDataAuthority(host, !TextUtils.isEmpty(port) ? port : null);
                        }
                        if (!TextUtils.isEmpty(path)) {
                            currentFilter.addDataPath(path, PatternMatcher.PATTERN_LITERAL);
                        }
                        if (!TextUtils.isEmpty(pathPrefix)) {
                            currentFilter.addDataPath(pathPrefix, PatternMatcher.PATTERN_PREFIX);
                        }
                        if (!TextUtils.isEmpty(pathPattern)) {
                            currentFilter.addDataPath(pathPattern, PatternMatcher.PATTERN_SIMPLE_GLOB);
                        }
                        if (!TextUtils.isEmpty(mimeType)) {
                            try {
                                currentFilter.addDataType(mimeType);
                            } catch (IntentFilter.MalformedMimeTypeException e) {
                                VLog.w(TAG, "Ignoring malformed mimeType '" + mimeType + "': " + e.getMessage());
                            }
                        }
                    }
                }
            } else if (eventType == XmlPullParser.END_TAG) {
                String tag = parser.getName();
                if ("intent-filter".equals(tag) && currentFilter != null) {
                    if ("activity".equals(currentCompTag) || "activity-alias".equals(currentCompTag)) {
                        VPackage.ActivityComponent comp = currentCompName != null ? activityMap.get(currentCompName) : null;
                        if (comp == null && currentTargetActivity != null) {
                            comp = activityMap.get(currentTargetActivity);
                        }
                        if (comp != null) {
                            if (comp.intents == null) {
                                comp.intents = new ArrayList<>();
                            }
                            VPackage.ActivityIntentInfo ii = new VPackage.ActivityIntentInfo(currentFilter, currentHasDefault);
                            ii.activity = comp;
                            comp.intents.add(ii);
                        }
                    } else if ("receiver".equals(currentCompTag)) {
                        VPackage.ActivityComponent comp = currentCompName != null ? receiverMap.get(currentCompName) : null;
                        if (comp != null) {
                            if (comp.intents == null) {
                                comp.intents = new ArrayList<>();
                            }
                            VPackage.ActivityIntentInfo ii = new VPackage.ActivityIntentInfo(currentFilter, currentHasDefault);
                            ii.activity = comp;
                            comp.intents.add(ii);
                        }
                    } else if ("service".equals(currentCompTag)) {
                        VPackage.ServiceComponent comp = currentCompName != null ? serviceMap.get(currentCompName) : null;
                        if (comp != null) {
                            if (comp.intents == null) {
                                comp.intents = new ArrayList<>();
                            }
                            VPackage.ServiceIntentInfo ii = new VPackage.ServiceIntentInfo(currentFilter, currentHasDefault);
                            ii.service = comp;
                            comp.intents.add(ii);
                        }
                    } else if ("provider".equals(currentCompTag)) {
                        VPackage.ProviderComponent comp = currentCompName != null ? providerMap.get(currentCompName) : null;
                        if (comp != null) {
                            if (comp.intents == null) {
                                comp.intents = new ArrayList<>();
                            }
                            VPackage.ProviderIntentInfo ii = new VPackage.ProviderIntentInfo(currentFilter, currentHasDefault);
                            ii.provider = comp;
                            comp.intents.add(ii);
                        }
                    }
                    currentFilter = null;
                    currentHasDefault = false;
                } else if (tag != null && tag.equals(currentCompTag)) {
                    currentCompTag = null;
                    currentCompName = null;
                    currentTargetActivity = null;
                } else if ("application".equals(tag)) {
                    inApplication = false;
                }
            }
            eventType = parser.next();
        }
    }

    public static VPackage readPackageCache(String packageName) {
        Parcel p = Parcel.obtain();
        try {
            File cacheFile = VEnvironment.getPackageCacheFile(packageName);
            FileInputStream is = new FileInputStream(cacheFile);
            byte[] bytes = FileUtils.toByteArray(is);
            is.close();
            p.unmarshall(bytes, 0, bytes.length);
            p.setDataPosition(0);
            if (p.readInt() != 4) {
                throw new IllegalStateException("Invalid version.");
            }
            VPackage pkg = new VPackage(p);
            addOwner(pkg);
            return pkg;
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            p.recycle();
        }
        return null;
    }

    public static void readSignature(VPackage pkg) {
        File signatureFile = VEnvironment.getSignatureFile(pkg.packageName);
        if (!signatureFile.exists()) {
            return;
        }
        Parcel p = Parcel.obtain();
        try {
            FileInputStream fis = new FileInputStream(signatureFile);
            byte[] bytes = FileUtils.toByteArray(fis);
            fis.close();
            p.unmarshall(bytes, 0, bytes.length);
            p.setDataPosition(0);
            pkg.mSignatures = p.createTypedArray(Signature.CREATOR);
        } catch (IOException e) {
            e.printStackTrace();
        } finally {
            p.recycle();
        }
    }

    public static void savePackageCache(VPackage pkg) {
        final String packageName = pkg.packageName;
        Parcel p = Parcel.obtain();
        try {
            p.writeInt(4);
            pkg.writeToParcel(p, 0);
            FileOutputStream fos = new FileOutputStream(VEnvironment.getPackageCacheFile(packageName));
            fos.write(p.marshall());
            fos.close();
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            p.recycle();
        }
        Signature[] signatures = pkg.mSignatures;
        if (signatures != null) {
            File signatureFile = VEnvironment.getSignatureFile(packageName);
            if (signatureFile.exists() && !signatureFile.delete()) {
                VLog.w(TAG, "Unable to delete the signatures of " + packageName);
            }
            p = Parcel.obtain();
            try {
                p.writeTypedArray(signatures, 0);
                FileUtils.writeParcelToFile(p, signatureFile);
            } catch (IOException e) {
                e.printStackTrace();
            } finally {
                p.recycle();
            }
        }
    }

    private static VPackage buildPackageCache(PackageParser.Package p, File packageFile) {
        VPackage cache = new VPackage();
        cache.activities = new ArrayList<>(p.activities != null ? p.activities.size() : 0);
        cache.services = new ArrayList<>(p.services != null ? p.services.size() : 0);
        cache.receivers = new ArrayList<>(p.receivers != null ? p.receivers.size() : 0);
        cache.providers = new ArrayList<>(p.providers != null ? p.providers.size() : 0);
        cache.instrumentation = new ArrayList<>(p.instrumentation != null ? p.instrumentation.size() : 0);
        cache.permissions = new ArrayList<>(p.permissions != null ? p.permissions.size() : 0);
        cache.permissionGroups = new ArrayList<>(p.permissionGroups != null ? p.permissionGroups.size() : 0);

        if (p.activities != null) {
            for (PackageParser.Activity activity : p.activities) {
                if (activity.info == null) {
                    activity.info = PackageParserCompat.generateActivityInfo(activity, 0);
                }
                cache.activities.add(new VPackage.ActivityComponent(activity));
            }
        }
        if (p.services != null) {
            for (PackageParser.Service service : p.services) {
                if (service.info == null) {
                    service.info = PackageParserCompat.generateServiceInfo(service, 0);
                }
                cache.services.add(new VPackage.ServiceComponent(service));
            }
        }
        if (p.receivers != null) {
            for (PackageParser.Activity receiver : p.receivers) {
                if (receiver.info == null) {
                    receiver.info = PackageParserCompat.generateActivityInfo(receiver, 0);
                }
                cache.receivers.add(new VPackage.ActivityComponent(receiver));
            }
        }
        if (p.providers != null) {
            for (PackageParser.Provider provider : p.providers) {
                if (provider.info == null) {
                    provider.info = PackageParserCompat.generateProviderInfo(provider, 0);
                }
                cache.providers.add(new VPackage.ProviderComponent(provider));
            }
        }
        if (p.instrumentation != null) {
            for (PackageParser.Instrumentation instrumentation : p.instrumentation) {
                cache.instrumentation.add(new VPackage.InstrumentationComponent(instrumentation));
            }
        }
        cache.requestedPermissions = new ArrayList<>(p.requestedPermissions != null ? p.requestedPermissions.size() : 0);
        if (p.requestedPermissions != null) {
            cache.requestedPermissions.addAll(p.requestedPermissions);
        }
        if (mirror.android.content.pm.PackageParser.Package.protectedBroadcasts != null) {
            List<String> protectedBroadcasts = mirror.android.content.pm.PackageParser.Package.protectedBroadcasts.get(p);
            if (protectedBroadcasts != null) {
                cache.protectedBroadcasts = new ArrayList<>(protectedBroadcasts);
                cache.protectedBroadcasts.addAll(protectedBroadcasts);
            }
        }
        cache.applicationInfo = p.applicationInfo;
        if (cache.applicationInfo != null && p.applicationInfo != null) {
            cache.applicationInfo.sharedLibraryFiles = p.applicationInfo.sharedLibraryFiles;
        }
        cache.mSignatures = extractSignatures(p, packageFile);
        cache.mAppMetaData = p.mAppMetaData;
        cache.packageName = p.packageName;
        cache.mPreferredOrder = p.mPreferredOrder;
        cache.mVersionName = p.mVersionName;
        cache.mSharedUserId = p.mSharedUserId;
        cache.mSharedUserLabel = p.mSharedUserLabel;
        cache.usesLibraries = p.usesLibraries;
        cache.mVersionCode = p.mVersionCode;
        cache.configPreferences = p.configPreferences;
        cache.reqFeatures = p.reqFeatures;
        addOwner(cache);
        injectXposedModuleInfo(cache);
        return cache;
    }

    private static Signature[] extractSignatures(PackageParser.Package p, File packageFile) {
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                Object signingDetails = com.lody.virtual.helper.utils.Reflect.on(p).get("mSigningDetails");
                if (signingDetails != null) {
                    try {
                        Signature[] sigs = com.lody.virtual.helper.utils.Reflect.on(signingDetails).get("signatures");
                        if (sigs != null) {
                            return sigs;
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        Signature[] sigs = com.lody.virtual.helper.utils.Reflect.on(signingDetails).call("getSignatures").get();
                        if (sigs != null) {
                            return sigs;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            Signature[] legacy = com.lody.virtual.helper.utils.Reflect.on(p).get("mSignatures");
            if (legacy != null) {
                return legacy;
            }
        } catch (Throwable ignored) {
        }
        if (packageFile != null) {
            try {
                int sigFlags = PackageManager.GET_SIGNATURES;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    sigFlags |= PackageManager.GET_SIGNING_CERTIFICATES;
                }
                PackageInfo archiveInfo = VirtualCore.get().getUnHookPackageManager()
                        .getPackageArchiveInfo(packageFile.getAbsolutePath(), sigFlags);
                Signature[] archiveSigs = extractArchiveSignatures(archiveInfo);
                if (archiveSigs != null) {
                    return archiveSigs;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void injectXposedModuleInfo(VPackage vPackage) {

        if (vPackage.mAppMetaData == null || !vPackage.mAppMetaData.containsKey("xposedmodule"))
            return;

        VPackage.XposedModule module = new VPackage.XposedModule();
        Object descriptionRaw = vPackage.mAppMetaData.get("xposeddescription");
        String descriptionTmp = null;
        if (descriptionRaw instanceof String) {
            descriptionTmp = ((String) descriptionRaw).trim();
        } else if (descriptionRaw instanceof Integer) {
            try {
                int resId = (Integer) descriptionRaw;
                if (resId != 0)
                    descriptionTmp = VirtualCore.getPM().getResourcesForApplication(vPackage.applicationInfo).getString(resId).trim();
            } catch (Exception ignored) {
            }
        }
        module.desc = (descriptionTmp != null) ? descriptionTmp : "";
        Object minVersionRaw = vPackage.mAppMetaData.get("xposedminversion");
        if (minVersionRaw instanceof Integer) {
            module.minVersion = (Integer) minVersionRaw;
        } else if (minVersionRaw instanceof String) {
            module.minVersion = extractIntPart((String) minVersionRaw);
        } else {
            module.minVersion = 0;
        }

        vPackage.xposedModule = module;

    }

    private static int extractIntPart(String str) {
        int result = 0, length = str.length();
        for (int offset = 0; offset < length; offset++) {
            char c = str.charAt(offset);
            if ('0' <= c && c <= '9')
                result = result * 10 + (c - '0');
            else
                break;
        }
        return result;
    }

    public static void initApplicationInfoBase(PackageSetting ps, VPackage p) {
        if (p == null || p.applicationInfo == null) {
            return;
        }
        ApplicationInfo ai = p.applicationInfo;
        ai.flags |= ApplicationInfo.FLAG_HAS_CODE;
        if (TextUtils.isEmpty(ai.processName)) {
            ai.processName = ai.packageName;
        }
        ai.enabled = true;
        ai.nativeLibraryDir = ps.libPath;
        ai.uid = ps.appId;
        ai.name = ComponentFixer.fixComponentClassName(ps.packageName, ai.name);
        ai.publicSourceDir = ps.apkPath;
        ai.sourceDir = ps.apkPath;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            ai.splitSourceDirs = discoverSiblingSplitApks(ps.apkPath);
            ai.splitPublicSourceDirs = ai.splitSourceDirs;
            if (ApplicationInfoL.scanSourceDir != null) {
                ApplicationInfoL.scanSourceDir.set(ai, ai.dataDir);
            }
            if (ApplicationInfoL.scanPublicSourceDir != null) {
                ApplicationInfoL.scanPublicSourceDir.set(ai, ai.dataDir);
            }
            if (ApplicationInfoL.primaryCpuAbi != null) {
                String hostPrimaryCpuAbi = ApplicationInfoL.primaryCpuAbi.get(VirtualCore.get().getContext().getApplicationInfo());
                ApplicationInfoL.primaryCpuAbi.set(ai, hostPrimaryCpuAbi);
            }
        }

        if (ps.dependSystem) {
            HostPackageLayout hostLayout;
            synchronized (sHostLayoutCache) {
                hostLayout = sHostLayoutCache.get(ps.packageName);
            }
            if (hostLayout == null) {
                PackageManager hostPM = VirtualCore.get().getUnHookPackageManager();
                if (hostPM != null) {
                    try {
                        ApplicationInfo hostInfo = hostPM.getApplicationInfo(
                                ps.packageName, PackageManager.GET_SHARED_LIBRARY_FILES | PackageManager.GET_META_DATA);
                        if (hostInfo != null) {
                            hostLayout = new HostPackageLayout(hostInfo);
                            synchronized (sHostLayoutCache) {
                                sHostLayoutCache.put(ps.packageName, hostLayout);
                            }
                        }
                    } catch (PackageManager.NameNotFoundException e) {
                        VLog.w(TAG, "Host ApplicationInfo lookup failed for %s: %s", ps.packageName, e.getMessage());
                    }
                }
            }
            if (hostLayout != null) {
                applyHostLayout(ai, hostLayout);
            }
        }
    }

    private static String[] discoverSiblingSplitApks(String baseApkPath) {
        if (baseApkPath == null) {
            return null;
        }
        File baseFile = new File(baseApkPath);
        File parent = baseFile.getParentFile();
        if (parent == null || !parent.isDirectory() || !"base.apk".equals(baseFile.getName())) {
            return null;
        }
        File[] children = parent.listFiles();
        if (children == null || children.length == 0) {
            return null;
        }
        List<String> splits = new ArrayList<>();
        for (File child : children) {
            String name = child.getName();
            if (child.isFile() && !"base.apk".equals(name) && name.startsWith("split_") && name.endsWith(".apk")) {
                splits.add(child.getPath());
            }
        }
        return splits.isEmpty() ? null : splits.toArray(new String[0]);
    }

    private static void applyHostLayout(ApplicationInfo ai, HostPackageLayout hostLayout) {
        if (ai == null || hostLayout == null) {
            return;
        }
        if (hostLayout.sourceDir != null && new File(hostLayout.sourceDir).exists()) {
            ai.sourceDir = hostLayout.sourceDir;
            ai.publicSourceDir = hostLayout.publicSourceDir != null ? hostLayout.publicSourceDir : hostLayout.sourceDir;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            if (hostLayout.splitSourceDirs != null && hostLayout.splitSourceDirs.length > 0) {
                ai.splitSourceDirs = hostLayout.splitSourceDirs.clone();
                ai.splitPublicSourceDirs = hostLayout.splitPublicSourceDirs != null
                        ? hostLayout.splitPublicSourceDirs.clone()
                        : hostLayout.splitSourceDirs.clone();
            }
        }
        if (hostLayout.sharedLibraryFiles != null) {
            ai.sharedLibraryFiles = hostLayout.sharedLibraryFiles.clone();
        }
        if ((ai.nativeLibraryDir == null || !hasNativeLibraries(ai.nativeLibraryDir))
                && hostLayout.nativeLibraryDir != null && new File(hostLayout.nativeLibraryDir).isDirectory()) {
            ai.nativeLibraryDir = hostLayout.nativeLibraryDir;
        }
    }

    public static void applyHostSplitAndLibraryInfo(ApplicationInfo ai, ApplicationInfo hostInfo) {
        if (ai == null || hostInfo == null) {
            return;
        }
        applyHostLayout(ai, new HostPackageLayout(hostInfo));
    }

    private static boolean hasNativeLibraries(String dirPath) {
        if (dirPath == null || dirPath.isEmpty()) {
            return false;
        }
        File dir = new File(dirPath);
        if (!dir.isDirectory()) {
            return false;
        }
        String[] files = dir.list();
        return files != null && files.length > 0;
    }

    private static void initApplicationAsUser(ApplicationInfo ai, int userId) {
        ai.dataDir = VEnvironment.getDataUserPackageDirectory(userId, ai.packageName).getPath();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            if (ApplicationInfoL.scanSourceDir != null) {
                ApplicationInfoL.scanSourceDir.set(ai, ai.dataDir);
            }
            if (ApplicationInfoL.scanPublicSourceDir != null) {
                ApplicationInfoL.scanPublicSourceDir.set(ai, ai.dataDir);
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if (Build.VERSION.SDK_INT < 26) {
                if (ApplicationInfoN.deviceEncryptedDataDir != null) {
                    ApplicationInfoN.deviceEncryptedDataDir.set(ai, ai.dataDir);
                }
                if (ApplicationInfoN.credentialEncryptedDataDir != null) {
                    ApplicationInfoN.credentialEncryptedDataDir.set(ai, ai.dataDir);
                }
            }
            if (ApplicationInfoN.deviceProtectedDataDir != null) {
                ApplicationInfoN.deviceProtectedDataDir.set(ai, ai.dataDir);
            }
            if (ApplicationInfoN.credentialProtectedDataDir != null) {
                ApplicationInfoN.credentialProtectedDataDir.set(ai, ai.dataDir);
            }
        }
    }

    private static void addOwner(VPackage p) {
        for (VPackage.ActivityComponent activity : p.activities) {
            activity.owner = p;
            for (VPackage.ActivityIntentInfo info : activity.intents) {
                info.activity = activity;
            }
        }
        for (VPackage.ServiceComponent service : p.services) {
            service.owner = p;
            for (VPackage.ServiceIntentInfo info : service.intents) {
                info.service = service;
            }
        }
        for (VPackage.ActivityComponent receiver : p.receivers) {
            receiver.owner = p;
            for (VPackage.ActivityIntentInfo info : receiver.intents) {
                info.activity = receiver;
            }
        }
        for (VPackage.ProviderComponent provider : p.providers) {
            provider.owner = p;
            for (VPackage.ProviderIntentInfo info : provider.intents) {
                info.provider = provider;
            }
        }
        for (VPackage.InstrumentationComponent instrumentation : p.instrumentation) {
            instrumentation.owner = p;
        }
        for (VPackage.PermissionComponent permission : p.permissions) {
            permission.owner = p;
        }
        for (VPackage.PermissionGroupComponent group : p.permissionGroups) {
            group.owner = p;
        }
    }

    public static PackageInfo generatePackageInfo(VPackage p, int flags, long firstInstallTime, long lastUpdateTime, PackageUserState state, int userId) {
        if (!checkUseInstalledOrHidden(state, flags)) {
            return null;
        }
        if (p.mSignatures == null) {
            readSignature(p);
        }
        PackageInfo pi = new PackageInfo();
        pi.packageName = p.packageName;
        pi.versionCode = p.mVersionCode;
        pi.sharedUserLabel = p.mSharedUserLabel;
        pi.versionName = p.mVersionName;
        pi.sharedUserId = p.mSharedUserId;
        pi.sharedUserLabel = p.mSharedUserLabel;
        pi.applicationInfo = generateApplicationInfo(p, flags, state, userId);
        pi.firstInstallTime = firstInstallTime;
        pi.lastUpdateTime = lastUpdateTime;
        if (p.requestedPermissions != null && !p.requestedPermissions.isEmpty()) {
            String[] requestedPermissions = new String[p.requestedPermissions.size()];
            p.requestedPermissions.toArray(requestedPermissions);
            pi.requestedPermissions = requestedPermissions;
        }
        if ((flags & PackageManager.GET_GIDS) != 0) {
            pi.gids = PackageParserCompat.GIDS;
        }
        if ((flags & PackageManager.GET_CONFIGURATIONS) != 0) {
            int N = p.configPreferences != null ? p.configPreferences.size() : 0;
            if (N > 0) {
                pi.configPreferences = new ConfigurationInfo[N];
                p.configPreferences.toArray(pi.configPreferences);
            }
            N = p.reqFeatures != null ? p.reqFeatures.size() : 0;
            if (N > 0) {
                pi.reqFeatures = new FeatureInfo[N];
                p.reqFeatures.toArray(pi.reqFeatures);
            }
        }
        if ((flags & PackageManager.GET_ACTIVITIES) != 0) {
            final int N = p.activities.size();
            if (N > 0) {
                int num = 0;
                final ActivityInfo[] res = new ActivityInfo[N];
                for (int i = 0; i < N; i++) {
                    final VPackage.ActivityComponent a = p.activities.get(i);
                    res[num++] = generateActivityInfo(a, flags, state, userId);
                }
                pi.activities = res;
            }
        }
        if ((flags & PackageManager.GET_RECEIVERS) != 0) {
            final int N = p.receivers.size();
            if (N > 0) {
                int num = 0;
                final ActivityInfo[] res = new ActivityInfo[N];
                for (int i = 0; i < N; i++) {
                    final VPackage.ActivityComponent a = p.receivers.get(i);
                    res[num++] = generateActivityInfo(a, flags, state, userId);
                }
                pi.receivers = res;
            }
        }
        if ((flags & PackageManager.GET_SERVICES) != 0) {
            final int N = p.services.size();
            if (N > 0) {
                int num = 0;
                final ServiceInfo[] res = new ServiceInfo[N];
                for (int i = 0; i < N; i++) {
                    final VPackage.ServiceComponent s = p.services.get(i);
                    res[num++] = generateServiceInfo(s, flags, state, userId);
                }
                pi.services = res;
            }
        }
        if ((flags & PackageManager.GET_PROVIDERS) != 0) {
            final int N = p.providers.size();
            if (N > 0) {
                int num = 0;
                final ProviderInfo[] res = new ProviderInfo[N];
                for (int i = 0; i < N; i++) {
                    final VPackage.ProviderComponent pr = p.providers.get(i);
                    res[num++] = generateProviderInfo(pr, flags, state, userId);
                }
                pi.providers = res;
            }
        }
        if ((flags & PackageManager.GET_INSTRUMENTATION) != 0) {
            int N = p.instrumentation.size();
            if (N > 0) {
                pi.instrumentation = new InstrumentationInfo[N];
                for (int i = 0; i < N; i++) {
                    pi.instrumentation[i] = generateInstrumentationInfo(
                            p.instrumentation.get(i), flags);
                }
            }
        }
        if ((flags & PackageManager.GET_SIGNATURES) != 0) {
            int N = (p.mSignatures != null) ? p.mSignatures.length : 0;
            if (N > 0) {
                pi.signatures = new Signature[N];
                System.arraycopy(p.mSignatures, 0, pi.signatures, 0, N);
            }
        }
        return pi;
    }

    public static ApplicationInfo generateApplicationInfo(VPackage p, int flags,
                                                          PackageUserState state, int userId) {
        if (p == null) return null;
        if (!checkUseInstalledOrHidden(state, flags)) {
            return null;
        }

        // Make shallow copy so we can store the metadata/libraries safely
        ApplicationInfo ai = p.applicationInfo != null ? new ApplicationInfo(p.applicationInfo) : new ApplicationInfo();
        if (ai.packageName == null) {
            ai.packageName = p.packageName;
        }
        if ((flags & PackageManager.GET_META_DATA) != 0) {
            ai.metaData = p.mAppMetaData;
        }
        initApplicationAsUser(ai, userId);
        return ai;
    }


    public static ActivityInfo generateActivityInfo(VPackage.ActivityComponent a, int flags,
                                                    PackageUserState state, int userId) {
        if (a == null) return null;
        if (!checkUseInstalledOrHidden(state, flags)) {
            return null;
        }
        // Make shallow copies so we can store the metadata safely
        ActivityInfo ai = a.info != null ? new ActivityInfo(a.info) : new ActivityInfo();
        if (ai.name == null) {
            ai.name = a.className;
        }
        if (a.owner != null && ai.packageName == null) {
            ai.packageName = a.owner.packageName;
        }
        if ((flags & PackageManager.GET_META_DATA) != 0
                && (a.metaData != null)) {
            ai.metaData = a.metaData;
        }
        ai.applicationInfo = generateApplicationInfo(a.owner, flags, state, userId);
        return ai;
    }

    public static ServiceInfo generateServiceInfo(VPackage.ServiceComponent s, int flags,
                                                  PackageUserState state, int userId) {
        if (s == null) return null;
        if (!checkUseInstalledOrHidden(state, flags)) {
            return null;
        }
        ServiceInfo si = s.info != null ? new ServiceInfo(s.info) : new ServiceInfo();
        if (si.name == null) {
            si.name = s.className;
        }
        if (s.owner != null && si.packageName == null) {
            si.packageName = s.owner.packageName;
        }
        // Make shallow copies so we can store the metadata safely
        if ((flags & PackageManager.GET_META_DATA) != 0 && s.metaData != null) {
            si.metaData = s.metaData;
        }
        si.applicationInfo = generateApplicationInfo(s.owner, flags, state, userId);
        return si;
    }

    public static ProviderInfo generateProviderInfo(VPackage.ProviderComponent p, int flags,
                                                    PackageUserState state, int userId) {
        if (p == null) return null;
        if (!checkUseInstalledOrHidden(state, flags)) {
            return null;
        }
        // Make shallow copies so we can store the metadata safely
        ProviderInfo pi = p.info != null ? new ProviderInfo(p.info) : new ProviderInfo();
        if (pi.name == null) {
            pi.name = p.className;
        }
        if (p.owner != null && pi.packageName == null) {
            pi.packageName = p.owner.packageName;
        }
        if ((flags & PackageManager.GET_META_DATA) != 0
                && (p.metaData != null)) {
            pi.metaData = p.metaData;
        }

        if ((flags & PackageManager.GET_URI_PERMISSION_PATTERNS) == 0) {
            pi.uriPermissionPatterns = null;
        }
        pi.applicationInfo = generateApplicationInfo(p.owner, flags, state, userId);
        return pi;
    }

    public static InstrumentationInfo generateInstrumentationInfo(
            VPackage.InstrumentationComponent i, int flags) {
        if (i == null) return null;
        if ((flags & PackageManager.GET_META_DATA) == 0) {
            return i.info;
        }
        InstrumentationInfo ii = new InstrumentationInfo(i.info);
        ii.metaData = i.metaData;
        return ii;
    }

    public static PermissionInfo generatePermissionInfo(
            VPackage.PermissionComponent p, int flags) {
        if (p == null) return null;
        if ((flags & PackageManager.GET_META_DATA) == 0) {
            return p.info;
        }
        PermissionInfo pi = new PermissionInfo(p.info);
        pi.metaData = p.metaData;
        return pi;
    }

    public static PermissionGroupInfo generatePermissionGroupInfo(
            VPackage.PermissionGroupComponent pg, int flags) {
        if (pg == null) return null;
        if ((flags & PackageManager.GET_META_DATA) == 0) {
            return pg.info;
        }
        PermissionGroupInfo pgi = new PermissionGroupInfo(pg.info);
        pgi.metaData = pg.metaData;
        return pgi;
    }

    private static boolean checkUseInstalledOrHidden(PackageUserState state, int flags) {
        //noinspection deprecation
        return (state.installed && !state.hidden)
                || (flags & PackageManager.GET_UNINSTALLED_PACKAGES) != 0;
    }

}
