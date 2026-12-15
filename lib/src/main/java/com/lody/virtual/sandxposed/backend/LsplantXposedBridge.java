package com.lody.virtual.sandxposed.backend;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Xposed API compatibility bridge backed by LSPlant ART method hooking.
 * <p>
 * Supported Xposed APIs:
 * <ul>
 *   <li>{@link XC_MethodHook}, {@link XC_MethodHook.MethodHookParam}, {@code beforeHookedMethod}, {@code afterHookedMethod}</li>
 *   <li>{@code de.robv.android.xposed.XC_MethodReplacement}</li>
 *   <li>{@link XC_MethodHook.Unhook} and {@link XposedBridge#unhookMethod(Member, XC_MethodHook)}</li>
 *   <li>{@link XposedBridge#invokeOriginalMethod(Member, Object, Object[])}</li>
 *   <li>Callback priority ordering via {@link XposedBridge.CopyOnWriteSortedSet}</li>
 *   <li>Exception propagation from original methods and replacement/hook throwables</li>
 *   <li>In-process {@code IXposedHookLoadPackage} module dispatch</li>
 * </ul>
 * Unsupported Xposed APIs (documented limitations):
 * <ul>
 *   <li>{@code IXposedHookInitPackageResources} (resource hooking is disabled in VirtualXposed)</li>
 *   <li>True {@code IXposedHookZygoteInit} system_server / OS-wide zygote hooks (hooks apply inside virtual app processes only; {@code startsSystemServer} is always {@code false})</li>
 *   <li>SandHook-specific internal APIs ({@code SandHook.disableVMInline}, direct ART field-offset manipulation)</li>
 * </ul>
 */
public final class LsplantXposedBridge {

    private static final String TAG = "LsplantXposedBridge";
    private static final Object[] EMPTY_ARRAY = new Object[0];
    private static final Method CALLBACK_METHOD;
    private static final Constructor<XC_MethodHook.Unhook> UNHOOK_CTOR;

    static {
        try {
            CALLBACK_METHOD = MethodHooker.class.getDeclaredMethod("callback", Object[].class);
            CALLBACK_METHOD.setAccessible(true);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }

        Constructor<XC_MethodHook.Unhook> ctor = null;
        try {
            ctor = XC_MethodHook.Unhook.class.getDeclaredConstructor(XC_MethodHook.class, Member.class);
            ctor.setAccessible(true);
        } catch (Throwable ignored) {
        }
        UNHOOK_CTOR = ctor;
    }

    public interface HookTransport {
        boolean isInitialized();

        Method hookMethod(Member targetMethod, Object hookerObject, Method callbackMethod);

        boolean unhookMethod(Member targetMethod);

        boolean isHooked(Member targetMethod);

        boolean deoptimize(Member method);

        String getLastError();
    }

    private static final HookTransport NATIVE_TRANSPORT = new HookTransport() {
        @Override
        public boolean isInitialized() {
            return LsplantNative.isInitialized();
        }

        @Override
        public Method hookMethod(Member targetMethod, Object hookerObject, Method callbackMethod) {
            return LsplantNative.hookMethod(targetMethod, hookerObject, callbackMethod);
        }

        @Override
        public boolean unhookMethod(Member targetMethod) {
            return LsplantNative.unhookMethod(targetMethod);
        }

        @Override
        public boolean isHooked(Member targetMethod) {
            return LsplantNative.isHooked(targetMethod);
        }

        @Override
        public boolean deoptimize(Member method) {
            return LsplantNative.deoptimize(method);
        }

        @Override
        public String getLastError() {
            return LsplantNative.getLastError();
        }
    };

    private static final LsplantXposedBridge INSTANCE = new LsplantXposedBridge();

    private final Object mLock = new Object();
    private final Map<Member, MethodHooker> mHookedEntities = new ConcurrentHashMap<>();
    private final Map<Member, Method> mBridgeSystemBackups = new ConcurrentHashMap<>();
    private volatile HookTransport mTransport = NATIVE_TRANSPORT;
    private volatile boolean mBridgeHooksInstalled = false;

    private LsplantXposedBridge() {
    }

    public static LsplantXposedBridge getInstance() {
        return INSTANCE;
    }

    void setHookTransportForTesting(HookTransport transport) {
        synchronized (mLock) {
            mTransport = transport != null ? transport : NATIVE_TRANSPORT;
        }
    }

    void resetForTesting() {
        synchronized (XposedBridge.sHookedMethodCallbacks) {
            synchronized (mLock) {
                for (Member member : mHookedEntities.keySet().toArray(new Member[0])) {
                    try {
                        mTransport.unhookMethod(member);
                    } catch (Throwable ignored) {
                    }
                    XposedBridge.sHookedMethodCallbacks.remove(member);
                }
                mHookedEntities.clear();
                uninstallXposedBridgeHooksLocked();
                mTransport = NATIVE_TRANSPORT;
            }
        }
    }

    public boolean isBridgeHooksInstalled() {
        return mBridgeHooksInstalled;
    }

    public int getActiveHookCount() {
        return mHookedEntities.size();
    }

    public boolean isMemberHooked(Member member) {
        return member != null && mHookedEntities.containsKey(member);
    }

    public Method getBackupMethod(Member member) {
        MethodHooker entity = member != null ? mHookedEntities.get(member) : null;
        return entity != null ? entity.backup : null;
    }

    /**
     * Hooks XposedBridge's native/SandHook entry points inside this process so standard
     * {@link XposedBridge#hookMethod}, {@link XposedBridge#unhookMethod}, and
     * {@link XposedBridge#invokeOriginalMethod} calls execute via LSPlant instead of SandHook.
     */
    public boolean installXposedBridgeHooks() {
        synchronized (mLock) {
            if (mBridgeHooksInstalled) {
                return true;
            }
            if (!mTransport.isInitialized()) {
                return false;
            }
            try {
                Method hookMethodNative = XposedBridge.class.getDeclaredMethod(
                        "hookMethodNative", Member.class, Class.class, int.class, Object.class);
                Method unhookMethod = XposedBridge.class.getDeclaredMethod(
                        "unhookMethod", Member.class, XC_MethodHook.class);
                Method invokeOriginalMethod = XposedBridge.class.getDeclaredMethod(
                        "invokeOriginalMethod", Member.class, Object.class, Object[].class);

                Method hookNativeCb = HookMethodNativeBridge.class.getDeclaredMethod("callback", Object[].class);
                Method unhookCb = UnhookMethodBridge.class.getDeclaredMethod("callback", Object[].class);
                Method invokeOrigCb = InvokeOriginalBridge.class.getDeclaredMethod("callback", Object[].class);
                hookNativeCb.setAccessible(true);
                unhookCb.setAccessible(true);
                invokeOrigCb.setAccessible(true);

                Method b1 = mTransport.hookMethod(hookMethodNative, new HookMethodNativeBridge(this), hookNativeCb);
                Method b2 = mTransport.hookMethod(unhookMethod, new UnhookMethodBridge(this), unhookCb);
                Method b3 = mTransport.hookMethod(invokeOriginalMethod, new InvokeOriginalBridge(this), invokeOrigCb);
                if (b1 == null || b2 == null || b3 == null) {
                    if (b1 != null) mTransport.unhookMethod(hookMethodNative);
                    if (b2 != null) mTransport.unhookMethod(unhookMethod);
                    if (b3 != null) mTransport.unhookMethod(invokeOriginalMethod);
                    return false;
                }
                b1.setAccessible(true);
                b2.setAccessible(true);
                b3.setAccessible(true);
                mBridgeSystemBackups.put(hookMethodNative, b1);
                mBridgeSystemBackups.put(unhookMethod, b2);
                mBridgeSystemBackups.put(invokeOriginalMethod, b3);
                mBridgeHooksInstalled = true;
                return true;
            } catch (Throwable t) {
                Log.e(TAG, "Failed to install XposedBridge hooks via LSPlant", t);
                uninstallXposedBridgeHooksLocked();
                return false;
            }
        }
    }

    public void uninstallXposedBridgeHooks() {
        synchronized (mLock) {
            uninstallXposedBridgeHooksLocked();
        }
    }

    private void uninstallXposedBridgeHooksLocked() {
        for (Member m : mBridgeSystemBackups.keySet().toArray(new Member[0])) {
            try {
                mTransport.unhookMethod(m);
            } catch (Throwable ignored) {
            }
        }
        mBridgeSystemBackups.clear();
        mBridgeHooksInstalled = false;
    }

    /**
     * Handles calls redirected from {@code XposedBridge.hookMethodNative(...)}.
     */
    public void handleHookMethodNative(Member hookMethod, Object additionalHookInfo) {
        if (!(additionalHookInfo instanceof XposedBridge.AdditionalHookInfo)) {
            throw new IllegalArgumentException("Expected XposedBridge.AdditionalHookInfo, got: " + additionalHookInfo);
        }
        XposedBridge.AdditionalHookInfo info = (XposedBridge.AdditionalHookInfo) additionalHookInfo;
        registerHooker(hookMethod, info.callbacks);
    }

    /**
     * Registers a hook directly via LSPlant while keeping {@link XposedBridge#sHookedMethodCallbacks} synchronized.
     */
    public XC_MethodHook.Unhook hookMethod(Member hookMethod, XC_MethodHook callback) {
        validateHookTarget(hookMethod);
        if (callback == null) {
            throw new IllegalArgumentException("callback must not be null");
        }
        if (!mTransport.isInitialized()) {
            throw new IllegalStateException("LSPlant transport is not initialized");
        }

        XposedBridge.CopyOnWriteSortedSet<XC_MethodHook> callbacks;
        boolean newMethod = false;
        synchronized (XposedBridge.sHookedMethodCallbacks) {
            callbacks = XposedBridge.sHookedMethodCallbacks.get(hookMethod);
            if (callbacks == null) {
                callbacks = new XposedBridge.CopyOnWriteSortedSet<>();
                XposedBridge.sHookedMethodCallbacks.put(hookMethod, callbacks);
                newMethod = true;
            }
            callbacks.add(callback);
            if (newMethod || !mHookedEntities.containsKey(hookMethod)) {
                registerHookerLocked(hookMethod, callbacks);
            }
        }

        if (UNHOOK_CTOR != null) {
            try {
                return UNHOOK_CTOR.newInstance(callback, hookMethod);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private void registerHooker(Member hookMethod, XposedBridge.CopyOnWriteSortedSet<XC_MethodHook> callbacks) {
        synchronized (XposedBridge.sHookedMethodCallbacks) {
            registerHookerLocked(hookMethod, callbacks);
        }
    }

    private void registerHookerLocked(Member hookMethod, XposedBridge.CopyOnWriteSortedSet<XC_MethodHook> callbacks) {
        validateHookTarget(hookMethod);
        synchronized (mLock) {
            MethodHooker existing = mHookedEntities.get(hookMethod);
            if (existing != null) {
                existing.callbacks = callbacks;
                return;
            }
            MethodHooker hooker = new MethodHooker(hookMethod, callbacks);
            Method backup = mTransport.hookMethod(hookMethod, hooker, CALLBACK_METHOD);
            if (backup == null) {
                String err = mTransport.getLastError();
                throw new IllegalStateException("lsplant::Hook returned null for " + hookMethod
                        + (err != null ? (" (" + err + ")") : ""));
            }
            backup.setAccessible(true);
            hooker.backup = backup;
            mHookedEntities.put(hookMethod, hooker);
        }
    }

    /**
     * Unhooks a specific callback and releases the underlying LSPlant native hook once no callbacks remain.
     */
    public boolean unhookMethod(Member hookMethod, XC_MethodHook callback) {
        if (hookMethod == null || callback == null) {
            return false;
        }
        synchronized (XposedBridge.sHookedMethodCallbacks) {
            XposedBridge.CopyOnWriteSortedSet<XC_MethodHook> callbacks =
                    XposedBridge.sHookedMethodCallbacks.get(hookMethod);
            if (callbacks == null) {
                return false;
            }
            boolean removed = callbacks.remove(callback);
            Object[] remaining = callbacks.getSnapshot();
            if (remaining == null || remaining.length == 0) {
                XposedBridge.sHookedMethodCallbacks.remove(hookMethod);
                synchronized (mLock) {
                    mHookedEntities.remove(hookMethod);
                    mTransport.unhookMethod(hookMethod);
                }
            }
            return removed;
        }
    }

    /**
     * Unhooks all callbacks registered on {@code hookMethod}.
     */
    public boolean unhookMember(Member hookMethod) {
        if (hookMethod == null) {
            return false;
        }
        synchronized (XposedBridge.sHookedMethodCallbacks) {
            XposedBridge.sHookedMethodCallbacks.remove(hookMethod);
            synchronized (mLock) {
                MethodHooker removed = mHookedEntities.remove(hookMethod);
                boolean nativeUnhooked = mTransport.unhookMethod(hookMethod);
                return removed != null || nativeUnhooked;
            }
        }
    }

    public boolean deoptimize(Member method) {
        if (method == null || !mTransport.isInitialized()) {
            return false;
        }
        return mTransport.deoptimize(method);
    }

    /**
     * Invokes the original implementation of a hooked (or unhooked) {@link Member}.
     */
    public Object invokeOriginalMethod(Member method, Object thisObject, Object[] args)
            throws NullPointerException, IllegalAccessException, IllegalArgumentException, InvocationTargetException {
        if (method == null) {
            throw new NullPointerException("method must not be null");
        }
        Object[] safeArgs = args != null ? args : EMPTY_ARRAY;
        MethodHooker entity = mHookedEntities.get(method);
        if (entity != null) {
            Method backup = entity.backup;
            if (backup == null) {
                throw new InvocationTargetException(
                        new IllegalStateException("Missing LSPlant backup method for hooked member: " + method));
            }
            return invokeMethodTarget(backup, Modifier.isStatic(method.getModifiers()), thisObject, safeArgs);
        }

        if (mTransport.isHooked(method)) {
            throw new InvocationTargetException(
                    new IllegalStateException("Member is hooked in ART without a tracked LSPlant backup: " + method));
        }
        if (method instanceof Method) {
            Method targetMethod = (Method) method;
            targetMethod.setAccessible(true);
            return invokeMethodTarget(targetMethod, Modifier.isStatic(targetMethod.getModifiers()), thisObject, safeArgs);
        }
        throw new InvocationTargetException(
                new UnsupportedOperationException("Cannot invoke unhooked non-Method member: " + method));
    }

    /**
     * Executes an end-to-end ART hook/invoke/original/unhook self-test against a deterministic
     * private probe method. Essential on Android 16 (API 36) to prove runtime ART compatibility.
     */
    public boolean verifyRuntimeCompatibility() {
        XC_MethodHook.Unhook unhook = null;
        Method probeMethod = null;
        try {
            probeMethod = ArtCompatibilityProbe.class.getDeclaredMethod("computeSample", int.class);
            probeMethod.setAccessible(true);

            final boolean[] beforeSeen = new boolean[1];
            final boolean[] afterSeen = new boolean[1];
            unhook = hookMethod(probeMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    beforeSeen[0] = param.args != null && param.args.length == 1
                            && Integer.valueOf(10).equals(param.args[0]);
                    if (beforeSeen[0]) {
                        param.args[0] = 20;
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!param.hasThrowable() && Integer.valueOf(67).equals(param.getResult())) {
                        afterSeen[0] = true;
                        param.setResult(167);
                    }
                }
            });

            mTransport.deoptimize(ArtCompatibilityProbe.class.getDeclaredMethod("invokeProbe", int.class));
            int hookedResult = ArtCompatibilityProbe.invokeProbe(10);
            if (!beforeSeen[0] || !afterSeen[0] || hookedResult != 167) {
                Log.w(TAG, "ART probe hook verification failed: before=" + beforeSeen[0]
                        + ", after=" + afterSeen[0] + ", result=" + hookedResult);
                return false;
            }

            Object originalResult = invokeOriginalMethod(probeMethod, null, new Object[]{10});
            if (!Integer.valueOf(37).equals(originalResult)) {
                Log.w(TAG, "ART probe invokeOriginalMethod mismatch: " + originalResult);
                return false;
            }

            unhookMember(probeMethod);
            unhook = null;
            int restoredResult = ArtCompatibilityProbe.invokeProbe(10);
            if (restoredResult != 37 || mTransport.isHooked(probeMethod)) {
                Log.w(TAG, "ART probe unhook verification failed: restored=" + restoredResult
                        + ", stillHooked=" + mTransport.isHooked(probeMethod));
                return false;
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "ART runtime compatibility probe threw: " + t.getMessage(), t);
            return false;
        } finally {
            if (unhook != null) {
                try {
                    unhookMethod(probeMethod, unhook.getCallback());
                } catch (Throwable ignored) {
                }
            } else if (probeMethod != null) {
                try {
                    unhookMember(probeMethod);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Object invokeMethodTarget(Method backupOrTarget, boolean isStatic,
                                             Object thisObject, Object[] args)
            throws IllegalAccessException, IllegalArgumentException, InvocationTargetException {
        try {
            return backupOrTarget.invoke(isStatic ? null : thisObject, args);
        } catch (NullPointerException | IllegalAccessException | IllegalArgumentException | InvocationTargetException e) {
            throw e;
        } catch (Throwable t) {
            throw new InvocationTargetException(t);
        }
    }

    private static void validateHookTarget(Member member) {
        if (member == null) {
            throw new IllegalArgumentException("Cannot hook null member");
        }
        if (!(member instanceof Method || member instanceof Constructor)) {
            throw new IllegalArgumentException("Only methods and constructors can be hooked: " + member);
        }
        if (member.getDeclaringClass().isInterface()) {
            throw new IllegalArgumentException("Cannot hook interface method: " + member);
        }
        if (Modifier.isAbstract(member.getModifiers())) {
            throw new IllegalArgumentException("Cannot hook abstract method: " + member);
        }
    }

    /**
     * Dedicated hooker instance passed to {@code lsplant::Hook}. Must remain public so the DEX
     * trampoline generated by LSPlant can invoke {@link #callback(Object[])} cleanly across classloaders.
     */
    public static final class MethodHooker {
        public final Member target;
        public final boolean isStatic;
        public volatile Method backup;
        public volatile XposedBridge.CopyOnWriteSortedSet<XC_MethodHook> callbacks;

        public MethodHooker(Member target, XposedBridge.CopyOnWriteSortedSet<XC_MethodHook> callbacks) {
            this.target = target;
            this.isStatic = Modifier.isStatic(target.getModifiers());
            this.callbacks = callbacks;
        }

        public Object callback(Object[] rawArgs) throws Throwable {
            Object[] safeRaw = rawArgs != null ? rawArgs : EMPTY_ARRAY;
            Object thisObject = isStatic ? null : (safeRaw.length > 0 ? safeRaw[0] : null);
            Object[] methodArgs = isStatic
                    ? safeRaw
                    : (safeRaw.length > 1 ? Arrays.copyOfRange(safeRaw, 1, safeRaw.length) : EMPTY_ARRAY);

            Method localBackup = backup;
            if (localBackup == null) {
                throw new IllegalStateException("Missing backup method for " + target);
            }

            XposedBridge.CopyOnWriteSortedSet<XC_MethodHook> callbackSet = callbacks;
            Object[] snapshot = callbackSet != null ? callbackSet.getSnapshot() : EMPTY_ARRAY;
            if (XposedBridge.disableHooks || snapshot == null || snapshot.length == 0) {
                try {
                    return invokeMethodTarget(localBackup, isStatic, thisObject, methodArgs);
                } catch (InvocationTargetException e) {
                    Throwable cause = e.getCause();
                    throw cause != null ? cause : e;
                }
            }

            XC_MethodHook.MethodHookParam param = new XC_MethodHook.MethodHookParam();
            param.method = target;
            param.thisObject = thisObject;
            param.args = methodArgs;

            int beforeIdx = 0;
            do {
                try {
                    ((XC_MethodHook) snapshot[beforeIdx]).callBeforeHookedMethod(param);
                } catch (Throwable t) {
                    XposedBridge.log(t);
                    param.setResult(null);
                    param.returnEarly = false;
                    continue;
                }
                if (param.returnEarly) {
                    beforeIdx++;
                    break;
                }
            } while (++beforeIdx < snapshot.length);

            if (!param.returnEarly) {
                try {
                    Object res = invokeMethodTarget(localBackup, isStatic, param.thisObject, param.args);
                    param.setResult(res);
                } catch (InvocationTargetException e) {
                    Throwable cause = e.getCause();
                    param.setThrowable(cause != null ? cause : e);
                } catch (Throwable t) {
                    param.setThrowable(t);
                }
            }

            int afterIdx = beforeIdx - 1;
            do {
                Object lastResult = param.getResult();
                Throwable lastThrowable = param.getThrowable();
                try {
                    ((XC_MethodHook) snapshot[afterIdx]).callAfterHookedMethod(param);
                } catch (Throwable t) {
                    XposedBridge.log(t);
                    if (lastThrowable == null) {
                        param.setResult(lastResult);
                    } else {
                        param.setThrowable(lastThrowable);
                    }
                }
            } while (--afterIdx >= 0);

            if (param.hasThrowable()) {
                throw param.getThrowable();
            }
            return param.getResult();
        }
    }

    public static final class HookMethodNativeBridge {
        private final LsplantXposedBridge mBridge;

        HookMethodNativeBridge(LsplantXposedBridge bridge) {
            mBridge = bridge;
        }

        public Object callback(Object[] args) {
            if (args != null && args.length >= 4) {
                mBridge.handleHookMethodNative((Member) args[0], args[3]);
            }
            return null;
        }
    }

    public static final class UnhookMethodBridge {
        private final LsplantXposedBridge mBridge;

        UnhookMethodBridge(LsplantXposedBridge bridge) {
            mBridge = bridge;
        }

        public Object callback(Object[] args) {
            if (args != null && args.length >= 2) {
                mBridge.unhookMethod((Member) args[0], (XC_MethodHook) args[1]);
            }
            return null;
        }
    }

    public static final class InvokeOriginalBridge {
        private final LsplantXposedBridge mBridge;

        InvokeOriginalBridge(LsplantXposedBridge bridge) {
            mBridge = bridge;
        }

        public Object callback(Object[] args) throws Throwable {
            if (args == null || args.length < 3) {
                throw new IllegalArgumentException("Invalid invokeOriginalMethod arguments");
            }
            return mBridge.invokeOriginalMethod((Member) args[0], args[1], (Object[]) args[2]);
        }
    }

    public static final class ArtCompatibilityProbe {
        private ArtCompatibilityProbe() {
        }

        public static int invokeProbe(int value) {
            return computeSample(value);
        }

        public static int computeSample(int value) {
            int tripled = value * 3;
            return tripled + 7;
        }
    }
}
