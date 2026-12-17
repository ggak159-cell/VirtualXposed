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

    // Structured failure codes (Phase 9+)
    public static final String APP_INSTALL_FAILED = "APP_INSTALL_FAILED";
    public static final String PACKAGE_PARSE_FAILED = "PACKAGE_PARSE_FAILED";
    public static final String LAUNCH_ACTIVITY_NOT_FOUND = "LAUNCH_ACTIVITY_NOT_FOUND";
    public static final String STUB_ACTIVITY_FAILED = "STUB_ACTIVITY_FAILED";
    public static final String PROVIDER_INITIALIZATION_FAILED = "PROVIDER_INITIALIZATION_FAILED";
    public static final String VIRTUAL_PROCESS_START_FAILED = "VIRTUAL_PROCESS_START_FAILED";
    public static final String APPLICATION_BIND_FAILED = "APPLICATION_BIND_FAILED";
    public static final String CLASSLOADER_INITIALIZATION_FAILED = "CLASSLOADER_INITIALIZATION_FAILED";
    public static final String NATIVE_ENGINE_INITIALIZATION_FAILED = "NATIVE_ENGINE_INITIALIZATION_FAILED";
    public static final String XPOSED_FRAMEWORK_INITIALIZATION_FAILED = "XPOSED_FRAMEWORK_INITIALIZATION_FAILED";
    public static final String SYSTEM_APP_UNSUPPORTED = "SYSTEM_APP_UNSUPPORTED";
    public static final String SERVER_CONNECTION_LOST = "SERVER_CONNECTION_LOST";
    public static final String FRAMEWORK_HOOK_FAILED = "FRAMEWORK_HOOK_FAILED";

    // Bundle transport keys shared between server & client launch pipeline
    public static final String EXTRA_ERROR_CODE = "_VA_|_error_code_";
    public static final String EXTRA_ERROR_MESSAGE = "_VA_|_error_message_";
    public static final String EXTRA_PACKAGE_NAME = "_VA_|_error_package_";
    public static final String EXTRA_USER_ID = "_VA_|_error_user_id_";
    public static final String EXTRA_TIMESTAMP_MS = "_VA_|_error_timestamp_";
    public static final String EXTRA_TIMELINE = "_VA_|_error_timeline_";

    public enum LaunchStage {
        PREPARE_REQUEST,
        PM_RESOLVE,
        COMPATIBILITY_CHECK,
        PROCESS_START,
        STUB_PROVIDER_INIT,
        CLIENT_ATTACH,
        CLIENT_BIND,
        STUB_ACTIVITY_LAUNCH,
        HCALLBACK_INTERCEPT,
        ACTIVITY_CREATED,
        ACTIVITY_RESUMED,
        CALLBACK_OPENED,
        LAUNCH_FAILED
    }

    public static final class LaunchStageEvent {
        public final LaunchStage stage;
        public final long timestampMs;
        public final String component;
        public final String detail;

        public LaunchStageEvent(LaunchStage stage, long timestampMs, String component, String detail) {
            this.stage = stage;
            this.timestampMs = timestampMs;
            this.component = component;
            this.detail = detail;
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder(stage.name());
            if (component != null && !component.isEmpty()) {
                sb.append('[').append(component).append(']');
            }
            if (detail != null && !detail.isEmpty()) {
                sb.append(": ").append(detail);
            }
            return sb.toString();
        }
    }

    public static final class LaunchTimeline {
        public final String packageName;
        public final int userId;
        public final long startedAtMs;
        private final List<LaunchStageEvent> events = new ArrayList<>();

        LaunchTimeline(String packageName, int userId, long startedAtMs) {
            this.packageName = packageName;
            this.userId = userId;
            this.startedAtMs = startedAtMs;
        }

        void add(LaunchStage stage, String component, String detail) {
            synchronized (events) {
                if (events.size() >= 32) {
                    events.remove(0);
                }
                events.add(new LaunchStageEvent(stage, System.currentTimeMillis(), component, detail));
            }
        }

        public List<LaunchStageEvent> getEvents() {
            synchronized (events) {
                return Collections.unmodifiableList(new ArrayList<>(events));
            }
        }

        public LaunchStageEvent getLastEvent() {
            synchronized (events) {
                return events.isEmpty() ? null : events.get(events.size() - 1);
            }
        }

        public String formatSummary() {
            synchronized (events) {
                if (events.isEmpty()) {
                    return null;
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < events.size(); i++) {
                    if (i > 0) {
                        sb.append(" -> ");
                    }
                    LaunchStageEvent e = events.get(i);
                    sb.append(e.stage.name());
                    if (i == events.size() - 1 && e.detail != null && !e.detail.isEmpty()) {
                        sb.append(" (").append(e.detail).append(')');
                    }
                }
                return sb.toString();
            }
        }
    }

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

    private static final int MAX_TIMELINES = 32;
    private static final List<DiagnosticRecord> sRecords = new ArrayList<>();
    private static final java.util.Map<String, LaunchTimeline> sTimelines = new java.util.LinkedHashMap<>();

    private Diagnostics() {
    }

    private static String timelineKey(String packageName, int userId) {
        return (packageName != null ? packageName : "") + ":" + userId;
    }

    public static void beginLaunchTimeline(String packageName, int userId, String component, String detail) {
        if (packageName == null || packageName.isEmpty()) {
            return;
        }
        String key = timelineKey(packageName, userId);
        LaunchTimeline timeline = new LaunchTimeline(packageName, userId, System.currentTimeMillis());
        timeline.add(LaunchStage.PREPARE_REQUEST, component, detail);
        synchronized (sTimelines) {
            sTimelines.remove(key);
            if (sTimelines.size() >= MAX_TIMELINES) {
                String oldestKey = sTimelines.keySet().iterator().next();
                sTimelines.remove(oldestKey);
            }
            sTimelines.put(key, timeline);
        }
    }

    public static void recordLaunchStage(String packageName, int userId, LaunchStage stage, String component, String detail) {
        if (packageName == null || packageName.isEmpty() || stage == null) {
            return;
        }
        String key = timelineKey(packageName, userId);
        LaunchTimeline timeline;
        synchronized (sTimelines) {
            timeline = sTimelines.get(key);
            if (timeline == null) {
                timeline = new LaunchTimeline(packageName, userId, System.currentTimeMillis());
                if (sTimelines.size() >= MAX_TIMELINES) {
                    String oldestKey = sTimelines.keySet().iterator().next();
                    sTimelines.remove(oldestKey);
                }
                sTimelines.put(key, timeline);
            }
        }
        timeline.add(stage, component, detail);
    }

    public static LaunchTimeline getLaunchTimeline(String packageName, int userId) {
        if (packageName == null || packageName.isEmpty()) {
            return null;
        }
        synchronized (sTimelines) {
            LaunchTimeline exact = sTimelines.get(timelineKey(packageName, userId));
            if (exact != null) {
                return exact;
            }
            for (LaunchTimeline timeline : sTimelines.values()) {
                if (packageName.equals(timeline.packageName)) {
                    return timeline;
                }
            }
            return null;
        }
    }

    public static String formatLaunchTimelineSummary(String packageName, int userId) {
        LaunchTimeline timeline = getLaunchTimeline(packageName, userId);
        return timeline != null ? timeline.formatSummary() : null;
    }

    public static String mergeTimelineSummaries(String primarySummary, String secondarySummary) {
        if (primarySummary == null || primarySummary.isEmpty()) {
            return secondarySummary;
        }
        if (secondarySummary == null || secondarySummary.isEmpty() || primarySummary.equals(secondarySummary)) {
            return primarySummary;
        }
        String[] partsA = primarySummary.split(" -> ");
        String[] partsB = secondarySummary.split(" -> ");
        java.util.LinkedHashMap<String, String> merged = new java.util.LinkedHashMap<>();
        for (String part : partsA) {
            String trimmed = part != null ? part.trim() : "";
            if (!trimmed.isEmpty()) {
                String key = stageTokenKey(trimmed);
                merged.put(key, trimmed);
            }
        }
        for (String part : partsB) {
            String trimmed = part != null ? part.trim() : "";
            if (!trimmed.isEmpty()) {
                String key = stageTokenKey(trimmed);
                String existing = merged.get(key);
                if (existing == null || trimmed.length() > existing.length()) {
                    merged.put(key, trimmed);
                }
            }
        }
        if (merged.isEmpty()) {
            return primarySummary;
        }
        StringBuilder sb = new StringBuilder();
        for (String entry : merged.values()) {
            if (sb.length() > 0) {
                sb.append(" -> ");
            }
            sb.append(entry);
        }
        return sb.toString();
    }

    private static String stageTokenKey(String stageSegment) {
        int spaceIdx = stageSegment.indexOf(' ');
        return spaceIdx > 0 ? stageSegment.substring(0, spaceIdx) : stageSegment;
    }

    public static void clearLaunchTimeline(String packageName, int userId) {
        if (packageName == null || packageName.isEmpty()) {
            return;
        }
        synchronized (sTimelines) {
            sTimelines.remove(timelineKey(packageName, userId));
        }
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
        String resolvedPkg = resolvePackageName(targetIntent, packageName);
        DiagnosticRecord rec = recordForPackage(code, component, resolvedPkg, userId, summary, error);
        recordLaunchStage(resolvedPkg, userId, LaunchStage.LAUNCH_FAILED, component, rec.toString());
        String formatted = rec.toString();
        notifyUiCallbackFailed(targetIntent, resolvedPkg, userId, rec.code, formatted);
        forwardLaunchDiagnosticToServer(resolvedPkg, userId, rec.code, formatted);
        return rec;
    }

    public static DiagnosticRecord reportLaunchFailure(Intent targetIntent, String packageName, int userId,
                                                       String code, String component, String summary, String detail) {
        String resolvedPkg = resolvePackageName(targetIntent, packageName);
        DiagnosticRecord rec = recordForPackage(code, component, resolvedPkg, userId, summary, detail);
        recordLaunchStage(resolvedPkg, userId, LaunchStage.LAUNCH_FAILED, component, rec.toString());
        String formatted = rec.toString();
        notifyUiCallbackFailed(targetIntent, resolvedPkg, userId, rec.code, formatted);
        forwardLaunchDiagnosticToServer(resolvedPkg, userId, rec.code, formatted);
        return rec;
    }

    private static String resolvePackageName(Intent targetIntent, String packageName) {
        if (packageName != null && !packageName.isEmpty()) {
            return packageName;
        }
        if (targetIntent != null) {
            if (targetIntent.getPackage() != null && !targetIntent.getPackage().isEmpty()) {
                return targetIntent.getPackage();
            }
            if (targetIntent.getComponent() != null) {
                return targetIntent.getComponent().getPackageName();
            }
        }
        return packageName;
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
        StringBuilder sb = new StringBuilder(error.getClass().getSimpleName());
        if (error.getMessage() != null && !error.getMessage().isEmpty()) {
            sb.append(": ").append(error.getMessage());
        }
        Throwable cause = error.getCause();
        if (cause != null && cause != error) {
            sb.append(" <- ").append(cause.getClass().getSimpleName());
            if (cause.getMessage() != null && !cause.getMessage().isEmpty()) {
                sb.append(": ").append(cause.getMessage());
            }
        }
        return sb.toString();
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

    public static DiagnosticRecord getLastGlobalError() {
        synchronized (sRecords) {
            for (int i = sRecords.size() - 1; i >= 0; i--) {
                DiagnosticRecord rec = sRecords.get(i);
                if (rec.packageName == null || rec.packageName.isEmpty()) {
                    return rec;
                }
            }
        }
        return null;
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
     * Returns the most recent diagnostic strictly scoped to {@code packageName}.
     * Global errors (such as Xposed/SandXposed initialization diagnostics) and
     * records scoped to other packages are never returned here.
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
                if (rec.packageName == null && containsPackageMention(rec.summary, packageName)) {
                    return rec;
                }
            }
        }
        return null;
    }

    private static boolean containsPackageMention(String text, String packageName) {
        if (text == null || packageName == null || packageName.isEmpty()) {
            return false;
        }
        int idx = text.indexOf(packageName);
        while (idx >= 0) {
            boolean startOk = idx == 0 || !isPackageIdentifierChar(text.charAt(idx - 1));
            int endIdx = idx + packageName.length();
            boolean endOk = endIdx == text.length() || !isPackageIdentifierChar(text.charAt(endIdx));
            if (startOk && endOk) {
                return true;
            }
            idx = text.indexOf(packageName, idx + 1);
        }
        return false;
    }

    private static boolean isPackageIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '.';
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
        synchronized (sTimelines) {
            sTimelines.clear();
        }
    }
}
