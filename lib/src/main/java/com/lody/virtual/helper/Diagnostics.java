package com.lody.virtual.helper;

import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.helper.compat.BundleCompat;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.server.interfaces.IUiCallback;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Centralized diagnostic error tracking for the VirtualXposed engine,
 * launch pipeline, framework hooks, and native subsystem.
 */
public final class Diagnostics {

    private static final String TAG = "VA-Diagnostics";
    private static final int MAX_RECORDS = 64;

    // Structured failure codes (Phase 9)
    public static final String APP_INSTALL_FAILED = "APP_INSTALL_FAILED";
    public static final String PACKAGE_PARSE_FAILED = "PACKAGE_PARSE_FAILED";
    public static final String LAUNCH_ACTIVITY_NOT_FOUND = "LAUNCH_ACTIVITY_NOT_FOUND";
    public static final String STUB_ACTIVITY_FAILED = "STUB_ACTIVITY_FAILED";
    public static final String VIRTUAL_PROCESS_START_FAILED = "VIRTUAL_PROCESS_START_FAILED";
    public static final String APPLICATION_BIND_FAILED = "APPLICATION_BIND_FAILED";
    public static final String CLASSLOADER_INITIALIZATION_FAILED = "CLASSLOADER_INITIALIZATION_FAILED";
    public static final String NATIVE_ENGINE_INITIALIZATION_FAILED = "NATIVE_ENGINE_INITIALIZATION_FAILED";
    public static final String FRAMEWORK_HOOK_FAILED = "FRAMEWORK_HOOK_FAILED";

    // Bundle transport keys shared between server & client launch pipeline
    public static final String EXTRA_ERROR_CODE = "_VA_|_error_code_";
    public static final String EXTRA_ERROR_MESSAGE = "_VA_|_error_message_";
    public static final String EXTRA_PACKAGE_NAME = "_VA_|_error_package_";
    public static final String EXTRA_USER_ID = "_VA_|_error_user_id_";
    public static final String EXTRA_TIMESTAMP_MS = "_VA_|_error_timestamp_";

    public static final class DiagnosticRecord {
        public final String code;
        public final String component;
        public final String summary;
        public final String detail;
        public final String packageName;
        public final int userId;
        public final long timestampMs;

        public DiagnosticRecord(String code, String component, String summary, String detail, long timestampMs) {
            this(code, component, summary, detail, null, -1, timestampMs);
        }

        public DiagnosticRecord(String code, String component, String summary, String detail,
                                String packageName, int userId, long timestampMs) {
            this.code = code;
            this.component = component;
            this.summary = summary;
            this.detail = detail;
            this.packageName = packageName;
            this.userId = userId;
            this.timestampMs = timestampMs;
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append('[').append(code).append("] ").append(component).append(": ").append(summary);
            if (detail != null && !detail.isEmpty()) {
                sb.append(" (").append(detail).append(')');
            }
            return sb.toString();
        }
    }

    private static final List<DiagnosticRecord> sRecords = new ArrayList<>();

    private Diagnostics() {
    }

    public static DiagnosticRecord record(String code, String summary, Throwable error) {
        return record(code, inferCallerComponent(), summary, error);
    }

    public static DiagnosticRecord record(String code, String component, String summary, Throwable error) {
        return recordForPackage(code, component, null, -1, summary, error);
    }

    public static DiagnosticRecord record(String code, String component, String summary, String detail) {
        return recordForPackage(code, component, null, -1, summary, detail);
    }

    public static DiagnosticRecord recordForPackage(String code, String component, String packageName, int userId,
                                                    String summary, Throwable error) {
        String detail = formatThrowable(error);
        return recordInternal(code, component, packageName, userId, summary, detail, error);
    }

    public static DiagnosticRecord recordForPackage(String code, String component, String packageName, int userId,
                                                    String summary, String detail) {
        return recordInternal(code, component, packageName, userId, summary, detail, null);
    }

    /**
     * Records a package-scoped launch failure locally, notifies any attached UI callback binder,
     * and forwards the diagnostic to the virtual server process (:x) when reachable.
     */
    public static DiagnosticRecord reportLaunchFailure(Intent targetIntent, String packageName, int userId,
                                                       String code, String component, String summary, Throwable error) {
        DiagnosticRecord rec = recordForPackage(code, component, packageName, userId, summary, error);
        String formatted = rec.toString();
        notifyUiCallbackFailed(targetIntent, packageName, userId, rec.code, formatted);
        forwardLaunchDiagnosticToServer(packageName, userId, rec.code, formatted);
        return rec;
    }

    public static DiagnosticRecord reportLaunchFailure(Intent targetIntent, String packageName, int userId,
                                                       String code, String component, String summary, String detail) {
        DiagnosticRecord rec = recordForPackage(code, component, packageName, userId, summary, detail);
        String formatted = rec.toString();
        notifyUiCallbackFailed(targetIntent, packageName, userId, rec.code, formatted);
        forwardLaunchDiagnosticToServer(packageName, userId, rec.code, formatted);
        return rec;
    }

    public static void notifyUiCallbackFailed(Intent targetIntent, String packageName, int userId,
                                              String code, String detail) {
        if (targetIntent == null) {
            return;
        }
        try {
            Bundle bundle = targetIntent.getBundleExtra("_VA_|_sender_");
            if (bundle == null) {
                return;
            }
            IBinder callbackToken = BundleCompat.getBinder(bundle, "_VA_|_ui_callback_");
            IUiCallback callback = callbackToken != null ? IUiCallback.Stub.asInterface(callbackToken) : null;
            if (callback != null) {
                callback.onAppLaunchFailed(packageName, userId, code, detail);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void forwardLaunchDiagnosticToServer(String packageName, int userId, String code, String message) {
        try {
            VActivityManager.get().reportLaunchDiagnostic(packageName, userId, code, message);
        } catch (Throwable ignored) {
        }
    }

    private static String formatThrowable(Throwable error) {
        if (error == null) {
            return null;
        }
        return error.getClass().getSimpleName() + (error.getMessage() != null ? ": " + error.getMessage() : "");
    }

    private static String inferCallerComponent() {
        try {
            StackTraceElement[] stack = Thread.currentThread().getStackTrace();
            for (StackTraceElement el : stack) {
                String cls = el.getClassName();
                if (!cls.equals(Diagnostics.class.getName())
                        && !cls.startsWith("java.lang.")
                        && !cls.startsWith("dalvik.system.")) {
                    int dot = cls.lastIndexOf('.');
                    return dot >= 0 ? cls.substring(dot + 1) : cls;
                }
            }
        } catch (Throwable ignored) {
            // Fall through to default name
        }
        return "VirtualEngine";
    }

    private static DiagnosticRecord recordInternal(String code, String component, String packageName, int userId,
                                                   String summary, String detail, Throwable error) {
        String safeCode = code != null ? code : "UNKNOWN_ERROR";
        String safeComponent = component != null ? component : "UnknownComponent";
        String safeSummary = summary != null ? summary : "";
        DiagnosticRecord rec = new DiagnosticRecord(
                safeCode,
                safeComponent,
                safeSummary,
                detail,
                packageName,
                userId,
                System.currentTimeMillis()
        );
        synchronized (sRecords) {
            if (sRecords.size() >= MAX_RECORDS) {
                sRecords.remove(0);
            }
            sRecords.add(rec);
        }
        if (error != null) {
            VLog.e(TAG, "[%s][%s] %s | %s\n%s",
                    safeCode,
                    safeComponent,
                    safeSummary,
                    detail != null ? detail : "",
                    VLog.getStackTraceString(error));
        } else {
            VLog.w(TAG, "[%s][%s] %s%s",
                    safeCode,
                    safeComponent,
                    safeSummary,
                    detail != null && !detail.isEmpty() ? " | " + detail : "");
        }
        return rec;
    }

    public static void writeErrorToBundle(Bundle bundle, String code, String message) {
        if (bundle == null) {
            return;
        }
        if (code != null) {
            bundle.putString(EXTRA_ERROR_CODE, code);
        }
        if (message != null) {
            bundle.putString(EXTRA_ERROR_MESSAGE, message);
        }
    }

    public static DiagnosticRecord getLastError() {
        synchronized (sRecords) {
            if (sRecords.isEmpty()) {
                return null;
            }
            return sRecords.get(sRecords.size() - 1);
        }
    }

    public static DiagnosticRecord getLastError(String code) {
        if (code == null) {
            return getLastError();
        }
        synchronized (sRecords) {
            for (int i = sRecords.size() - 1; i >= 0; i--) {
                DiagnosticRecord rec = sRecords.get(i);
                if (code.equals(rec.code)) {
                    return rec;
                }
            }
        }
        return null;
    }

    /**
     * Returns the most recent diagnostic relevant to {@code packageName}.
     * Records explicitly scoped to a different package are never returned.
     */
    public static DiagnosticRecord getLastErrorForPackage(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return getLastError();
        }
        synchronized (sRecords) {
            for (int i = sRecords.size() - 1; i >= 0; i--) {
                DiagnosticRecord rec = sRecords.get(i);
                if (packageName.equals(rec.packageName)) {
                    return rec;
                }
            }
            for (int i = sRecords.size() - 1; i >= 0; i--) {
                DiagnosticRecord rec = sRecords.get(i);
                if (rec.packageName == null && rec.summary != null && rec.summary.contains(packageName)) {
                    return rec;
                }
            }
            for (int i = sRecords.size() - 1; i >= 0; i--) {
                DiagnosticRecord rec = sRecords.get(i);
                if (rec.packageName == null) {
                    return rec;
                }
            }
        }
        return null;
    }

    public static List<DiagnosticRecord> getRecentRecords() {
        synchronized (sRecords) {
            return Collections.unmodifiableList(new ArrayList<>(sRecords));
        }
    }

    public static void clear() {
        synchronized (sRecords) {
            sRecords.clear();
        }
    }
}
