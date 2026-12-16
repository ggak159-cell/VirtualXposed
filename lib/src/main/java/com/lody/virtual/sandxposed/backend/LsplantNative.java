package com.lody.virtual.sandxposed.backend;

import java.lang.reflect.Member;
import java.lang.reflect.Method;

/**
 * JNI wrapper around VirtualXposed's vendored LSPlant native engine ({@code libvx_lsplant.so}).
 * Never reports ART initialization as successful merely because the shared library loaded;
 * callers must check both {@link #initialize(int)} and {@link #isInitialized()}.
 */
public final class LsplantNative {

    public static final String NATIVE_LIB_NAME = "vx_lsplant";

    private static volatile boolean sLoadAttempted = false;
    private static volatile boolean sLibraryLoaded = false;
    private static volatile String sLoadError = null;

    private LsplantNative() {
    }

    public static synchronized boolean ensureLoaded() {
        if (sLibraryLoaded) {
            return true;
        }
        sLoadAttempted = true;
        try {
            System.loadLibrary(NATIVE_LIB_NAME);
            sLibraryLoaded = true;
            sLoadError = null;
            return true;
        } catch (UnsatisfiedLinkError | SecurityException e) {
            sLibraryLoaded = false;
            sLoadError = e.getClass().getSimpleName() + ": " + e.getMessage();
            return false;
        }
    }

    public static boolean isLoadAttempted() {
        return sLoadAttempted;
    }

    public static boolean isLibraryLoaded() {
        return sLibraryLoaded;
    }

    public static String getLoadError() {
        return sLoadError;
    }

    public static boolean exemptHiddenApis() {
        if (!ensureLoaded()) {
            return false;
        }
        try {
            return nativeExemptHiddenApis();
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static synchronized boolean initialize(int expectedSdkInt) {
        if (!ensureLoaded()) {
            return false;
        }
        try {
            boolean ok = nativeInitialize(expectedSdkInt);
            return ok && nativeIsInitialized();
        } catch (UnsatisfiedLinkError e) {
            sLoadError = "UnsatisfiedLinkError calling nativeInitialize: " + e.getMessage();
            return false;
        }
    }

    public static boolean isInitialized() {
        if (!sLibraryLoaded) {
            return false;
        }
        try {
            return nativeIsInitialized();
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static String getLastError() {
        if (!sLibraryLoaded) {
            return sLoadError != null ? sLoadError : ("lib" + NATIVE_LIB_NAME + ".so is not loaded");
        }
        try {
            String nativeErr = nativeGetLastError();
            return nativeErr != null ? nativeErr : sLoadError;
        } catch (UnsatisfiedLinkError e) {
            return sLoadError != null ? sLoadError : e.getMessage();
        }
    }

    public static String getRuntimeAbi() {
        if (!sLibraryLoaded) {
            return "unknown";
        }
        try {
            String abi = nativeGetRuntimeAbi();
            return abi != null ? abi : "unknown";
        } catch (UnsatisfiedLinkError e) {
            return "unknown";
        }
    }

    public static int getRuntimeApiLevel() {
        if (!sLibraryLoaded) {
            return 0;
        }
        try {
            return nativeGetRuntimeApiLevel();
        } catch (UnsatisfiedLinkError e) {
            return 0;
        }
    }

    public static Method hookMethod(Member targetMethod, Object hookerObject, Method callbackMethod) {
        if (!sLibraryLoaded || targetMethod == null || hookerObject == null || callbackMethod == null) {
            return null;
        }
        try {
            return nativeHookMethod(targetMethod, hookerObject, callbackMethod);
        } catch (UnsatisfiedLinkError e) {
            sLoadError = "UnsatisfiedLinkError calling nativeHookMethod: " + e.getMessage();
            return null;
        }
    }

    public static boolean unhookMethod(Member targetMethod) {
        if (!sLibraryLoaded || targetMethod == null) {
            return false;
        }
        try {
            return nativeUnhookMethod(targetMethod);
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static boolean isHooked(Member targetMethod) {
        if (!sLibraryLoaded || targetMethod == null) {
            return false;
        }
        try {
            return nativeIsHooked(targetMethod);
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static boolean deoptimize(Member method) {
        if (!sLibraryLoaded || method == null) {
            return false;
        }
        try {
            return nativeDeoptimize(method);
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static boolean makeClassInheritable(Class<?> target) {
        if (!sLibraryLoaded || target == null) {
            return false;
        }
        try {
            return nativeMakeClassInheritable(target);
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    public static boolean makeDexFileTrusted(Object cookie) {
        if (!sLibraryLoaded || cookie == null) {
            return false;
        }
        try {
            return nativeMakeDexFileTrusted(cookie);
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    private static native boolean nativeExemptHiddenApis();

    private static native boolean nativeInitialize(int expectedSdkInt);

    private static native boolean nativeIsInitialized();

    private static native String nativeGetLastError();

    private static native String nativeGetRuntimeAbi();

    private static native int nativeGetRuntimeApiLevel();

    private static native Method nativeHookMethod(Member targetMethod, Object hookerObject, Method callbackMethod);

    private static native boolean nativeUnhookMethod(Member targetMethod);

    private static native boolean nativeIsHooked(Member targetMethod);

    private static native boolean nativeDeoptimize(Member method);

    private static native boolean nativeMakeClassInheritable(Class<?> target);

    private static native boolean nativeMakeDexFileTrusted(Object cookie);
}
