package com.lody.virtual.helper;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * Tracks independent initialization states for each virtualization and hooking
 * subsystem so Xposed/ART-hooking unavailability never blocks standard cloned apps.
 */
public final class SubsystemState {

    public enum Subsystem {
        VIRTUAL_APP_MANAGER("Virtual Application Manager", false),
        PACKAGE_PARSER("Package Parser", false),
        VIRTUAL_PROCESS_MANAGER("Virtual Process Manager", false),
        ACTIVITY_LAUNCH("Activity Launching", false),
        CLASS_LOADER("ClassLoader Initialization", false),
        NATIVE_ENGINE("Native Engine", false),
        PACKAGE_MANAGER("Virtual Package Manager", false),
        USER_MANAGER("Virtual User Manager", false),
        ACCOUNT_MANAGER("Virtual Account Manager", true),
        XPOSED_FRAMEWORK("Xposed Framework", true),
        XPOSED_MODULE_LOADING("Xposed Module Loading", true);

        public final String displayName;
        public final boolean optionalForStandardApps;

        Subsystem(String displayName, boolean optionalForStandardApps) {
            this.displayName = displayName;
            this.optionalForStandardApps = optionalForStandardApps;
        }
    }

    public enum Status {
        UNINITIALIZED,
        INITIALIZED,
        DEGRADED,
        DISABLED_UNSUPPORTED,
        FAILED
    }

    public static final class StateSnapshot {
        public final Subsystem subsystem;
        public final Status status;
        public final String backend;
        public final String detail;
        public final long updatedAtMs;

        public StateSnapshot(Subsystem subsystem, Status status, String backend, String detail, long updatedAtMs) {
            this.subsystem = subsystem;
            this.status = status;
            this.backend = backend;
            this.detail = detail;
            this.updatedAtMs = updatedAtMs;
        }

        public boolean isUsableForStandardApps() {
            if (subsystem.optionalForStandardApps) {
                return true;
            }
            return status != Status.FAILED;
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append(subsystem.name()).append('=').append(status.name());
            if (backend != null && !backend.isEmpty()) {
                sb.append(" [").append(backend).append(']');
            }
            if (detail != null && !detail.isEmpty()) {
                sb.append(": ").append(detail);
            }
            return sb.toString();
        }
    }

    private static final Map<Subsystem, StateSnapshot> sStates = new EnumMap<>(Subsystem.class);

    static {
        initDefaultsLocked();
    }

    private SubsystemState() {
    }

    private static void initDefaultsLocked() {
        for (Subsystem s : Subsystem.values()) {
            sStates.put(s, new StateSnapshot(s, Status.UNINITIALIZED, null, null, 0L));
        }
    }

    public static void markInitialized(Subsystem subsystem, String backend, String detail) {
        update(subsystem, Status.INITIALIZED, backend, detail);
    }

    public static void markDegraded(Subsystem subsystem, String backend, String detail) {
        update(subsystem, Status.DEGRADED, backend, detail);
    }

    public static void markUnsupported(Subsystem subsystem, String backend, String detail) {
        update(subsystem, Status.DISABLED_UNSUPPORTED, backend, detail);
    }

    public static void markFailed(Subsystem subsystem, String backend, String detail) {
        update(subsystem, Status.FAILED, backend, detail);
    }

    private static void update(Subsystem subsystem, Status status, String backend, String detail) {
        if (subsystem == null || status == null) {
            return;
        }
        synchronized (sStates) {
            sStates.put(subsystem, new StateSnapshot(subsystem, status, backend, detail, System.currentTimeMillis()));
        }
    }

    public static StateSnapshot getSnapshot(Subsystem subsystem) {
        if (subsystem == null) {
            return null;
        }
        synchronized (sStates) {
            return sStates.get(subsystem);
        }
    }

    public static Status getStatus(Subsystem subsystem) {
        StateSnapshot snap = getSnapshot(subsystem);
        return snap != null ? snap.status : Status.UNINITIALIZED;
    }

    public static Map<Subsystem, StateSnapshot> getAllSnapshots() {
        synchronized (sStates) {
            return Collections.unmodifiableMap(new EnumMap<>(sStates));
        }
    }

    /**
     * Standard cloned applications do not require Xposed framework or Xposed module loading,
     * and can run even when the native VM offset patch is degraded as long as core launch
     * and IO/ClassLoader subsystems have not failed.
     */
    public static boolean canLaunchStandardClonedApps() {
        synchronized (sStates) {
            for (Subsystem s : Subsystem.values()) {
                if (s.optionalForStandardApps) {
                    continue;
                }
                StateSnapshot snap = sStates.get(s);
                if (snap != null && snap.status == Status.FAILED && s != Subsystem.NATIVE_ENGINE) {
                    return false;
                }
            }
            return true;
        }
    }

    public static boolean isXposedOperational() {
        Status fw = getStatus(Subsystem.XPOSED_FRAMEWORK);
        return fw == Status.INITIALIZED;
    }

    public static String formatReport() {
        StringBuilder sb = new StringBuilder();
        synchronized (sStates) {
            for (Subsystem s : Subsystem.values()) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(sStates.get(s));
            }
        }
        return sb.toString();
    }

    public static void reset() {
        synchronized (sStates) {
            initDefaultsLocked();
        }
    }
}
