package com.lody.virtual.helper.compat;

import android.content.BroadcastReceiver;
import android.os.Build;

import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.sandxposed.backend.LsplantNative;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Exempts all non-SDK framework APIs on Android 9+ (API 28+) so mirror/RefClass,
 * Reflect, and JNI lookups succeed across UI, :x server, and :pN virtual processes.
 * <p>
 * Uses a verified cascade:
 * <ol>
 *   <li>Meta-reflection ({@code VMRuntime.setHiddenApiExemptions(["L"])}), verified with a
 *       framework hidden-field canary ({@code PendingResult.mType}).</li>
 *   <li>Native ART {@code Runtime::SetHiddenApiEnforcementPolicy(kDisabled)} via
 *       {@link LsplantNative#exemptHiddenApis()} (plus retrying {@code setHiddenApiExemptions}).</li>
 *   <li>Reflection-verified {@code Unsafe} + {@code MethodHandles} fallback when native is unavailable.</li>
 * </ol>
 */
public final class HiddenApiCompat {

    private static final String TAG = "HiddenApiCompat";
    private static final AtomicBoolean sExempted = new AtomicBoolean(false);
    private static volatile boolean sAttempted = false;
    private static volatile String sMethodUsed = "none";
    private static volatile String sLastError = null;

    private HiddenApiCompat() {
    }

    public static boolean exemptAll() {
        if (sExempted.get()) {
            return true;
        }
        if (Build.VERSION.SDK_INT < 28) {
            sAttempted = true;
            sMethodUsed = "pre-p";
            sLastError = null;
            sExempted.set(true);
            return true;
        }
        synchronized (HiddenApiCompat.class) {
            if (sExempted.get()) {
                return true;
            }
            sAttempted = true;
            sLastError = null;

            // Tier 1: Meta-reflection (classic Android 9-14 path)
            boolean metaOk = tryMetaReflectionExemption();
            if (metaOk && verifyHiddenFieldCanary()) {
                sMethodUsed = "meta-reflection";
                sExempted.set(true);
                return true;
            }

            // Tier 2: Native ART hidden API exemption (native-thread JNI + xDL policy symbol)
            if (tryNativePolicyExemption()) {
                if (verifyHiddenFieldCanary() || !isArtRuntime()) {
                    sMethodUsed = "native-art-policy";
                    sLastError = null;
                    sExempted.set(true);
                    return true;
                }
            }

            // Tier 3: Safe reflection-verified Unsafe + MethodHandles fallback
            if (tryUnsafeMethodHandleExemption() && verifyHiddenFieldCanary()) {
                sMethodUsed = "unsafe-methodhandle";
                sExempted.set(true);
                return true;
            }

            // If meta-reflection didn't throw, only accept on real ART if the canary passes.
            if (metaOk && !isArtRuntime()) {
                sMethodUsed = "meta-reflection";
                sExempted.set(true);
                return true;
            }

            sMethodUsed = "failed";
            if (sLastError != null) {
                VLog.w(TAG, "Failed applying hidden API exemptions (%s)", sLastError);
            }
            return false;
        }
    }

    private static boolean tryMetaReflectionExemption() {
        try {
            Method forName = Class.class.getDeclaredMethod("forName", String.class);
            Method getDeclaredMethod = Class.class.getDeclaredMethod("getDeclaredMethod", String.class, Class[].class);
            Class<?> vmRuntimeClass = (Class<?>) forName.invoke(null, "dalvik.system.VMRuntime");
            if (vmRuntimeClass == null) {
                sLastError = "VMRuntime class not resolved";
                return false;
            }
            Method getRuntime = (Method) getDeclaredMethod.invoke(vmRuntimeClass, "getRuntime", null);
            Method setHiddenApiExemptions = (Method) getDeclaredMethod.invoke(
                    vmRuntimeClass,
                    "setHiddenApiExemptions",
                    new Class[]{String[].class}
            );
            if (getRuntime == null || setHiddenApiExemptions == null) {
                sLastError = "VMRuntime methods null";
                return false;
            }
            Object vmRuntime = getRuntime.invoke(null);
            if (vmRuntime == null) {
                sLastError = "VMRuntime.getRuntime() returned null";
                return false;
            }
            setHiddenApiExemptions.invoke(vmRuntime, new Object[]{new String[]{"L"}});
            return true;
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            sLastError = cause.getClass().getSimpleName() + ": " + cause.getMessage();
            return false;
        }
    }

    private static boolean tryNativePolicyExemption() {
        try {
            boolean ok = LsplantNative.exemptHiddenApis();
            if (!ok) {
                String nativeErr = LsplantNative.getLastError();
                sLastError = "nativeExemptHiddenApis returned false"
                        + (nativeErr != null && !nativeErr.isEmpty() ? ": " + nativeErr : "");
            }
            return ok;
        } catch (Throwable t) {
            sLastError = "nativeExemptHiddenApis: " + t.getMessage();
            return false;
        }
    }

    private static boolean tryUnsafeMethodHandleExemption() {
        try {
            Class<?> vmRuntimeClass = Class.forName("dalvik.system.VMRuntime");
            Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
            Field theUnsafeField = unsafeClass.getDeclaredField("theUnsafe");
            theUnsafeField.setAccessible(true);
            Object unsafe = theUnsafeField.get(null);
            if (unsafe == null) {
                return false;
            }

            // Only proceed if ART's internal fields are discoverable by reflection (never guess offsets).
            Field classMethodsField = Class.class.getDeclaredField("methods");
            Field artFieldOrMethodField = MethodHandle.class.getDeclaredField("artFieldOrMethod");
            Method objectFieldOffset = unsafeClass.getDeclaredMethod("objectFieldOffset", Field.class);
            Method getLong = unsafeClass.getDeclaredMethod("getLong", Object.class, long.class);
            Method getInt = unsafeClass.getDeclaredMethod("getInt", Object.class, long.class);
            Method putLong = unsafeClass.getDeclaredMethod("putLong", Object.class, long.class, long.class);

            long classMethodsOffset = (Long) objectFieldOffset.invoke(unsafe, classMethodsField);
            long artMethodOffset = (Long) objectFieldOffset.invoke(unsafe, artFieldOrMethodField);

            Method stubA = NeverCall.class.getDeclaredMethod("a");
            Method stubB = NeverCall.class.getDeclaredMethod("b");
            stubA.setAccessible(true);
            stubB.setAccessible(true);
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            MethodHandle mhA = lookup.unreflect(stubA);
            MethodHandle mhB = lookup.unreflect(stubB);

            long addrA = (Long) getLong.invoke(unsafe, mhA, artMethodOffset);
            long addrB = (Long) getLong.invoke(unsafe, mhB, artMethodOffset);
            long methodsPtr = (Long) getLong.invoke(unsafe, NeverCall.class, classMethodsOffset);
            long stride = Math.abs(addrB - addrA);
            long baseAddr = Math.min(addrA, addrB);
            long bias = baseAddr - methodsPtr;
            if (methodsPtr == 0L || stride <= 0L || stride > 256L || bias < 0L || bias > 64L) {
                return false;
            }

            long vmMethodsPtr = (Long) getLong.invoke(unsafe, vmRuntimeClass, classMethodsOffset);
            if (vmMethodsPtr == 0L) {
                return false;
            }
            int numMethods = (Integer) getInt.invoke(unsafe, (Object) null, vmMethodsPtr);
            if (numMethods <= 0 || numMethods > 4096) {
                return false;
            }

            Method getRuntime = null;
            Method setExemptions = null;
            for (int i = 0; i < numMethods; i++) {
                long methodAddr = vmMethodsPtr + i * stride + bias;
                putLong.invoke(unsafe, mhA, artMethodOffset, methodAddr);
                Member member = MethodHandles.reflectAs(Member.class, mhA);
                if (member instanceof Method) {
                    Method m = (Method) member;
                    if ("getRuntime".equals(m.getName()) && m.getParameterTypes().length == 0) {
                        getRuntime = m;
                    } else if ("setHiddenApiExemptions".equals(m.getName())
                            && m.getParameterTypes().length == 1
                            && m.getParameterTypes()[0] == String[].class) {
                        setExemptions = m;
                    }
                }
            }
            if (getRuntime != null && setExemptions != null) {
                getRuntime.setAccessible(true);
                setExemptions.setAccessible(true);
                Object vmRuntime = getRuntime.invoke(null);
                if (vmRuntime != null) {
                    setExemptions.invoke(vmRuntime, new Object[]{new String[]{"L"}});
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            sLastError = "unsafe-fallback: " + t.getMessage();
            return false;
        }
    }

    private static boolean verifyHiddenFieldCanary() {
        try {
            BroadcastReceiver.PendingResult.class.getDeclaredField("mType");
            return true;
        } catch (Throwable t) {
            sLastError = "canary PendingResult.mType blocked: " + t.getMessage();
            return false;
        }
    }

    private static boolean isArtRuntime() {
        String vmName = System.getProperty("java.vm.name");
        return vmName != null && (vmName.contains("Dalvik") || vmName.contains("ART"));
    }

    public static boolean isExempted() {
        return sExempted.get();
    }

    public static boolean isAttempted() {
        return sAttempted;
    }

    public static String getMethodUsed() {
        return sMethodUsed;
    }

    public static String getLastError() {
        return sLastError;
    }

    public static void resetForTests() {
        sAttempted = false;
        sMethodUsed = "none";
        sLastError = null;
        sExempted.set(false);
    }

    @SuppressWarnings("unused")
    private static final class NeverCall {
        private static void a() {
        }

        private static void b() {
        }
    }
}
