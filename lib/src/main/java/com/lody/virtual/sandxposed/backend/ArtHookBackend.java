package com.lody.virtual.sandxposed.backend;

import android.content.Context;

/**
 * Modular contract for an ART Java-method hooking and Xposed compatibility backend.
 * Implementations must honestly report unsupported OS versions or missing native artifacts
 * rather than simulating successful initialization.
 */
public interface ArtHookBackend {

    enum InitOutcome {
        INITIALIZED,
        UNSUPPORTED_API_OR_ABI,
        NATIVE_NOT_BUNDLED,
        FAILED
    }

    final class BackendInitResult {
        public final InitOutcome outcome;
        public final String message;
        public final Throwable error;

        private BackendInitResult(InitOutcome outcome, String message, Throwable error) {
            this.outcome = outcome;
            this.message = message;
            this.error = error;
        }

        public boolean isInitialized() {
            return outcome == InitOutcome.INITIALIZED;
        }

        public static BackendInitResult initialized(String message) {
            return new BackendInitResult(InitOutcome.INITIALIZED, message, null);
        }

        public static BackendInitResult unsupported(String message) {
            return new BackendInitResult(InitOutcome.UNSUPPORTED_API_OR_ABI, message, null);
        }

        public static BackendInitResult nativeNotBundled(String message) {
            return new BackendInitResult(InitOutcome.NATIVE_NOT_BUNDLED, message, null);
        }

        public static BackendInitResult failed(String message, Throwable error) {
            return new BackendInitResult(InitOutcome.FAILED, message, error);
        }
    }

    String getId();

    String getDisplayName();

    String getLicense();

    int getMinSdk();

    int getMaxSdk();

    boolean supportsApiLevel(int sdkInt);

    boolean isBackendAvailable();

    BackendInitResult initialize(int sdkInt);

    boolean canUsePendingHooks();

    boolean disableVmInline();

    void configureEnvironment(Context context, String packageName, String processName);

    boolean loadXposedModule(String apkPath, String odexDir, String libPath, ClassLoader bridgeClassLoader);

    ClassLoader createXposedClassLoader(ClassLoader hostClassLoader, ClassLoader parentClassLoader);

    void dispatchModuleInitCallbacks() throws Throwable;
}
