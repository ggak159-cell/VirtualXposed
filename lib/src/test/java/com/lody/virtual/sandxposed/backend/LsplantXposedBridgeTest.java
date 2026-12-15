package com.lody.virtual.sandxposed.backend;

import android.app.Application;

import androidx.test.core.app.ApplicationProvider;

import com.lody.virtual.helper.SubsystemState;
import com.swift.sandhook.xposedcompat.XposedCompat;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class LsplantXposedBridgeTest {

    private FakeHookTransport mTransport;
    private LsplantXposedBridge mBridge;

    @Before
    public void setUp() {
        SubsystemState.reset();
        XposedBridge.disableHooks = false;
        mBridge = LsplantXposedBridge.getInstance();
        mBridge.resetForTesting();
        mTransport = new FakeHookTransport();
        mBridge.setHookTransportForTesting(mTransport);
    }

    @After
    public void tearDown() {
        XposedBridge.disableHooks = false;
        mBridge.resetForTesting();
        XposedBridge.sLoadedPackageCallbacks.getSnapshot();
    }

    @Test
    public void rejectsHookingBeforeNativeArtInit() throws Exception {
        mTransport.initialized = false;
        assertFalse(mBridge.installXposedBridgeHooks());
        Method target = SampleTarget.class.getDeclaredMethod("addStatic", int.class, int.class);
        try {
            mBridge.hookMethod(target, new XC_MethodHook() {});
            fail("Expected IllegalStateException when transport is not initialized");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("not initialized"));
        }
        assertFalse(LsplantNative.isInitialized());
    }

    @Test
    public void rejectsAbstractAndInterfaceMembers() throws Exception {
        Method ifaceMethod = Runnable.class.getDeclaredMethod("run");
        try {
            mBridge.hookMethod(ifaceMethod, new XC_MethodHook() {});
            fail("Expected IllegalArgumentException for interface method");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("interface"));
        }

        Method abstractMethod = AbstractSample.class.getDeclaredMethod("doWork");
        try {
            mBridge.hookMethod(abstractMethod, new XC_MethodHook() {});
            fail("Expected IllegalArgumentException for abstract method");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("abstract"));
        }
    }

    @Test
    public void hooksStaticAndInstanceMethodsWithBeforeAfterAndArgMutation() throws Throwable {
        Method staticTarget = SampleTarget.class.getDeclaredMethod("addStatic", int.class, int.class);
        mBridge.hookMethod(staticTarget, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                assertNull(param.thisObject);
                assertEquals(2, param.args.length);
                param.args[0] = ((Integer) param.args[0]) + 10;
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                param.setResult(((Integer) param.getResult()) * 2);
            }
        });

        Object staticResult = mTransport.invokeHooked(staticTarget, new Object[]{2, 3});
        assertEquals(30, staticResult); // (12 + 3) * 2

        SampleTarget instance = new SampleTarget(100);
        Method instanceTarget = SampleTarget.class.getDeclaredMethod("formatTag", String.class);
        mBridge.hookMethod(instanceTarget, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                assertSame(instance, param.thisObject);
                param.args[0] = "lsplant-" + param.args[0];
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                param.setResult("[" + param.getResult() + "]");
            }
        });

        Object instResult = mTransport.invokeHooked(instanceTarget, new Object[]{instance, "ok"});
        assertEquals("[100:lsplant-ok]", instResult);
    }

    @Test
    public void executesCallbacksInPriorityOrderAndSupportsEarlyReturn() throws Throwable {
        Method target = SampleTarget.class.getDeclaredMethod("addStatic", int.class, int.class);
        List<String> events = new ArrayList<>();

        XC_MethodHook high = new XC_MethodHook(XC_MethodHook.PRIORITY_HIGHEST) {
            @Override protected void beforeHookedMethod(MethodHookParam param) { events.add("before-high"); }
            @Override protected void afterHookedMethod(MethodHookParam param) { events.add("after-high"); }
        };
        XC_MethodHook mid = new XC_MethodHook(XC_MethodHook.PRIORITY_DEFAULT) {
            @Override protected void beforeHookedMethod(MethodHookParam param) { events.add("before-mid"); }
            @Override protected void afterHookedMethod(MethodHookParam param) { events.add("after-mid"); }
        };
        XC_MethodHook low = new XC_MethodHook(XC_MethodHook.PRIORITY_LOWEST) {
            @Override protected void beforeHookedMethod(MethodHookParam param) { events.add("before-low"); }
            @Override protected void afterHookedMethod(MethodHookParam param) { events.add("after-low"); }
        };

        mBridge.hookMethod(target, low);
        mBridge.hookMethod(target, high);
        mBridge.hookMethod(target, mid);

        Object result = mTransport.invokeHooked(target, new Object[]{4, 5});
        assertEquals(9, result);
        assertEquals(
                java.util.Arrays.asList(
                        "before-high", "before-mid", "before-low",
                        "after-low", "after-mid", "after-high"),
                events);

        // Early return in highest priority must skip mid/low before hooks and skip original method,
        // while executing high.afterHookedMethod only.
        events.clear();
        mBridge.unhookMember(target);
        XC_MethodHook earlyHigh = new XC_MethodHook(XC_MethodHook.PRIORITY_HIGHEST) {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                events.add("early-before-high");
                param.setResult(777);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                events.add("early-after-high:" + param.getResult());
            }
        };
        mBridge.hookMethod(target, low);
        mBridge.hookMethod(target, earlyHigh);

        Object earlyResult = mTransport.invokeHooked(target, new Object[]{4, 5});
        assertEquals(777, earlyResult);
        assertEquals(java.util.Arrays.asList("early-before-high", "early-after-high:777"), events);
    }

    @Test
    public void supportsMethodReplacementAndInvokeOriginalMethod() throws Throwable {
        Method target = SampleTarget.class.getDeclaredMethod("addStatic", int.class, int.class);
        AtomicInteger replacementCalls = new AtomicInteger();

        mBridge.hookMethod(target, new XC_MethodReplacement() {
            @Override
            protected Object replaceHookedMethod(MethodHookParam param) throws Throwable {
                replacementCalls.incrementAndGet();
                int original = (Integer) mBridge.invokeOriginalMethod(
                        param.method, param.thisObject, new Object[]{20, 30});
                return original + 5;
            }
        });

        assertEquals(55, mTransport.invokeHooked(target, new Object[]{1, 2}));
        assertEquals(1, replacementCalls.get());
        // Direct invokeOriginalMethod must bypass replacement entirely.
        assertEquals(3, mBridge.invokeOriginalMethod(target, null, new Object[]{1, 2}));
        assertEquals(1, replacementCalls.get());
    }

    @Test
    public void propagatesOriginalAndReplacementExceptionsToCaller() throws Throwable {
        Method failingOriginal = SampleTarget.class.getDeclaredMethod("failIfNegative", int.class);
        final Throwable[] seenInAfter = new Throwable[1];
        mBridge.hookMethod(failingOriginal, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                assertTrue(param.hasThrowable());
                seenInAfter[0] = param.getThrowable();
            }
        });

        try {
            mTransport.invokeHooked(failingOriginal, new Object[]{-5});
            fail("Expected IllegalStateException from original method");
        } catch (IllegalStateException expected) {
            assertEquals("negative:-5", expected.getMessage());
            assertSame(expected, seenInAfter[0]);
        }

        // Replacement exception must also propagate to caller.
        mBridge.unhookMember(failingOriginal);
        mBridge.hookMethod(failingOriginal, new XC_MethodReplacement() {
            @Override
            protected Object replaceHookedMethod(MethodHookParam param) {
                throw new UnsupportedOperationException("blocked by hook");
            }
        });

        try {
            mTransport.invokeHooked(failingOriginal, new Object[]{5});
            fail("Expected UnsupportedOperationException from replacement");
        } catch (UnsupportedOperationException expected) {
            assertEquals("blocked by hook", expected.getMessage());
        }
    }

    @Test
    public void unhookReleasesNativeHookWhenEmptyAndAllowsRehooking() throws Throwable {
        Method target = SampleTarget.class.getDeclaredMethod("addStatic", int.class, int.class);
        XC_MethodHook hook1 = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                param.setResult(((Integer) param.getResult()) + 1);
            }
        };
        XC_MethodHook hook2 = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                param.setResult(((Integer) param.getResult()) + 10);
            }
        };

        mBridge.hookMethod(target, hook1);
        mBridge.hookMethod(target, hook2);
        assertEquals(1, mBridge.getActiveHookCount());
        assertEquals(14, mTransport.invokeHooked(target, new Object[]{1, 2}));

        assertTrue(mBridge.unhookMethod(target, hook1));
        assertTrue(mBridge.isMemberHooked(target));
        assertTrue(mTransport.isHooked(target));
        assertEquals(13, mTransport.invokeHooked(target, new Object[]{1, 2}));

        assertTrue(mBridge.unhookMethod(target, hook2));
        assertFalse(mBridge.isMemberHooked(target));
        assertFalse(mTransport.isHooked(target));
        assertNull(XposedBridge.sHookedMethodCallbacks.get(target));
        assertEquals(1, mTransport.unhookCalls);

        // Re-hook the same member again.
        mBridge.hookMethod(target, hook1);
        assertTrue(mBridge.isMemberHooked(target));
        assertTrue(mTransport.isHooked(target));
        assertEquals(4, mTransport.invokeHooked(target, new Object[]{1, 2}));
    }

    @Test
    public void configureAndDispatchLoadPackageWorksWithLsplantBackend() throws Throwable {
        ArtHookBackendTest.FakeNativeRuntime runtime = new ArtHookBackendTest.FakeNativeRuntime(true, true, null);
        ArtHookBackendTest.InMemoryBridgeTransport bridgeTransport =
                new ArtHookBackendTest.InMemoryBridgeTransport(runtime);
        mBridge.setHookTransportForTesting(bridgeTransport);

        LsplantBackend backend = new LsplantBackend(runtime, mBridge, () -> true);
        assertTrue(backend.initialize(35).isInitialized());

        Application app = ApplicationProvider.getApplicationContext();
        backend.configureEnvironment(app, "com.example.cloned", "com.example.cloned:worker");
        ClassLoader composedCl = backend.createXposedClassLoader(
                app.getClassLoader(), LsplantXposedBridgeTest.class.getClassLoader());
        assertNotNull(composedCl);

        final AtomicBoolean dispatched = new AtomicBoolean(false);
        XC_LoadPackage loadCallback = new XC_LoadPackage() {
            @Override
            public void handleLoadPackage(LoadPackageParam lpparam) {
                if ("com.example.cloned".equals(lpparam.packageName)
                        && "com.example.cloned:worker".equals(lpparam.processName)
                        && lpparam.classLoader == composedCl) {
                    dispatched.set(true);
                }
            }
        };
        XposedBridge.hookLoadPackage(loadCallback);
        try {
            backend.dispatchModuleInitCallbacks();
            assertTrue(dispatched.get());
        } finally {
            XposedBridge.sLoadedPackageCallbacks.remove(loadCallback);
            XposedCompat.context = null;
            XposedCompat.classLoader = null;
            java.lang.reflect.Field clField = XposedCompat.class.getDeclaredField("sandHookXposedClassLoader");
            clField.setAccessible(true);
            clField.set(null, null);
        }
    }

    public abstract static class AbstractSample {
        public abstract void doWork();
    }

    public static final class SampleTarget {
        private final int prefix;

        public SampleTarget(int prefix) {
            this.prefix = prefix;
        }

        public static int addStatic(int a, int b) {
            return a + b;
        }

        public String formatTag(String value) {
            return prefix + ":" + value;
        }

        public static int failIfNegative(int x) {
            if (x < 0) {
                throw new IllegalStateException("negative:" + x);
            }
            return x;
        }
    }

    private static final class FakeHookTransport implements LsplantXposedBridge.HookTransport {
        boolean initialized = true;
        int unhookCalls = 0;
        final Map<Member, Object> hookers = new HashMap<>();
        final Map<Member, Method> callbacks = new HashMap<>();

        @Override
        public boolean isInitialized() {
            return initialized;
        }

        @Override
        public Method hookMethod(Member targetMethod, Object hookerObject, Method callbackMethod) {
            if (!initialized || !(targetMethod instanceof Method)) {
                return null;
            }
            hookers.put(targetMethod, hookerObject);
            callbacks.put(targetMethod, callbackMethod);
            return (Method) targetMethod;
        }

        @Override
        public boolean unhookMethod(Member targetMethod) {
            unhookCalls++;
            callbacks.remove(targetMethod);
            return hookers.remove(targetMethod) != null;
        }

        @Override
        public boolean isHooked(Member targetMethod) {
            return hookers.containsKey(targetMethod);
        }

        @Override
        public boolean deoptimize(Member method) {
            return initialized && method != null;
        }

        @Override
        public String getLastError() {
            return initialized ? null : "fake transport uninitialized";
        }

        Object invokeHooked(Member target, Object[] rawArgs) throws Throwable {
            Object hooker = hookers.get(target);
            Method cb = callbacks.get(target);
            assertNotNull("Expected registered hooker for " + target, hooker);
            assertNotNull("Expected callback method for " + target, cb);
            try {
                return cb.invoke(hooker, new Object[]{rawArgs});
            } catch (InvocationTargetException e) {
                throw e.getCause() != null ? e.getCause() : e;
            }
        }
    }
}
