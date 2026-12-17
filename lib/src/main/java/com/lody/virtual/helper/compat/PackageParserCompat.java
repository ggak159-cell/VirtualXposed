package com.lody.virtual.helper.compat;

import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ConfigurationInfo;
import android.content.pm.FeatureInfo;
import android.content.pm.InstrumentationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.PackageParser.Activity;
import android.content.pm.PackageParser.Instrumentation;
import android.content.pm.PackageParser.Package;
import android.content.pm.PackageParser.Permission;
import android.content.pm.PackageParser.PermissionGroup;
import android.content.pm.PackageParser.Provider;
import android.content.pm.PackageParser.Service;
import android.content.pm.PermissionGroupInfo;
import android.content.pm.PermissionInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Process;
import android.util.DisplayMetrics;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.utils.OSUtils;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.os.VUserHandle;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import mirror.android.content.pm.PackageParserJellyBean;
import mirror.android.content.pm.PackageParserJellyBean17;
import mirror.android.content.pm.PackageParserLollipop;
import mirror.android.content.pm.PackageParserLollipop22;
import mirror.android.content.pm.PackageParserMarshmallow;
import mirror.android.content.pm.PackageParserNougat;
import mirror.android.content.pm.PackageParserP;
import mirror.android.content.pm.PackageParserV33;
import mirror.android.content.pm.PackageUserState;

import static android.os.Build.VERSION_CODES.JELLY_BEAN;
import static android.os.Build.VERSION_CODES.JELLY_BEAN_MR1;
import static android.os.Build.VERSION_CODES.LOLLIPOP;
import static android.os.Build.VERSION_CODES.LOLLIPOP_MR1;
import static android.os.Build.VERSION_CODES.M;
import static android.os.Build.VERSION_CODES.N;

/**
 * API-aware PackageParser compatibility layer covering Android 4.x through Android 16 (API 36),
 * including FrameworkPackageUserState (API 33+), direct reflection fallback, and virtual-only
 * metadata fallback (never substituting host PackageManager metadata).
 *
 * @author Lody
 */
public class PackageParserCompat {

    private static final String TAG = "PackageParserCompat";
    public static final int[] GIDS = resolveGids();
    private static final int API_LEVEL = Build.VERSION.SDK_INT;
    private static final int myUserId = VUserHandle.getUserId(Process.myUid());
    private static volatile Object sUserState = initDefaultUserState(API_LEVEL);

    public static final class ValidationResult {
        public final int apiLevel;
        public final String activeMirrorName;
        public final String userStateClassName;
        public final boolean userStateResolved;
        public final boolean fallbackOperational;
        public final List<String> missingSignatures;

        public ValidationResult(int apiLevel, String activeMirrorName, String userStateClassName,
                                boolean userStateResolved, boolean fallbackOperational,
                                List<String> missingSignatures) {
            this.apiLevel = apiLevel;
            this.activeMirrorName = activeMirrorName;
            this.userStateClassName = userStateClassName;
            this.userStateResolved = userStateResolved;
            this.fallbackOperational = fallbackOperational;
            this.missingSignatures = Collections.unmodifiableList(new ArrayList<>(missingSignatures));
        }

        public boolean isPrimaryMirrorComplete() {
            return missingSignatures.isEmpty() && (apiLevel < JELLY_BEAN_MR1 || userStateResolved);
        }

        public boolean isUsable() {
            return isPrimaryMirrorComplete() || fallbackOperational;
        }
    }

    private static int[] resolveGids() {
        try {
            VirtualCore core = VirtualCore.get();
            return core != null ? core.getGids() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int[] getEffectiveGids() {
        int[] current = resolveGids();
        return current != null ? current : GIDS;
    }

    private static Object initDefaultUserState(int apiLevel) {
        if (apiLevel >= 33) {
            try {
                Class<?> fpusClass = Class.forName("android.content.pm.pkg.FrameworkPackageUserState");
                Field defaultField = fpusClass.getField("DEFAULT");
                Object def = defaultField.get(null);
                if (def != null) {
                    return def;
                }
            } catch (Throwable t) {
                VLog.w(TAG, "Failed to get FrameworkPackageUserState.DEFAULT: " + t.getMessage());
            }
        }
        if (apiLevel >= JELLY_BEAN_MR1 && PackageUserState.ctor != null) {
            try {
                Object state = PackageUserState.ctor.newInstance();
                if (state != null) {
                    return state;
                }
            } catch (Throwable t) {
                VLog.w(TAG, "Failed to create PackageUserState: " + t.getMessage());
            }
        }
        if (apiLevel < 33) {
            // Secondary probe for custom OEM ROMs backporting FrameworkPackageUserState
            try {
                Class<?> fpusClass = Class.forName("android.content.pm.pkg.FrameworkPackageUserState");
                Field defaultField = fpusClass.getField("DEFAULT");
                return defaultField.get(null);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static Object getDefaultUserState() {
        if (sUserState == null) {
            sUserState = initDefaultUserState(API_LEVEL);
        }
        return sUserState;
    }

    public static ValidationResult validateInitialization() {
        return validateInitialization(API_LEVEL, true);
    }

    public static ValidationResult validateInitialization(int apiLevel) {
        return validateInitialization(apiLevel, false);
    }

    private static ValidationResult validateInitialization(int apiLevel, boolean recordOnFailure) {
        List<String> missing = new ArrayList<>();
        String mirrorName;
        String userStateName = getDefaultUserState() != null
                ? getDefaultUserState().getClass().getName()
                : "null";

        if (apiLevel >= 33) {
            mirrorName = "PackageParserV33";
            if (PackageParserV33.ctor == null) {
                missing.add("android.content.pm.PackageParser#<init>()");
            }
            if (PackageParserV33.parsePackage == null) {
                missing.add("android.content.pm.PackageParser#parsePackage(java.io.File, int)");
            }
            if (PackageParserV33.collectCertificates == null) {
                missing.add("android.content.pm.PackageParser#collectCertificates(android.content.pm.PackageParser$Package, boolean)");
            }
            if (PackageParserV33.generateActivityInfo == null) {
                missing.add("android.content.pm.PackageParser#generateActivityInfo(android.content.pm.PackageParser$Activity, int, android.content.pm.pkg.FrameworkPackageUserState, int)");
            }
            if (PackageParserV33.generateApplicationInfo == null) {
                missing.add("android.content.pm.PackageParser#generateApplicationInfo(android.content.pm.PackageParser$Package, int, android.content.pm.pkg.FrameworkPackageUserState)");
            }
            if (PackageParserV33.generateServiceInfo == null) {
                missing.add("android.content.pm.PackageParser#generateServiceInfo(android.content.pm.PackageParser$Service, int, android.content.pm.pkg.FrameworkPackageUserState, int)");
            }
            if (PackageParserV33.generateProviderInfo == null) {
                missing.add("android.content.pm.PackageParser#generateProviderInfo(android.content.pm.PackageParser$Provider, int, android.content.pm.pkg.FrameworkPackageUserState, int)");
            }
            if (PackageParserV33.generatePackageInfo == null) {
                missing.add("android.content.pm.PackageParser#generatePackageInfo(android.content.pm.PackageParser$Package, [I, int, long, long, java.util.Set, android.content.pm.pkg.FrameworkPackageUserState)");
            }
        } else if (apiLevel >= 28) {
            mirrorName = "PackageParserP";
            if (PackageParserP.ctor == null) {
                missing.add("android.content.pm.PackageParser#<init>()");
            }
            if (PackageParserP.parsePackage == null) {
                missing.add("android.content.pm.PackageParser#parsePackage(java.io.File, int)");
            }
            if (PackageParserP.collectCertificates == null) {
                missing.add("android.content.pm.PackageParser#collectCertificates(android.content.pm.PackageParser$Package, boolean)");
            }
            if (PackageParserP.generateActivityInfo == null) {
                missing.add("android.content.pm.PackageParser#generateActivityInfo(android.content.pm.PackageParser$Activity, int, android.content.pm.PackageUserState, int)");
            }
            if (PackageParserP.generateApplicationInfo == null) {
                missing.add("android.content.pm.PackageParser#generateApplicationInfo(android.content.pm.PackageParser$Package, int, android.content.pm.PackageUserState)");
            }
            if (PackageParserP.generateServiceInfo == null) {
                missing.add("android.content.pm.PackageParser#generateServiceInfo(android.content.pm.PackageParser$Service, int, android.content.pm.PackageUserState, int)");
            }
            if (PackageParserP.generateProviderInfo == null) {
                missing.add("android.content.pm.PackageParser#generateProviderInfo(android.content.pm.PackageParser$Provider, int, android.content.pm.PackageUserState, int)");
            }
            if (PackageParserP.generatePackageInfo == null) {
                missing.add("android.content.pm.PackageParser#generatePackageInfo(android.content.pm.PackageParser$Package, [I, int, long, long, java.util.Set, android.content.pm.PackageUserState)");
            }
        } else if (apiLevel >= M) {
            mirrorName = "PackageParserMarshmallow";
            if (PackageParserMarshmallow.ctor == null) missing.add("PackageParser#<init>()");
            if (PackageParserMarshmallow.parsePackage == null) missing.add("PackageParser#parsePackage(File, int)");
            if (PackageParserMarshmallow.generateActivityInfo == null) missing.add("PackageParser#generateActivityInfo");
            if (PackageParserMarshmallow.generateApplicationInfo == null) missing.add("PackageParser#generateApplicationInfo");
            if (PackageParserMarshmallow.generateServiceInfo == null) missing.add("PackageParser#generateServiceInfo");
            if (PackageParserMarshmallow.generateProviderInfo == null) missing.add("PackageParser#generateProviderInfo");
            if (PackageParserMarshmallow.generatePackageInfo == null) missing.add("PackageParser#generatePackageInfo");
        } else if (apiLevel >= LOLLIPOP_MR1) {
            mirrorName = "PackageParserLollipop22";
            if (PackageParserLollipop22.ctor == null) missing.add("PackageParser#<init>()");
            if (PackageParserLollipop22.parsePackage == null) missing.add("PackageParser#parsePackage(File, int)");
            if (PackageParserLollipop22.generateActivityInfo == null) missing.add("PackageParser#generateActivityInfo");
            if (PackageParserLollipop22.generateApplicationInfo == null) missing.add("PackageParser#generateApplicationInfo");
            if (PackageParserLollipop22.generateServiceInfo == null) missing.add("PackageParser#generateServiceInfo");
            if (PackageParserLollipop22.generateProviderInfo == null) missing.add("PackageParser#generateProviderInfo");
            if (PackageParserLollipop22.generatePackageInfo == null) missing.add("PackageParser#generatePackageInfo");
        } else if (apiLevel >= LOLLIPOP) {
            mirrorName = "PackageParserLollipop";
            if (PackageParserLollipop.ctor == null) missing.add("PackageParser#<init>()");
            if (PackageParserLollipop.parsePackage == null) missing.add("PackageParser#parsePackage(File, int)");
            if (PackageParserLollipop.generateActivityInfo == null) missing.add("PackageParser#generateActivityInfo");
            if (PackageParserLollipop.generateApplicationInfo == null) missing.add("PackageParser#generateApplicationInfo");
            if (PackageParserLollipop.generateServiceInfo == null) missing.add("PackageParser#generateServiceInfo");
            if (PackageParserLollipop.generateProviderInfo == null) missing.add("PackageParser#generateProviderInfo");
            if (PackageParserLollipop.generatePackageInfo == null) missing.add("PackageParser#generatePackageInfo");
        } else if (apiLevel >= JELLY_BEAN_MR1) {
            mirrorName = "PackageParserJellyBean17";
            if (PackageParserJellyBean17.ctor == null) missing.add("PackageParser#<init>(String)");
            if (PackageParserJellyBean17.parsePackage == null) missing.add("PackageParser#parsePackage");
            if (PackageParserJellyBean17.generateActivityInfo == null) missing.add("PackageParser#generateActivityInfo");
            if (PackageParserJellyBean17.generateApplicationInfo == null) missing.add("PackageParser#generateApplicationInfo");
            if (PackageParserJellyBean17.generateServiceInfo == null) missing.add("PackageParser#generateServiceInfo");
            if (PackageParserJellyBean17.generateProviderInfo == null) missing.add("PackageParser#generateProviderInfo");
            if (PackageParserJellyBean17.generatePackageInfo == null) missing.add("PackageParser#generatePackageInfo");
        } else if (apiLevel >= JELLY_BEAN) {
            mirrorName = "PackageParserJellyBean";
            if (PackageParserJellyBean.ctor == null) missing.add("PackageParser#<init>(String)");
            if (PackageParserJellyBean.parsePackage == null) missing.add("PackageParser#parsePackage");
            if (PackageParserJellyBean.generateActivityInfo == null) missing.add("PackageParser#generateActivityInfo");
        } else {
            mirrorName = "PackageParser";
            if (mirror.android.content.pm.PackageParser.ctor == null) missing.add("PackageParser#<init>(String)");
            if (mirror.android.content.pm.PackageParser.parsePackage == null) missing.add("PackageParser#parsePackage");
            if (mirror.android.content.pm.PackageParser.generateActivityInfo == null) missing.add("PackageParser#generateActivityInfo");
        }

        boolean userStateResolved = sUserState != null || apiLevel < JELLY_BEAN_MR1;
        boolean fallbackOperational = mirror.android.content.pm.PackageParser.Activity.info != null
                || hasReflectGenerateMethod("generateActivityInfo");

        if (recordOnFailure && (!missing.isEmpty() || !userStateResolved)) {
            Diagnostics.record(Diagnostics.PACKAGE_PARSE_FAILED, TAG,
                    "Missing PackageParser mirror signatures for API " + apiLevel
                            + " (" + mirrorName + ", userState=" + userStateName + "): " + missing,
                    fallbackOperational ? "Reflect/metadata fallback available" : "No fallback available");
        }

        return new ValidationResult(apiLevel, mirrorName, userStateName, userStateResolved, fallbackOperational, missing);
    }

    private static boolean hasReflectGenerateMethod(String methodName) {
        try {
            for (Method m : PackageParser.class.getDeclaredMethods()) {
                if (methodName.equals(m.getName())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static String getPackageParserCapabilityReport() {
        return getPackageParserCapabilityReport(API_LEVEL);
    }

    public static String getPackageParserCapabilityReport(int apiLevel) {
        ValidationResult res = validateInitialization(apiLevel, false);
        StringBuilder sb = new StringBuilder();
        sb.append("PackageParserCompat Capability Report\n");
        sb.append("Runtime API_LEVEL=").append(API_LEVEL).append(", TargetTierAPI=").append(apiLevel).append("\n");
        sb.append("Supported Tiers: API 16-20 (PackageParserJellyBean/17), API 21-22 (PackageParserLollipop/22), ")
                .append("API 23-27 (PackageParserMarshmallow/Nougat), API 28-32 (PackageParserP), ")
                .append("API 33-36 (PackageParserV33 + FrameworkPackageUserState)\n");
        sb.append("ActiveMirror=").append(res.activeMirrorName).append("\n");
        sb.append("UserState=").append(res.userStateClassName)
                .append(" (resolved=").append(res.userStateResolved).append(")\n");
        sb.append("ReflectFallbackAvailable=").append(res.fallbackOperational).append("\n");
        sb.append("PackageParserV33: ctor=").append(PackageParserV33.ctor != null)
                .append(", parsePackage=").append(PackageParserV33.parsePackage != null)
                .append(", collectCertificates=").append(PackageParserV33.collectCertificates != null)
                .append(", generateActivityInfo=").append(PackageParserV33.generateActivityInfo != null)
                .append(", generateApplicationInfo=").append(PackageParserV33.generateApplicationInfo != null)
                .append(", generateServiceInfo=").append(PackageParserV33.generateServiceInfo != null)
                .append(", generateProviderInfo=").append(PackageParserV33.generateProviderInfo != null)
                .append(", generatePackageInfo=").append(PackageParserV33.generatePackageInfo != null)
                .append("\n");
        sb.append("PackageParserP: ctor=").append(PackageParserP.ctor != null)
                .append(", parsePackage=").append(PackageParserP.parsePackage != null)
                .append(", collectCertificates=").append(PackageParserP.collectCertificates != null)
                .append(", generateActivityInfo=").append(PackageParserP.generateActivityInfo != null)
                .append(", generateApplicationInfo=").append(PackageParserP.generateApplicationInfo != null)
                .append(", generateServiceInfo=").append(PackageParserP.generateServiceInfo != null)
                .append(", generateProviderInfo=").append(PackageParserP.generateProviderInfo != null)
                .append(", generatePackageInfo=").append(PackageParserP.generatePackageInfo != null)
                .append("\n");
        sb.append("MissingSignatures=").append(res.missingSignatures).append("\n");
        return sb.toString();
    }

    public static PackageParser createParser(File packageFile) {
        if (API_LEVEL >= 33) {
            PackageParser parser = PackageParserV33.ctor != null ? PackageParserV33.ctor.newInstance() : null;
            if (parser == null && PackageParserP.ctor != null) {
                parser = PackageParserP.ctor.newInstance();
            }
            if (parser != null && OSUtils.getInstance().isAndroidQ()) {
                try {
                    parser.setCallback(new PackageParser.CallbackImpl(VirtualCore.getPM()));
                } catch (Throwable ignored) {
                }
            }
            return parser;
        } else if (API_LEVEL >= 28) {
            if (PackageParserP.ctor == null) {
                return null;
            }
            PackageParser packageParser = PackageParserP.ctor.newInstance();
            if (packageParser != null && OSUtils.getInstance().isAndroidQ()) {
                try {
                    packageParser.setCallback(new PackageParser.CallbackImpl(VirtualCore.getPM()));
                } catch (Throwable ignored) {
                }
            }
            return packageParser;
        } else if (API_LEVEL >= M) {
            return PackageParserMarshmallow.ctor != null ? PackageParserMarshmallow.ctor.newInstance() : null;
        } else if (API_LEVEL >= LOLLIPOP_MR1) {
            return PackageParserLollipop22.ctor != null ? PackageParserLollipop22.ctor.newInstance() : null;
        } else if (API_LEVEL >= LOLLIPOP) {
            return PackageParserLollipop.ctor != null ? PackageParserLollipop.ctor.newInstance() : null;
        } else if (API_LEVEL >= JELLY_BEAN_MR1) {
            return PackageParserJellyBean17.ctor != null && packageFile != null
                    ? PackageParserJellyBean17.ctor.newInstance(packageFile.getAbsolutePath()) : null;
        } else if (API_LEVEL >= JELLY_BEAN) {
            return PackageParserJellyBean.ctor != null && packageFile != null
                    ? PackageParserJellyBean.ctor.newInstance(packageFile.getAbsolutePath()) : null;
        } else {
            return mirror.android.content.pm.PackageParser.ctor != null && packageFile != null
                    ? mirror.android.content.pm.PackageParser.ctor.newInstance(packageFile.getAbsolutePath()) : null;
        }
    }

    public static Package parsePackage(PackageParser parser, File packageFile, int flags) throws Throwable {
        if (parser == null || packageFile == null) {
            return null;
        }
        if (API_LEVEL >= 33) {
            if (PackageParserV33.parsePackage != null) {
                return PackageParserV33.parsePackage.callWithException(parser, packageFile, flags);
            }
            if (PackageParserP.parsePackage != null) {
                return PackageParserP.parsePackage.callWithException(parser, packageFile, flags);
            }
            return null;
        } else if (API_LEVEL >= 28) {
            if (PackageParserP.parsePackage == null) {
                return null;
            }
            return PackageParserP.parsePackage.callWithException(parser, packageFile, flags);
        } else if (API_LEVEL >= M) {
            return PackageParserMarshmallow.parsePackage != null
                    ? PackageParserMarshmallow.parsePackage.callWithException(parser, packageFile, flags) : null;
        } else if (API_LEVEL >= LOLLIPOP_MR1) {
            return PackageParserLollipop22.parsePackage != null
                    ? PackageParserLollipop22.parsePackage.callWithException(parser, packageFile, flags) : null;
        } else if (API_LEVEL >= LOLLIPOP) {
            return PackageParserLollipop.parsePackage != null
                    ? PackageParserLollipop.parsePackage.callWithException(parser, packageFile, flags) : null;
        } else if (API_LEVEL >= JELLY_BEAN_MR1) {
            return PackageParserJellyBean17.parsePackage != null
                    ? PackageParserJellyBean17.parsePackage.callWithException(parser, packageFile, null, new DisplayMetrics(), flags) : null;
        } else if (API_LEVEL >= JELLY_BEAN) {
            return PackageParserJellyBean.parsePackage != null
                    ? PackageParserJellyBean.parsePackage.callWithException(parser, packageFile, null, new DisplayMetrics(), flags) : null;
        } else {
            return mirror.android.content.pm.PackageParser.parsePackage != null
                    ? mirror.android.content.pm.PackageParser.parsePackage.callWithException(parser, packageFile, null, new DisplayMetrics(), flags) : null;
        }
    }

    public static ServiceInfo generateServiceInfo(Service service, int flags) {
        if (service == null) {
            return null;
        }
        Object userState = getDefaultUserState();
        ServiceInfo info = null;
        if (API_LEVEL >= 33 && PackageParserV33.generateServiceInfo != null) {
            info = PackageParserV33.generateServiceInfo.call(service, flags, userState, myUserId);
        }
        if (info == null && API_LEVEL >= 28 && PackageParserP.generateServiceInfo != null) {
            info = PackageParserP.generateServiceInfo.call(service, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= M && API_LEVEL < 28 && PackageParserMarshmallow.generateServiceInfo != null) {
            info = PackageParserMarshmallow.generateServiceInfo.call(service, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= LOLLIPOP_MR1 && API_LEVEL < M && PackageParserLollipop22.generateServiceInfo != null) {
            info = PackageParserLollipop22.generateServiceInfo.call(service, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= LOLLIPOP && API_LEVEL < LOLLIPOP_MR1 && PackageParserLollipop.generateServiceInfo != null) {
            info = PackageParserLollipop.generateServiceInfo.call(service, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= JELLY_BEAN_MR1 && API_LEVEL < LOLLIPOP && PackageParserJellyBean17.generateServiceInfo != null) {
            info = PackageParserJellyBean17.generateServiceInfo.call(service, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= JELLY_BEAN && API_LEVEL < JELLY_BEAN_MR1 && PackageParserJellyBean.generateServiceInfo != null) {
            info = PackageParserJellyBean.generateServiceInfo.call(service, flags, false, 1, myUserId);
        } else if (info == null && API_LEVEL < JELLY_BEAN && mirror.android.content.pm.PackageParser.generateServiceInfo != null) {
            info = mirror.android.content.pm.PackageParser.generateServiceInfo.call(service, flags);
        }
        if (info != null) {
            return info;
        }
        ServiceInfo resolved = generateServiceInfoReflectFallback(service, flags);
        if (resolved != null) {
            return resolved;
        }
        return generateServiceInfoFallback(service, flags);
    }

    private static ServiceInfo generateServiceInfoReflectFallback(Service service, int flags) {
        Object userState = getDefaultUserState();
        try {
            Class<?> parserClass = PackageParser.class;
            for (Method m : parserClass.getDeclaredMethods()) {
                if ("generateServiceInfo".equals(m.getName())) {
                    m.setAccessible(true);
                    Class<?>[] pTypes = m.getParameterTypes();
                    if (pTypes.length == 4 && Service.class.isAssignableFrom(pTypes[0])
                            && isUserStateCompatible(pTypes[2], userState)) {
                        Object res = m.invoke(null, service, flags, userState, myUserId);
                        if (res instanceof ServiceInfo) {
                            return (ServiceInfo) res;
                        }
                    } else if (pTypes.length == 2 && Service.class.isAssignableFrom(pTypes[0])) {
                        Object res = m.invoke(null, service, flags);
                        if (res instanceof ServiceInfo) {
                            return (ServiceInfo) res;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static ServiceInfo generateServiceInfoFallback(Service service, int flags) {
        if (service == null) {
            return null;
        }
        ServiceInfo info = service.info;
        ServiceInfo si = info != null ? new ServiceInfo(info) : new ServiceInfo();
        if (si.name == null) {
            si.name = service.className;
        }
        if (service.owner != null) {
            if (si.packageName == null) {
                si.packageName = service.owner.packageName;
            }
            if (service.owner.applicationInfo != null) {
                si.applicationInfo = generateApplicationInfo(service.owner, flags);
            }
        }
        if ((flags & PackageManager.GET_META_DATA) != 0 && service.metaData != null) {
            si.metaData = service.metaData;
        }
        return (si.name != null || info != null) ? si : null;
    }

    public static ApplicationInfo generateApplicationInfo(Package p, int flags) {
        if (p == null) {
            return null;
        }
        Object userState = getDefaultUserState();
        ApplicationInfo info = null;
        if (API_LEVEL >= 33 && PackageParserV33.generateApplicationInfo != null) {
            info = PackageParserV33.generateApplicationInfo.call(p, flags, userState);
        }
        if (info == null && API_LEVEL >= 28 && PackageParserP.generateApplicationInfo != null) {
            info = PackageParserP.generateApplicationInfo.call(p, flags, userState);
        } else if (info == null && API_LEVEL >= M && API_LEVEL < 28 && PackageParserMarshmallow.generateApplicationInfo != null) {
            info = PackageParserMarshmallow.generateApplicationInfo.call(p, flags, userState);
        } else if (info == null && API_LEVEL >= LOLLIPOP_MR1 && API_LEVEL < M && PackageParserLollipop22.generateApplicationInfo != null) {
            info = PackageParserLollipop22.generateApplicationInfo.call(p, flags, userState);
        } else if (info == null && API_LEVEL >= LOLLIPOP && API_LEVEL < LOLLIPOP_MR1 && PackageParserLollipop.generateApplicationInfo != null) {
            info = PackageParserLollipop.generateApplicationInfo.call(p, flags, userState);
        } else if (info == null && API_LEVEL >= JELLY_BEAN_MR1 && API_LEVEL < LOLLIPOP && PackageParserJellyBean17.generateApplicationInfo != null) {
            info = PackageParserJellyBean17.generateApplicationInfo.call(p, flags, userState);
        } else if (info == null && API_LEVEL >= JELLY_BEAN && API_LEVEL < JELLY_BEAN_MR1 && PackageParserJellyBean.generateApplicationInfo != null) {
            info = PackageParserJellyBean.generateApplicationInfo.call(p, flags, false, 1);
        } else if (info == null && API_LEVEL < JELLY_BEAN && mirror.android.content.pm.PackageParser.generateApplicationInfo != null) {
            info = mirror.android.content.pm.PackageParser.generateApplicationInfo.call(p, flags);
        }
        if (info != null) {
            return info;
        }
        ApplicationInfo resolved = generateApplicationInfoReflectFallback(p, flags);
        if (resolved != null) {
            return resolved;
        }
        return generateApplicationInfoFallback(p, flags);
    }

    private static ApplicationInfo generateApplicationInfoReflectFallback(Package p, int flags) {
        Object userState = getDefaultUserState();
        try {
            Class<?> parserClass = PackageParser.class;
            for (Method m : parserClass.getDeclaredMethods()) {
                if ("generateApplicationInfo".equals(m.getName())) {
                    m.setAccessible(true);
                    Class<?>[] pTypes = m.getParameterTypes();
                    if (pTypes.length == 3 && Package.class.isAssignableFrom(pTypes[0])
                            && isUserStateCompatible(pTypes[2], userState)) {
                        Object res = m.invoke(null, p, flags, userState);
                        if (res instanceof ApplicationInfo) {
                            return (ApplicationInfo) res;
                        }
                    } else if (pTypes.length == 4 && Package.class.isAssignableFrom(pTypes[0])
                            && isUserStateCompatible(pTypes[2], userState)) {
                        Object res = m.invoke(null, p, flags, userState, myUserId);
                        if (res instanceof ApplicationInfo) {
                            return (ApplicationInfo) res;
                        }
                    } else if (pTypes.length == 2 && Package.class.isAssignableFrom(pTypes[0])) {
                        Object res = m.invoke(null, p, flags);
                        if (res instanceof ApplicationInfo) {
                            return (ApplicationInfo) res;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static ApplicationInfo generateApplicationInfoFallback(Package p, int flags) {
        if (p == null) {
            return null;
        }
        if (p.applicationInfo != null) {
            ApplicationInfo ai = new ApplicationInfo(p.applicationInfo);
            if (ai.packageName == null) {
                ai.packageName = p.packageName;
            }
            if ((flags & PackageManager.GET_META_DATA) != 0 && p.mAppMetaData != null) {
                ai.metaData = p.mAppMetaData;
            }
            return ai;
        }
        if (p.packageName != null) {
            ApplicationInfo ai = new ApplicationInfo();
            ai.packageName = p.packageName;
            ai.processName = p.packageName;
            if ((flags & PackageManager.GET_META_DATA) != 0 && p.mAppMetaData != null) {
                ai.metaData = p.mAppMetaData;
            }
            return ai;
        }
        return null;
    }

    public static ActivityInfo generateActivityInfo(Activity activity, int flags) {
        if (activity == null) {
            return null;
        }
        Object userState = getDefaultUserState();
        ActivityInfo info = null;
        if (API_LEVEL >= 33 && PackageParserV33.generateActivityInfo != null) {
            info = PackageParserV33.generateActivityInfo.call(activity, flags, userState, myUserId);
        }
        if (info == null && API_LEVEL >= 28 && PackageParserP.generateActivityInfo != null) {
            info = PackageParserP.generateActivityInfo.call(activity, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= M && API_LEVEL < 28 && PackageParserMarshmallow.generateActivityInfo != null) {
            info = PackageParserMarshmallow.generateActivityInfo.call(activity, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= LOLLIPOP_MR1 && API_LEVEL < M && PackageParserLollipop22.generateActivityInfo != null) {
            info = PackageParserLollipop22.generateActivityInfo.call(activity, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= LOLLIPOP && API_LEVEL < LOLLIPOP_MR1 && PackageParserLollipop.generateActivityInfo != null) {
            info = PackageParserLollipop.generateActivityInfo.call(activity, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= JELLY_BEAN_MR1 && API_LEVEL < LOLLIPOP && PackageParserJellyBean17.generateActivityInfo != null) {
            info = PackageParserJellyBean17.generateActivityInfo.call(activity, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= JELLY_BEAN && API_LEVEL < JELLY_BEAN_MR1 && PackageParserJellyBean.generateActivityInfo != null) {
            info = PackageParserJellyBean.generateActivityInfo.call(activity, flags, false, 1, myUserId);
        } else if (info == null && API_LEVEL < JELLY_BEAN && mirror.android.content.pm.PackageParser.generateActivityInfo != null) {
            info = mirror.android.content.pm.PackageParser.generateActivityInfo.call(activity, flags);
        }
        if (info != null) {
            return info;
        }
        ActivityInfo resolved = generateActivityInfoReflectFallback(activity, flags);
        if (resolved != null) {
            return resolved;
        }
        return generateActivityInfoFallback(activity, flags);
    }

    private static ActivityInfo generateActivityInfoReflectFallback(Activity activity, int flags) {
        Object userState = getDefaultUserState();
        try {
            Class<?> parserClass = PackageParser.class;
            for (Method m : parserClass.getDeclaredMethods()) {
                if ("generateActivityInfo".equals(m.getName())) {
                    m.setAccessible(true);
                    Class<?>[] pTypes = m.getParameterTypes();
                    if (pTypes.length == 4 && Activity.class.isAssignableFrom(pTypes[0])
                            && isUserStateCompatible(pTypes[2], userState)) {
                        Object res = m.invoke(null, activity, flags, userState, myUserId);
                        if (res instanceof ActivityInfo) {
                            return (ActivityInfo) res;
                        }
                    } else if (pTypes.length == 2 && Activity.class.isAssignableFrom(pTypes[0])) {
                        Object res = m.invoke(null, activity, flags);
                        if (res instanceof ActivityInfo) {
                            return (ActivityInfo) res;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static ActivityInfo generateActivityInfoFallback(Activity activity, int flags) {
        if (activity == null) {
            return null;
        }
        ActivityInfo info = activity.info;
        ActivityInfo ai = info != null ? new ActivityInfo(info) : new ActivityInfo();
        if (ai.name == null) {
            ai.name = activity.className;
        }
        if (activity.owner != null) {
            if (ai.packageName == null) {
                ai.packageName = activity.owner.packageName;
            }
            if (activity.owner.applicationInfo != null) {
                ai.applicationInfo = generateApplicationInfo(activity.owner, flags);
            }
        }
        if ((flags & PackageManager.GET_META_DATA) != 0 && activity.metaData != null) {
            ai.metaData = activity.metaData;
        }
        return (ai.name != null || info != null) ? ai : null;
    }

    public static ProviderInfo generateProviderInfo(Provider provider, int flags) {
        if (provider == null) {
            return null;
        }
        Object userState = getDefaultUserState();
        ProviderInfo info = null;
        if (API_LEVEL >= 33 && PackageParserV33.generateProviderInfo != null) {
            info = PackageParserV33.generateProviderInfo.call(provider, flags, userState, myUserId);
        }
        if (info == null && API_LEVEL >= 28 && PackageParserP.generateProviderInfo != null) {
            info = PackageParserP.generateProviderInfo.call(provider, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= M && API_LEVEL < 28 && PackageParserMarshmallow.generateProviderInfo != null) {
            info = PackageParserMarshmallow.generateProviderInfo.call(provider, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= LOLLIPOP_MR1 && API_LEVEL < M && PackageParserLollipop22.generateProviderInfo != null) {
            info = PackageParserLollipop22.generateProviderInfo.call(provider, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= LOLLIPOP && API_LEVEL < LOLLIPOP_MR1 && PackageParserLollipop.generateProviderInfo != null) {
            info = PackageParserLollipop.generateProviderInfo.call(provider, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= JELLY_BEAN_MR1 && API_LEVEL < LOLLIPOP && PackageParserJellyBean17.generateProviderInfo != null) {
            info = PackageParserJellyBean17.generateProviderInfo.call(provider, flags, userState, myUserId);
        } else if (info == null && API_LEVEL >= JELLY_BEAN && API_LEVEL < JELLY_BEAN_MR1 && PackageParserJellyBean.generateProviderInfo != null) {
            info = PackageParserJellyBean.generateProviderInfo.call(provider, flags, false, 1, myUserId);
        } else if (info == null && API_LEVEL < JELLY_BEAN && mirror.android.content.pm.PackageParser.generateProviderInfo != null) {
            info = mirror.android.content.pm.PackageParser.generateProviderInfo.call(provider, flags);
        }
        if (info != null) {
            return info;
        }
        ProviderInfo resolved = generateProviderInfoReflectFallback(provider, flags);
        if (resolved != null) {
            return resolved;
        }
        return generateProviderInfoFallback(provider, flags);
    }

    private static ProviderInfo generateProviderInfoReflectFallback(Provider provider, int flags) {
        Object userState = getDefaultUserState();
        try {
            Class<?> parserClass = PackageParser.class;
            for (Method m : parserClass.getDeclaredMethods()) {
                if ("generateProviderInfo".equals(m.getName())) {
                    m.setAccessible(true);
                    Class<?>[] pTypes = m.getParameterTypes();
                    if (pTypes.length == 4 && Provider.class.isAssignableFrom(pTypes[0])
                            && isUserStateCompatible(pTypes[2], userState)) {
                        Object res = m.invoke(null, provider, flags, userState, myUserId);
                        if (res instanceof ProviderInfo) {
                            return (ProviderInfo) res;
                        }
                    } else if (pTypes.length == 2 && Provider.class.isAssignableFrom(pTypes[0])) {
                        Object res = m.invoke(null, provider, flags);
                        if (res instanceof ProviderInfo) {
                            return (ProviderInfo) res;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static ProviderInfo generateProviderInfoFallback(Provider provider, int flags) {
        if (provider == null) {
            return null;
        }
        ProviderInfo info = provider.info;
        ProviderInfo pi = info != null ? new ProviderInfo(info) : new ProviderInfo();
        if (pi.name == null) {
            pi.name = provider.className;
        }
        if (provider.owner != null) {
            if (pi.packageName == null) {
                pi.packageName = provider.owner.packageName;
            }
            if (provider.owner.applicationInfo != null) {
                pi.applicationInfo = generateApplicationInfo(provider.owner, flags);
            }
        }
        if ((flags & PackageManager.GET_META_DATA) != 0 && provider.metaData != null) {
            pi.metaData = provider.metaData;
        }
        return (pi.name != null || info != null) ? pi : null;
    }

    public static PackageInfo generatePackageInfo(Package p, int flags, long firstInstallTime, long lastUpdateTime) {
        if (p == null) {
            return null;
        }
        Object userState = getDefaultUserState();
        int[] gids = getEffectiveGids();
        PackageInfo info = null;
        if (API_LEVEL >= 33 && PackageParserV33.generatePackageInfo != null) {
            info = PackageParserV33.generatePackageInfo.call(p, gids, flags, firstInstallTime, lastUpdateTime, null, userState);
        }
        if (info == null && API_LEVEL >= 28 && PackageParserP.generatePackageInfo != null) {
            info = PackageParserP.generatePackageInfo.call(p, gids, flags, firstInstallTime, lastUpdateTime, null, userState);
        } else if (info == null && API_LEVEL >= M && API_LEVEL < 28 && PackageParserMarshmallow.generatePackageInfo != null) {
            info = PackageParserMarshmallow.generatePackageInfo.call(p, gids, flags, firstInstallTime, lastUpdateTime, null, userState);
        } else if (info == null && API_LEVEL >= LOLLIPOP && API_LEVEL < M) {
            if (PackageParserLollipop22.generatePackageInfo != null) {
                info = PackageParserLollipop22.generatePackageInfo.call(p, gids, flags, firstInstallTime, lastUpdateTime, null, userState);
            } else if (PackageParserLollipop.generatePackageInfo != null) {
                info = PackageParserLollipop.generatePackageInfo.call(p, gids, flags, firstInstallTime, lastUpdateTime, null, userState);
            }
        } else if (info == null && API_LEVEL >= JELLY_BEAN_MR1 && API_LEVEL < LOLLIPOP && PackageParserJellyBean17.generatePackageInfo != null) {
            info = PackageParserJellyBean17.generatePackageInfo.call(p, gids, flags, firstInstallTime, lastUpdateTime, null, userState);
        } else if (info == null && API_LEVEL >= JELLY_BEAN && API_LEVEL < JELLY_BEAN_MR1 && PackageParserJellyBean.generatePackageInfo != null) {
            info = PackageParserJellyBean.generatePackageInfo.call(p, gids, flags, firstInstallTime, lastUpdateTime, null);
        } else if (info == null && API_LEVEL < JELLY_BEAN && mirror.android.content.pm.PackageParser.generatePackageInfo != null) {
            info = mirror.android.content.pm.PackageParser.generatePackageInfo.call(p, gids, flags, firstInstallTime, lastUpdateTime);
        }
        if (info != null) {
            return info;
        }
        PackageInfo resolved = generatePackageInfoReflectFallback(p, flags, firstInstallTime, lastUpdateTime);
        if (resolved != null) {
            return resolved;
        }
        return generatePackageInfoFallback(p, flags, firstInstallTime, lastUpdateTime);
    }

    private static PackageInfo generatePackageInfoReflectFallback(Package p, int flags, long firstInstallTime, long lastUpdateTime) {
        Object userState = getDefaultUserState();
        int[] gids = getEffectiveGids();
        try {
            Class<?> parserClass = PackageParser.class;
            for (Method m : parserClass.getDeclaredMethods()) {
                if ("generatePackageInfo".equals(m.getName())) {
                    m.setAccessible(true);
                    Class<?>[] pTypes = m.getParameterTypes();
                    if (pTypes.length == 7 && Package.class.isAssignableFrom(pTypes[0])
                            && isUserStateCompatible(pTypes[6], userState)) {
                        Object res = m.invoke(null, p, gids, flags, firstInstallTime, lastUpdateTime, null, userState);
                        if (res instanceof PackageInfo) {
                            return (PackageInfo) res;
                        }
                    } else if (pTypes.length == 8 && Package.class.isAssignableFrom(pTypes[0])
                            && isUserStateCompatible(pTypes[6], userState)) {
                        Object res = m.invoke(null, p, gids, flags, firstInstallTime, lastUpdateTime, null, userState, myUserId);
                        if (res instanceof PackageInfo) {
                            return (PackageInfo) res;
                        }
                    } else if (pTypes.length == 5 && Package.class.isAssignableFrom(pTypes[0])) {
                        Object res = m.invoke(null, p, gids, flags, firstInstallTime, lastUpdateTime);
                        if (res instanceof PackageInfo) {
                            return (PackageInfo) res;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static PackageInfo generatePackageInfoFallback(Package p, int flags, long firstInstallTime, long lastUpdateTime) {
        if (p == null) {
            return null;
        }
        PackageInfo pi = new PackageInfo();
        pi.packageName = p.packageName;
        pi.versionCode = p.mVersionCode;
        pi.versionName = p.mVersionName;
        pi.sharedUserId = p.mSharedUserId;
        pi.sharedUserLabel = p.mSharedUserLabel;
        pi.firstInstallTime = firstInstallTime;
        pi.lastUpdateTime = lastUpdateTime;
        pi.gids = getEffectiveGids();
        pi.applicationInfo = generateApplicationInfoFallback(p, flags);
        if ((flags & PackageManager.GET_ACTIVITIES) != 0 && p.activities != null && !p.activities.isEmpty()) {
            ActivityInfo[] res = new ActivityInfo[p.activities.size()];
            int count = 0;
            for (Activity a : p.activities) {
                ActivityInfo ai = generateActivityInfoFallback(a, flags);
                if (ai != null) {
                    res[count++] = ai;
                }
            }
            pi.activities = trimArray(res, count, ActivityInfo.class);
        }
        if ((flags & PackageManager.GET_RECEIVERS) != 0 && p.receivers != null && !p.receivers.isEmpty()) {
            ActivityInfo[] res = new ActivityInfo[p.receivers.size()];
            int count = 0;
            for (Activity r : p.receivers) {
                ActivityInfo ai = generateActivityInfoFallback(r, flags);
                if (ai != null) {
                    res[count++] = ai;
                }
            }
            pi.receivers = trimArray(res, count, ActivityInfo.class);
        }
        if ((flags & PackageManager.GET_SERVICES) != 0 && p.services != null && !p.services.isEmpty()) {
            ServiceInfo[] res = new ServiceInfo[p.services.size()];
            int count = 0;
            for (Service s : p.services) {
                ServiceInfo si = generateServiceInfoFallback(s, flags);
                if (si != null) {
                    res[count++] = si;
                }
            }
            pi.services = trimArray(res, count, ServiceInfo.class);
        }
        if ((flags & PackageManager.GET_PROVIDERS) != 0 && p.providers != null && !p.providers.isEmpty()) {
            ProviderInfo[] res = new ProviderInfo[p.providers.size()];
            int count = 0;
            for (Provider pr : p.providers) {
                ProviderInfo pri = generateProviderInfoFallback(pr, flags);
                if (pri != null) {
                    res[count++] = pri;
                }
            }
            pi.providers = trimArray(res, count, ProviderInfo.class);
        }
        if ((flags & PackageManager.GET_INSTRUMENTATION) != 0 && p.instrumentation != null && !p.instrumentation.isEmpty()) {
            InstrumentationInfo[] res = new InstrumentationInfo[p.instrumentation.size()];
            int count = 0;
            for (Instrumentation inst : p.instrumentation) {
                if (inst != null && inst.info != null) {
                    res[count++] = new InstrumentationInfo(inst.info);
                }
            }
            pi.instrumentation = trimArray(res, count, InstrumentationInfo.class);
        }
        if ((flags & PackageManager.GET_PERMISSIONS) != 0) {
            if (p.permissions != null && !p.permissions.isEmpty()) {
                PermissionInfo[] perms = new PermissionInfo[p.permissions.size()];
                int count = 0;
                for (Permission perm : p.permissions) {
                    if (perm != null && perm.info != null) {
                        perms[count++] = new PermissionInfo(perm.info);
                    }
                }
                pi.permissions = trimArray(perms, count, PermissionInfo.class);
            }
            if (p.requestedPermissions != null && !p.requestedPermissions.isEmpty()) {
                pi.requestedPermissions = p.requestedPermissions.toArray(new String[0]);
            }
        }
        if ((flags & PackageManager.GET_CONFIGURATIONS) != 0) {
            if (p.configPreferences != null && !p.configPreferences.isEmpty()) {
                pi.configPreferences = p.configPreferences.toArray(new ConfigurationInfo[0]);
            }
            if (p.reqFeatures != null && !p.reqFeatures.isEmpty()) {
                pi.reqFeatures = p.reqFeatures.toArray(new FeatureInfo[0]);
            }
        }
        if ((flags & PackageManager.GET_SIGNATURES) != 0 && p.mSignatures != null && p.mSignatures.length > 0) {
            pi.signatures = new Signature[p.mSignatures.length];
            System.arraycopy(p.mSignatures, 0, pi.signatures, 0, p.mSignatures.length);
        }
        return pi;
    }

    @SuppressWarnings("unchecked")
    private static <T> T[] trimArray(T[] array, int count, Class<T> componentType) {
        if (count == 0) {
            return null;
        }
        if (count == array.length) {
            return array;
        }
        T[] trimmed = (T[]) java.lang.reflect.Array.newInstance(componentType, count);
        System.arraycopy(array, 0, trimmed, 0, count);
        return trimmed;
    }

    private static boolean isUserStateCompatible(Class<?> paramType, Object userState) {
        if (userState == null) {
            return true;
        }
        return paramType.isAssignableFrom(userState.getClass());
    }

    public static void collectCertificates(PackageParser parser, Package p, int flags, boolean skipVerify) throws Throwable {
        if (p == null) {
            return;
        }
        if (API_LEVEL >= 33) {
            if (PackageParserV33.collectCertificates != null) {
                PackageParserV33.collectCertificates.callWithException(parser, p, skipVerify);
            } else if (PackageParserP.collectCertificates != null) {
                PackageParserP.collectCertificates.callWithException(parser, p, skipVerify);
            } else {
                collectCertificatesReflectFallback(parser, p, skipVerify);
            }
        } else if (API_LEVEL >= 28) {
            if (PackageParserP.collectCertificates != null) {
                PackageParserP.collectCertificates.callWithException(parser, p, skipVerify);
            } else {
                collectCertificatesReflectFallback(parser, p, skipVerify);
            }
        } else if (API_LEVEL >= N) {
            if (PackageParserNougat.collectCertificates != null) {
                PackageParserNougat.collectCertificates.callWithException(p, flags);
            }
        } else if (API_LEVEL >= M) {
            if (PackageParserMarshmallow.collectCertificates != null) {
                PackageParserMarshmallow.collectCertificates.callWithException(parser, p, flags);
            }
        } else if (API_LEVEL >= LOLLIPOP_MR1) {
            if (PackageParserLollipop22.collectCertificates != null) {
                PackageParserLollipop22.collectCertificates.callWithException(parser, p, flags);
            }
        } else if (API_LEVEL >= LOLLIPOP) {
            if (PackageParserLollipop.collectCertificates != null) {
                PackageParserLollipop.collectCertificates.callWithException(parser, p, flags);
            }
        } else if (API_LEVEL >= JELLY_BEAN_MR1) {
            if (PackageParserJellyBean17.collectCertificates != null) {
                PackageParserJellyBean17.collectCertificates.callWithException(parser, p, flags);
            }
        } else if (API_LEVEL >= JELLY_BEAN) {
            if (PackageParserJellyBean.collectCertificates != null) {
                PackageParserJellyBean.collectCertificates.callWithException(parser, p, flags);
            }
        } else {
            if (mirror.android.content.pm.PackageParser.collectCertificates != null) {
                mirror.android.content.pm.PackageParser.collectCertificates.call(parser, p, flags);
            }
        }
    }

    private static void collectCertificatesReflectFallback(PackageParser parser, Package p, boolean skipVerify) {
        try {
            Method m = PackageParser.class.getDeclaredMethod("collectCertificates", Package.class, boolean.class);
            m.setAccessible(true);
            m.invoke(null, p, skipVerify);
        } catch (Throwable t1) {
            try {
                Method m2 = PackageParser.class.getDeclaredMethod("collectCertificates", Package.class, int.class);
                m2.setAccessible(true);
                m2.invoke(parser, p, 0);
            } catch (Throwable ignored) {
            }
        }
    }
}
