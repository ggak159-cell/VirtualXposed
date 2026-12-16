package com.lody.virtual.helper;

import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.os.Build;
import android.text.TextUtils;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.ipc.VPackageManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Evaluates Android system-app compatibility with user-space virtualization
 * (shared UIDs, signature|privileged OS permissions, SAF/system providers,
 * and /apex or priv-app mount restrictions).
 * <p>
 * Note: This compatibility check only classifies packages once metadata is
 * available; server Binder death ({@code DeadServerException}) must never be
 * masked as {@link Diagnostics#SYSTEM_APP_UNSUPPORTED}.
 */
public final class SystemAppCompatibility {

    private static final int FLAG_UPDATED_SYSTEM_APP = 1 << 7;
    private static final int FLAG_PRIVILEGED = 1 << 3;

    private static final Set<String> DOCUMENTS_UI_PACKAGES = new HashSet<>(Arrays.asList(
            "com.google.android.documentsui",
            "com.android.documentsui"
    ));

    private static final Set<String> PRIVILEGED_SYSTEM_PERMISSIONS = new HashSet<>(Arrays.asList(
            "android.permission.MANAGE_DOCUMENTS",
            "android.permission.WRITE_SECURE_SETTINGS",
            "android.permission.READ_DEVICE_CONFIG",
            "android.permission.WRITE_DEVICE_CONFIG",
            "android.permission.INTERACT_ACROSS_USERS",
            "android.permission.INTERACT_ACROSS_USERS_FULL",
            "android.permission.MANAGE_USERS",
            "android.permission.MOUNT_UNMOUNT_FILESYSTEMS",
            "android.permission.INSTALL_PACKAGES",
            "android.permission.DELETE_PACKAGES"
    ));

    private static final Set<String> SYSTEM_SAF_AUTHORITIES = new HashSet<>(Arrays.asList(
            "com.android.externalstorage.documents",
            "com.android.providers.downloads.documents",
            "com.android.providers.media.documents",
            "com.android.documentsui.archives",
            "com.google.android.documentsui.archives",
            "com.android.documentsui.pickles"
    ));

    private SystemAppCompatibility() {
    }

    public static final class CompatibilityReport {
        public final String packageName;
        public final boolean supported;
        public final String reasonCode;
        public final String summary;
        public final List<String> blockingReasons;
        public final List<String> warnings;

        CompatibilityReport(String packageName,
                            boolean supported,
                            String reasonCode,
                            String summary,
                            List<String> blockingReasons,
                            List<String> warnings) {
            this.packageName = packageName;
            this.supported = supported;
            this.reasonCode = reasonCode;
            this.summary = summary;
            this.blockingReasons = Collections.unmodifiableList(new ArrayList<>(blockingReasons));
            this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
        }

        public String formatDiagnosticMessage() {
            StringBuilder sb = new StringBuilder();
            if (!TextUtils.isEmpty(summary)) {
                sb.append(summary);
            }
            if (!blockingReasons.isEmpty()) {
                for (String reason : blockingReasons) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append("- ").append(reason);
                }
            }
            if (!warnings.isEmpty()) {
                for (String warning : warnings) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append("! ").append(warning);
                }
            }
            return sb.toString();
        }
    }

    public static CompatibilityReport checkVirtualPackage(String packageName, int userId, PackageManager hostPm) {
        if (TextUtils.isEmpty(packageName)) {
            return supportedReport(packageName);
        }
        int flags = PackageManager.GET_ACTIVITIES
                | PackageManager.GET_PROVIDERS
                | PackageManager.GET_PERMISSIONS
                | PackageManager.GET_META_DATA;
        // Let DeadServerException / RuntimeException from server IPC propagate instead of masking server crashes.
        PackageInfo vPkgInfo = VPackageManager.get().getPackageInfo(packageName, flags, userId);
        ApplicationInfo vAppInfo = vPkgInfo != null ? vPkgInfo.applicationInfo : null;
        if (vPkgInfo == null && hostPm != null) {
            try {
                vPkgInfo = hostPm.getPackageInfo(packageName, flags);
                vAppInfo = vPkgInfo != null ? vPkgInfo.applicationInfo : null;
            } catch (Throwable ignored) {
            }
        }
        return evaluate(vPkgInfo, vAppInfo, hostPm);
    }

    public static CompatibilityReport evaluate(PackageInfo pkgInfo, ApplicationInfo appInfo) {
        PackageManager hostPm = null;
        try {
            VirtualCore core = VirtualCore.get();
            hostPm = core != null ? core.getUnHookPackageManager() : null;
        } catch (Throwable ignored) {
        }
        return evaluate(pkgInfo, appInfo, hostPm);
    }

    public static CompatibilityReport evaluate(PackageInfo pkgInfo, ApplicationInfo appInfo, PackageManager hostPm) {
        String pkgName = pkgInfo != null && !TextUtils.isEmpty(pkgInfo.packageName)
                ? pkgInfo.packageName
                : (appInfo != null ? appInfo.packageName : null);
        if (TextUtils.isEmpty(pkgName)) {
            return supportedReport(null);
        }

        ApplicationInfo effectiveApp = appInfo != null ? appInfo : (pkgInfo != null ? pkgInfo.applicationInfo : null);

        // Enrich missing PackageInfo fields from host PM for system packages when cloned virtual metadata omitted them.
        PackageInfo hostFallbackInfo = null;
        if (hostPm != null && (pkgInfo == null || effectiveApp == null || isSystemFlagged(effectiveApp) || DOCUMENTS_UI_PACKAGES.contains(pkgName))) {
            try {
                int flags = PackageManager.GET_ACTIVITIES
                        | PackageManager.GET_PROVIDERS
                        | PackageManager.GET_PERMISSIONS;
                hostFallbackInfo = hostPm.getPackageInfo(pkgName, flags);
            } catch (Throwable ignored) {
            }
        }
        if (effectiveApp == null && hostFallbackInfo != null) {
            effectiveApp = hostFallbackInfo.applicationInfo;
        }

        Set<String> blocking = new LinkedHashSet<>();
        Set<String> warnings = new LinkedHashSet<>();

        String sharedUserId = firstNonEmpty(
                pkgInfo != null ? pkgInfo.sharedUserId : null,
                hostFallbackInfo != null ? hostFallbackInfo.sharedUserId : null
        );
        if (!TextUtils.isEmpty(sharedUserId) && isSystemSharedUid(sharedUserId)) {
            blocking.add("Requires privileged sharedUserId '" + sharedUserId
                    + "', which cannot be satisfied inside an unprivileged host sandbox.");
        }

        boolean isSystemOrigin = isSystemFlagged(effectiveApp)
                || (hostFallbackInfo != null && isSystemFlagged(hostFallbackInfo.applicationInfo))
                || hasPrivilegedSystemPath(effectiveApp)
                || (hostFallbackInfo != null && hasPrivilegedSystemPath(hostFallbackInfo.applicationInfo));

        if (effectiveApp != null) {
            checkApkOriginPaths(effectiveApp, blocking, warnings);
        }
        if (hostFallbackInfo != null && hostFallbackInfo.applicationInfo != null && hostFallbackInfo.applicationInfo != effectiveApp) {
            checkApkOriginPaths(hostFallbackInfo.applicationInfo, blocking, warnings);
        }

        Set<String> reqPerms = collectRequestedPermissions(pkgInfo, hostFallbackInfo);
        List<String> matchedPrivilegedPerms = new ArrayList<>();
        for (String perm : reqPerms) {
            if (PRIVILEGED_SYSTEM_PERMISSIONS.contains(perm)) {
                matchedPrivilegedPerms.add(perm);
            }
        }
        if (!matchedPrivilegedPerms.isEmpty()) {
            blocking.add("Requests signature|privileged OS permission(s) " + matchedPrivilegedPerms
                    + " that Android denies to cloned user-space processes.");
        }

        inspectProviders(pkgInfo, hostFallbackInfo, isSystemOrigin, blocking);
        inspectActivities(pkgInfo, hostFallbackInfo, isSystemOrigin, warnings);

        if (DOCUMENTS_UI_PACKAGES.contains(pkgName)
                && (isSystemOrigin || !blocking.isEmpty() || !matchedPrivilegedPerms.isEmpty() || pkgInfo == null || hasSystemSafProvider(pkgInfo))) {
            if (blocking.isEmpty()) {
                blocking.add("DocumentsUI (" + pkgName + ") is Android's privileged Storage Access Framework (SAF) "
                        + "system broker; platform SAF URI grants, priv-app storage permissions, and APEX/system-signed "
                        + "document providers cannot run under virtualized app UIDs.");
            } else {
                blocking.add("DocumentsUI (" + pkgName + ") acts as the OS Storage Access Framework broker and requires "
                        + "platform-signed system access unavailable to cloned apps.");
            }
        }

        if (blocking.isEmpty()) {
            return new CompatibilityReport(
                    pkgName,
                    true,
                    null,
                    "Compatible with virtualized execution.",
                    Collections.<String>emptyList(),
                    new ArrayList<>(warnings)
            );
        }

        String summary = pkgName + " is an unsupported system/privileged app (" + blocking.size()
                + " compatibility blocker" + (blocking.size() == 1 ? "" : "s") + ").";
        return new CompatibilityReport(
                pkgName,
                false,
                Diagnostics.SYSTEM_APP_UNSUPPORTED,
                summary,
                new ArrayList<>(blocking),
                new ArrayList<>(warnings)
        );
    }

    private static CompatibilityReport supportedReport(String pkgName) {
        return new CompatibilityReport(
                pkgName,
                true,
                null,
                "Compatible",
                Collections.<String>emptyList(),
                Collections.<String>emptyList()
        );
    }

    private static boolean isSystemSharedUid(String sharedUserId) {
        return "android.uid.system".equals(sharedUserId)
                || sharedUserId.startsWith("android.uid.")
                || sharedUserId.startsWith("com.android.")
                || sharedUserId.contains("system");
    }

    private static boolean isSystemFlagged(ApplicationInfo ai) {
        if (ai == null) {
            return false;
        }
        return (ai.flags & (ApplicationInfo.FLAG_SYSTEM | FLAG_UPDATED_SYSTEM_APP)) != 0;
    }

    private static boolean hasPrivilegedSystemPath(ApplicationInfo ai) {
        if (ai == null) {
            return false;
        }
        if (isPrivilegedSystemPath(ai.sourceDir) || isPrivilegedSystemPath(ai.publicSourceDir)) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && ai.splitSourceDirs != null) {
            for (String split : ai.splitSourceDirs) {
                if (isPrivilegedSystemPath(split)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isPrivilegedSystemPath(String path) {
        if (TextUtils.isEmpty(path)) {
            return false;
        }
        return path.startsWith("/apex/")
                || path.startsWith("/system/priv-app/")
                || path.startsWith("/system_ext/priv-app/")
                || path.startsWith("/product/priv-app/")
                || path.startsWith("/vendor/priv-app/");
    }

    private static void checkApkOriginPaths(ApplicationInfo ai, Set<String> blocking, Set<String> warnings) {
        checkSingleApkPath(ai.sourceDir, ai, blocking, warnings);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && ai.splitSourceDirs != null) {
            for (String split : ai.splitSourceDirs) {
                checkSingleApkPath(split, ai, blocking, warnings);
            }
        }
    }

    private static void checkSingleApkPath(String path, ApplicationInfo ai, Set<String> blocking, Set<String> warnings) {
        if (TextUtils.isEmpty(path)) {
            return;
        }
        if (path.startsWith("/apex/")) {
            blocking.add("Hosted inside restricted APEX module path (" + path + ") where privileged ART/SELinux domains apply.");
        } else if ((isSystemFlagged(ai) || (ai.flags & FLAG_PRIVILEGED) != 0) && isPrivilegedSystemPath(path)) {
            blocking.add("Installed in privileged system partition path (" + path + ") with OS priv-app dependencies.");
        } else if (path.startsWith("/system/") && isSystemFlagged(ai)) {
            warnings.add("System partition APK (" + path + "); system framework dependencies may fail without platform signatures.");
        }
    }

    private static Set<String> collectRequestedPermissions(PackageInfo primary, PackageInfo secondary) {
        Set<String> perms = new LinkedHashSet<>();
        addPermissions(perms, primary != null ? primary.requestedPermissions : null);
        addPermissions(perms, secondary != null ? secondary.requestedPermissions : null);
        return perms;
    }

    private static void addPermissions(Set<String> out, String[] perms) {
        if (perms == null) {
            return;
        }
        for (String p : perms) {
            if (!TextUtils.isEmpty(p)) {
                out.add(p);
            }
        }
    }

    private static void inspectProviders(PackageInfo primary, PackageInfo secondary,
                                         boolean isSystemOrigin, Set<String> blocking) {
        inspectProviderArray(primary != null ? primary.providers : null, isSystemOrigin, blocking);
        inspectProviderArray(secondary != null ? secondary.providers : null, isSystemOrigin, blocking);
    }

    private static void inspectProviderArray(ProviderInfo[] providers, boolean isSystemOrigin, Set<String> blocking) {
        if (providers == null) {
            return;
        }
        for (ProviderInfo p : providers) {
            if (p == null) {
                continue;
            }
            if (!TextUtils.isEmpty(p.authority)) {
                String[] auths = p.authority.split(";");
                for (String auth : auths) {
                    if (SYSTEM_SAF_AUTHORITIES.contains(auth)) {
                        blocking.add("Exposes system Storage Access Framework provider authority '" + auth
                                + "', which conflicts with host/OS SAF authority ownership.");
                    } else if (isSystemOrigin && p.exported && ("android.permission.MANAGE_DOCUMENTS".equals(p.readPermission)
                            || "android.permission.MANAGE_DOCUMENTS".equals(p.writePermission))) {
                        blocking.add("Exposes MANAGE_DOCUMENTS-protected provider '" + auth + "'.");
                    }
                }
            }
            if (isSystemOrigin && p.multiprocess && "system".equals(p.processName)) {
                blocking.add("Declares system-process ContentProvider '" + p.name + "'.");
            }
        }
    }

    private static boolean hasSystemSafProvider(PackageInfo pkgInfo) {
        if (pkgInfo == null || pkgInfo.providers == null) {
            return false;
        }
        for (ProviderInfo p : pkgInfo.providers) {
            if (p == null || TextUtils.isEmpty(p.authority)) {
                continue;
            }
            for (String auth : p.authority.split(";")) {
                if (SYSTEM_SAF_AUTHORITIES.contains(auth)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void inspectActivities(PackageInfo primary, PackageInfo secondary,
                                          boolean isSystemOrigin, Set<String> warnings) {
        if (!isSystemOrigin) {
            return;
        }
        ActivityInfo[] activities = primary != null && primary.activities != null
                ? primary.activities
                : (secondary != null ? secondary.activities : null);
        if (activities == null) {
            return;
        }
        Set<String> processes = new LinkedHashSet<>();
        for (ActivityInfo a : activities) {
            if (a == null) {
                continue;
            }
            if (!TextUtils.isEmpty(a.processName)) {
                processes.add(a.processName);
            }
            if (!TextUtils.isEmpty(a.permission) && PRIVILEGED_SYSTEM_PERMISSIONS.contains(a.permission)) {
                warnings.add("Activity '" + a.name + "' is guarded by privileged permission '" + a.permission + "'.");
            }
        }
        if (processes.size() > 1) {
            warnings.add("Multi-process system package (" + processes.size() + " declared processes).");
        }
    }

    private static String firstNonEmpty(String a, String b) {
        if (!TextUtils.isEmpty(a)) {
            return a;
        }
        return !TextUtils.isEmpty(b) ? b : null;
    }
}
