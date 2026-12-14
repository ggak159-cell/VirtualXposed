package com.lody.virtual.helper;

import android.os.Bundle;

import com.lody.virtual.helper.utils.VLog;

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

    public static final class DiagnosticRecord {
        public final String code;
        public final String component;
        public final String summary;
        public final String detail;
        public final long timestampMs;

        public DiagnosticRecord(String code, String component, String summary, String detail, long timestampMs) {
            this.code = code;
            this.component = component;
            this.summary = summary;
            this.detail = detail;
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
        String detail = error != null
                ? (error.getClass().getSimpleName() + (error.getMessage() != null ? ": " + error.getMessage() : ""))
                : null;
        return record(code, component, summary, detail, error);
    }

    public static DiagnosticRecord record(String code, String component, String summary, String detail) {
        return record(code, component, summary, detail, null);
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

    private static DiagnosticRecord record(String code, String component, String summary, String detail, Throwable error) {
        String safeCode = code != null ? code : "UNKNOWN_ERROR";
        String safeComponent = component != null ? component : "UnknownComponent";
        String safeSummary = summary != null ? summary : "";
        DiagnosticRecord rec = new DiagnosticRecord(
                safeCode,
                safeComponent,
                safeSummary,
                detail,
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
