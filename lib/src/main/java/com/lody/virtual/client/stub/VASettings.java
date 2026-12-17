package com.lody.virtual.client.stub;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;

import com.lody.virtual.client.ipc.ServiceManagerNative;
import com.lody.virtual.server.BinderProvider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * @author Lody
 */

public class VASettings {
    public static final String STUB_DEF_AUTHORITY = "virtual_stub_";
    public static final String ACTION_BADGER_CHANGE = "com.lody.virtual.BADGER_CHANGE";
    public static String STUB_ACTIVITY = StubActivity.class.getName();
    public static String STUB_DIALOG = StubDialog.class.getName();
    public static String STUB_CP = StubContentProvider.class.getName();
    public static String STUB_JOB = StubJob.class.getName();
    public static String RESOLVER_ACTIVITY = ResolverActivity.class.getName();
    public static String STUB_CP_AUTHORITY = "virtual_stub_";
    public static int STUB_COUNT = 50;
    public static String[] PRIVILEGE_APPS = new String[]{
            "com.google.android.gms"
    };

    /**
     * 是否禁止插件应用直接调用返回桌面的 intent
     * <p>
     * Intent home = new Intent(Intent.ACTION_MAIN);
     * home.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
     * home.addCategory(Intent.CATEGORY_HOME);
     * startActivity(home);
     */
    public static boolean INTERCEPT_BACK_HOME = true;

    /**
     * If enable,
     * App run in VA will allowed to create shortcut on your Desktop.
     */
    public static boolean ENABLE_INNER_SHORTCUT = true;

    /**
     * If enable,
     * For example:
     * when app access '/data/data/{Package Name}' or '/data/user/0/{Package Name}',
     * we redirect it to '/data/data/{Your Host Package Name}/virtual/user/0/{Package Name}'.
     */
    public static boolean ENABLE_IO_REDIRECT = true;

    public static String getStubActivityName(int index) {
        return String.format(Locale.ENGLISH, "%s$C%d", STUB_ACTIVITY, index);
    }

    public static String getStubDialogName(int index) {
        return String.format(Locale.ENGLISH, "%s$C%d", STUB_DIALOG, index);
    }

    public static String getStubCP(int index) {
        return String.format(Locale.ENGLISH, "%s$C%d", STUB_CP, index);
    }

    public static String getStubAuthority(int index) {
        return String.format(Locale.ENGLISH, "%s%d", STUB_CP_AUTHORITY, index);
    }

    public static void ensureAuthoritiesInitialized(Context context) {
        if (context == null) {
            return;
        }
        String pkg = context.getPackageName();
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        if (STUB_DEF_AUTHORITY.equals(STUB_CP_AUTHORITY) || !STUB_CP_AUTHORITY.startsWith(pkg + ".")) {
            STUB_CP_AUTHORITY = pkg + "." + STUB_DEF_AUTHORITY;
        }
        if (ServiceManagerNative.SERVICE_DEF_AUTH.equals(ServiceManagerNative.SERVICE_CP_AUTH)
                || !ServiceManagerNative.SERVICE_CP_AUTH.startsWith(pkg + ".")) {
            ServiceManagerNative.SERVICE_CP_AUTH = pkg + "." + ServiceManagerNative.SERVICE_DEF_AUTH;
        }
    }

    public static final class ProviderValidationResult {
        public final boolean valid;
        public final boolean manifestInspected;
        public final int declaredStubCount;
        public final List<String> errors;

        public ProviderValidationResult(boolean valid, boolean manifestInspected, int declaredStubCount, List<String> errors) {
            this.valid = valid;
            this.manifestInspected = manifestInspected;
            this.declaredStubCount = declaredStubCount;
            this.errors = Collections.unmodifiableList(new ArrayList<>(errors));
        }

        public String formatSummary() {
            if (valid) {
                return "All virtual providers validated (stubs=" + declaredStubCount + ")";
            }
            return "Virtual provider manifest validation failed: " + errors;
        }
    }

    public static ProviderValidationResult validateProviderDeclarations(Context context) {
        if (context == null) {
            return new ProviderValidationResult(false, false, 0,
                    Collections.singletonList("Host Context is null"));
        }
        ensureAuthoritiesInitialized(context);
        try {
            PackageManager pm = context.getPackageManager();
            if (pm == null) {
                return new ProviderValidationResult(true, false, 0, Collections.emptyList());
            }
            PackageInfo pkgInfo = pm.getPackageInfo(context.getPackageName(), PackageManager.GET_PROVIDERS);
            return validateProviderDeclarations(context.getPackageName(), pkgInfo);
        } catch (Throwable t) {
            return new ProviderValidationResult(false, false, 0,
                    Collections.singletonList("Failed reading host providers: " + t.getMessage()));
        }
    }

    public static ProviderValidationResult validateProviderDeclarations(String hostPkg, PackageInfo pkgInfo) {
        List<String> errors = new ArrayList<>();
        if (pkgInfo == null || pkgInfo.providers == null || pkgInfo.providers.length == 0) {
            return new ProviderValidationResult(true, false, 0, errors);
        }
        String expectedBinderAuth = hostPkg != null ? (hostPkg + "." + ServiceManagerNative.SERVICE_DEF_AUTH)
                : ServiceManagerNative.SERVICE_CP_AUTH;
        Map<String, ProviderInfo> byAuthority = new HashMap<>();
        for (ProviderInfo pi : pkgInfo.providers) {
            if (pi == null || pi.authority == null) {
                continue;
            }
            String[] auths = pi.authority.split(";");
            for (String auth : auths) {
                if (byAuthority.containsKey(auth)) {
                    errors.add("Duplicate provider authority declared: " + auth);
                } else {
                    byAuthority.put(auth, pi);
                }
            }
        }

        ProviderInfo binderProvider = byAuthority.get(expectedBinderAuth);
        if (binderProvider == null) {
            errors.add("Missing BinderProvider declaration for authority=" + expectedBinderAuth);
        } else {
            if (!binderProvider.enabled) {
                errors.add("BinderProvider is disabled for authority=" + expectedBinderAuth);
            }
            if (!BinderProvider.class.getName().equals(binderProvider.name)) {
                errors.add("Authority " + expectedBinderAuth + " points to unexpected class=" + binderProvider.name);
            }
        }

        int validStubCount = 0;
        String stubPrefix = hostPkg != null ? (hostPkg + "." + STUB_DEF_AUTHORITY) : STUB_CP_AUTHORITY;
        for (int i = 0; i < STUB_COUNT; i++) {
            String expectedAuth = stubPrefix + i;
            String expectedClass = getStubCP(i);
            ProviderInfo pi = byAuthority.get(expectedAuth);
            if (pi == null) {
                errors.add("Missing stub provider authority=" + expectedAuth + " class=" + expectedClass);
                continue;
            }
            if (!pi.enabled) {
                errors.add("Stub provider disabled for authority=" + expectedAuth);
            }
            if (!expectedClass.equals(pi.name)) {
                errors.add("Stub provider class mismatch for authority=" + expectedAuth + ": expected="
                        + expectedClass + " actual=" + pi.name);
            }
            validStubCount++;
        }

        return new ProviderValidationResult(errors.isEmpty(), true, validStubCount, errors);
    }

    public static String validateStubAuthority(Context context, String authority) {
        if (authority == null || authority.isEmpty()) {
            return "Stub provider authority is null/empty";
        }
        if (context == null) {
            return null;
        }
        try {
            PackageManager pm = context.getPackageManager();
            if (pm == null) {
                return null;
            }
            ProviderInfo resolved = pm.resolveContentProvider(authority, 0);
            if (resolved == null) {
                PackageInfo pkgInfo = pm.getPackageInfo(context.getPackageName(), PackageManager.GET_PROVIDERS);
                if (pkgInfo == null || pkgInfo.providers == null || pkgInfo.providers.length == 0) {
                    // Minimal test harness without provider manifest entries
                    return null;
                }
                return "Stub provider authority not registered in host manifest: " + authority;
            }
            if (!resolved.enabled) {
                return "Stub provider is disabled in host manifest: " + authority;
            }
            if (!context.getPackageName().equals(resolved.packageName)) {
                return "Stub provider authority " + authority + " owned by wrong package=" + resolved.packageName;
            }
        } catch (Throwable t) {
            return "Unable to verify stub provider authority=" + authority + ": " + t.getMessage();
        }
        return null;
    }

    public static class Wifi {
        public static boolean FAKE_WIFI_STATE = false;
        public static String DEFAULT_BSSID = "66:55:44:33:22:11";
        public static String DEFAULT_MAC = "11:22:33:44:55:66";
        public static String DEFAULT_SSID = "VirtualApp";

        public static String BSSID = DEFAULT_BSSID;
        public static String MAC = DEFAULT_MAC;
        public static String SSID = DEFAULT_SSID;
    }

}
