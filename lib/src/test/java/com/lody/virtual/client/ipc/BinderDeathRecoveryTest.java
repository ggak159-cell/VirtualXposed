package com.lody.virtual.client.ipc;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.DeadObjectException;

import com.lody.virtual.client.env.DeadServerException;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.compat.ActivityManagerCompat;
import com.lody.virtual.helper.ipcbus.IPCSingleton;
import com.lody.virtual.server.interfaces.IActivityManager;
import com.lody.virtual.server.interfaces.IPackageManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class BinderDeathRecoveryTest {

    @Before
    public void setUp() {
        Diagnostics.clear();
        ServiceManagerNative.clearServerFetcher();
        VActivityManager.get().resetSingleton();
        VPackageManager.get().resetSingleton();
    }

    @After
    public void tearDown() {
        VActivityManager.get().resetSingleton();
        VPackageManager.get().resetSingleton();
        ServiceManagerNative.clearServerFetcher();
        Diagnostics.clear();
    }

    @Test
    public void clearServerFetcherAdvancesEpochAndInvalidatesIpcSingleton() {
        long initialEpoch = ServiceManagerNative.getServerEpoch();
        AtomicInteger creationCount = new AtomicInteger(0);
        IPCSingleton<String> singleton = new IPCSingleton<>(String.class,
                () -> "proxy-" + creationCount.incrementAndGet());

        assertEquals("proxy-1", singleton.get());
        assertEquals("proxy-1", singleton.get());

        Binder unrelated = new Binder();
        ServiceManagerNative.clearServerFetcher(unrelated);
        assertEquals(initialEpoch, ServiceManagerNative.getServerEpoch());
        assertEquals("proxy-1", singleton.get());

        ServiceManagerNative.clearServerFetcher();
        assertNotEquals(initialEpoch, ServiceManagerNative.getServerEpoch());
        assertEquals("proxy-2", singleton.get());
    }

    @Test
    public void activityManagerRetriesOnceAfterDeadObjectExceptionAndSucceeds() {
        AtomicInteger callCount = new AtomicInteger(0);
        IActivityManager recoveringProxy = (IActivityManager) Proxy.newProxyInstance(
                IActivityManager.class.getClassLoader(),
                new Class<?>[] {IActivityManager.class},
                (proxy, method, args) -> {
                    if ("getSystemPid".equals(method.getName())) {
                        if (callCount.incrementAndGet() == 1) {
                            throw new DeadObjectException("simulated :x death");
                        }
                        return 4242;
                    }
                    return null;
                }
        );

        VActivityManager.get().setSingletonForTesting(
                new IPCSingleton<>(IActivityManager.class, () -> recoveringProxy));

        int pid = VActivityManager.get().getSystemPid();
        assertEquals(4242, pid);
        assertEquals(2, callCount.get());
    }

    @Test
    public void repeatedDeadObjectExceptionWrapsIntoDeadServerExceptionWithServerConnectionLost() {
        IActivityManager deadAm = (IActivityManager) Proxy.newProxyInstance(
                IActivityManager.class.getClassLoader(),
                new Class<?>[] {IActivityManager.class},
                (proxy, method, args) -> {
                    if ("prepareStartActivity".equals(method.getName())) {
                        throw new DeadObjectException("remote :x died");
                    }
                    if ("getSystemPid".equals(method.getName())) {
                        throw new DeadObjectException("remote :x died");
                    }
                    return null;
                }
        );
        IPackageManager healthyPm = (IPackageManager) Proxy.newProxyInstance(
                IPackageManager.class.getClassLoader(),
                new Class<?>[] {IPackageManager.class},
                (proxy, method, args) -> {
                    ActivityInfo ai = new ActivityInfo();
                    ai.packageName = "com.google.android.documentsui";
                    ai.name = "com.android.documentsui.files.FilesActivity";
                    ai.processName = "com.google.android.documentsui";
                    if ("getActivityInfo".equals(method.getName())) {
                        return ai;
                    }
                    if ("resolveIntent".equals(method.getName())) {
                        android.content.pm.ResolveInfo ri = new android.content.pm.ResolveInfo();
                        ri.activityInfo = ai;
                        return ri;
                    }
                    return null;
                }
        );
        VActivityManager.get().setSingletonForTesting(new IPCSingleton<>(IActivityManager.class, () -> deadAm));
        VPackageManager.get().setSingletonForTesting(new IPCSingleton<>(IPackageManager.class, () -> healthyPm));

        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setComponent(new ComponentName("com.google.android.documentsui",
                "com.android.documentsui.files.FilesActivity"));
        intent.setPackage("com.google.android.documentsui");

        Bundle res = VActivityManager.get().prepareStartActivity(intent, 0);
        assertNotNull(res);
        assertEquals(ActivityManagerCompat.START_ABORTED, res.getInt("result"));
        assertEquals(Diagnostics.SERVER_CONNECTION_LOST, res.getString(Diagnostics.EXTRA_ERROR_CODE));
        String errMsg = res.getString(Diagnostics.EXTRA_ERROR_MESSAGE);
        assertNotNull(errMsg);
        assertTrue("Expected DeadServerException in diagnostic message: " + errMsg,
                errMsg.contains("DeadServerException"));
        assertFalse("Server crash must never be misclassified as SYSTEM_APP_UNSUPPORTED",
                Diagnostics.SYSTEM_APP_UNSUPPORTED.equals(res.getString(Diagnostics.EXTRA_ERROR_CODE)));
        assertFalse("Server crash must never be misclassified as STUB_ACTIVITY_FAILED",
                Diagnostics.STUB_ACTIVITY_FAILED.equals(res.getString(Diagnostics.EXTRA_ERROR_CODE)));

        try {
            VActivityManager.get().getSystemPid();
            fail("Expected DeadServerException when server remains dead");
        } catch (DeadServerException expected) {
            assertTrue(expected.getCause() instanceof DeadObjectException);
        }
    }

    @Test
    public void packageManagerRetriesOnceOnRemoteException() {
        AtomicInteger attempts = new AtomicInteger(0);
        IPackageManager recoveringPm = (IPackageManager) Proxy.newProxyInstance(
                IPackageManager.class.getClassLoader(),
                new Class<?>[] {IPackageManager.class},
                (proxy, method, args) -> {
                    if ("getPackageUid".equals(method.getName())) {
                        if (attempts.incrementAndGet() == 1) {
                            throw new DeadObjectException("transient PM failure");
                        }
                        return 10042;
                    }
                    return null;
                }
        );
        VPackageManager.get().setSingletonForTesting(new IPCSingleton<>(IPackageManager.class, () -> recoveringPm));

        int uid = VPackageManager.get().getPackageUid("com.example.app", 0);
        assertEquals(10042, uid);
        assertEquals(2, attempts.get());
    }
}
