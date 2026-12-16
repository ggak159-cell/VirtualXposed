package com.lody.virtual.sandxposed.backend;

import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.SubsystemState;
import com.lody.virtual.helper.SubsystemState.Subsystem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Selects and initializes the active ART hooking backend for the current Android API level,
 * cleanly decoupling Xposed availability from core application virtualization.
 */
public final class ArtHookBackendRegistry {

    private static final String TAG = "ArtHookBackendRegistry";
    private static final List<ArtHookBackend> sBackends = new ArrayList<>();
    private static volatile ArtHookBackend sActiveBackend;
    private static volatile ArtHookBackend.BackendInitResult sLastResult;

    static {
        resetToDefaults();
    }

    private ArtHookBackendRegistry() {
    }

    public static synchronized void resetToDefaults() {
        sBackends.clear();
        sBackends.add(new SandHookBackend());
        sBackends.add(new LsplantBackend());
        sActiveBackend = null;
        sLastResult = null;
    }

    public static synchronized void registerBackend(ArtHookBackend backend) {
        if (backend != null) {
            sBackends.add(0, backend);
        }
    }

    public static synchronized List<ArtHookBackend> getRegisteredBackends() {
        return Collections.unmodifiableList(new ArrayList<>(sBackends));
    }

    public static ArtHookBackend getActiveBackend() {
        return sActiveBackend;
    }

    public static ArtHookBackend.BackendInitResult getLastResult() {
        return sLastResult;
    }

    public static synchronized ArtHookBackend.BackendInitResult initializeForSdk(int sdkInt) {
        sActiveBackend = null;
        sLastResult = null;
        StringBuilder reasons = new StringBuilder();
        ArtHookBackend.BackendInitResult fallbackResult = null;

        for (ArtHookBackend backend : sBackends) {
            if (!backend.supportsApiLevel(sdkInt)) {
                ArtHookBackend.BackendInitResult skipped = backend.initialize(sdkInt);
                if (reasons.length() > 0) {
                    reasons.append(" | ");
                }
                reasons.append(backend.getId()).append(": ").append(skipped.message);
                if (fallbackResult == null) {
                    fallbackResult = skipped;
                }
                continue;
            }
            ArtHookBackend.BackendInitResult result = backend.initialize(sdkInt);
            if (result.isInitialized()) {
                sActiveBackend = backend;
                sLastResult = result;
                SubsystemState.markInitialized(Subsystem.XPOSED_FRAMEWORK, backend.getId(), result.message);
                return result;
            }
            if (reasons.length() > 0) {
                reasons.append(" | ");
            }
            reasons.append(backend.getId()).append(": ").append(result.message);
            fallbackResult = result;
        }

        String summary = reasons.length() > 0
                ? reasons.toString()
                : ("No compatible ART hooking backend available for API " + sdkInt);
        if (fallbackResult == null) {
            fallbackResult = ArtHookBackend.BackendInitResult.unsupported(summary);
        } else {
            if (fallbackResult.outcome == ArtHookBackend.InitOutcome.NATIVE_NOT_BUNDLED
                    || fallbackResult.outcome == ArtHookBackend.InitOutcome.UNSUPPORTED_API_OR_ABI) {
                fallbackResult = fallbackResult.outcome == ArtHookBackend.InitOutcome.NATIVE_NOT_BUNDLED
                        ? ArtHookBackend.BackendInitResult.nativeNotBundled(summary)
                        : ArtHookBackend.BackendInitResult.unsupported(summary);
            } else {
                fallbackResult = ArtHookBackend.BackendInitResult.failed(summary, fallbackResult.error);
            }
        }
        sLastResult = fallbackResult;
        if (fallbackResult.outcome == ArtHookBackend.InitOutcome.FAILED) {
            SubsystemState.markFailed(Subsystem.XPOSED_FRAMEWORK, null, summary);
            SubsystemState.markFailed(Subsystem.XPOSED_MODULE_LOADING, null,
                    "Xposed module loading disabled because Xposed framework initialization failed.");
        } else {
            SubsystemState.markUnsupported(Subsystem.XPOSED_FRAMEWORK, null, summary);
            SubsystemState.markUnsupported(Subsystem.XPOSED_MODULE_LOADING, null,
                    "Xposed module loading disabled on API " + sdkInt + " (standard cloned apps remain enabled).");
        }
        Diagnostics.record(Diagnostics.XPOSED_FRAMEWORK_INITIALIZATION_FAILED, TAG, summary, fallbackResult.error);
        return fallbackResult;
    }
}
