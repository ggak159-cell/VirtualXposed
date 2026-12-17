package com.lody.virtual.client.core;

import android.os.Build;

import com.lody.virtual.client.hook.base.MethodInvocationProxy;
import com.lody.virtual.client.hook.base.MethodInvocationStub;
import com.lody.virtual.client.hook.delegate.AppInstrumentation;
import com.lody.virtual.client.hook.proxies.account.AccountManagerStub;
import com.lody.virtual.client.hook.proxies.alarm.AlarmManagerStub;
import com.lody.virtual.client.hook.proxies.am.ActivityManagerStub;
import com.lody.virtual.client.hook.proxies.am.HCallbackStub;
import com.lody.virtual.client.hook.proxies.appops.AppOpsManagerStub;
import com.lody.virtual.client.hook.proxies.appwidget.AppWidgetManagerStub;
import com.lody.virtual.client.hook.proxies.atm.ActivityTaskManagerStub;
import com.lody.virtual.client.hook.proxies.audio.AudioManagerStub;
import com.lody.virtual.client.hook.proxies.backup.BackupManagerStub;
import com.lody.virtual.client.hook.proxies.bluetooth.BluetoothStub;
import com.lody.virtual.client.hook.proxies.clipboard.ClipBoardStub;
import com.lody.virtual.client.hook.proxies.connectivity.ConnectivityStub;
import com.lody.virtual.client.hook.proxies.content.ContentServiceStub;
import com.lody.virtual.client.hook.proxies.context_hub.ContextHubServiceStub;
import com.lody.virtual.client.hook.proxies.devicepolicy.DevicePolicyManagerStub;
import com.lody.virtual.client.hook.proxies.display.DisplayStub;
import com.lody.virtual.client.hook.proxies.dropbox.DropBoxManagerStub;
import com.lody.virtual.client.hook.proxies.fingerprint.FingerprintManagerStub;
import com.lody.virtual.client.hook.proxies.graphics.GraphicsStatsStub;
import com.lody.virtual.client.hook.proxies.imms.MmsStub;
import com.lody.virtual.client.hook.proxies.input.InputMethodManagerStub;
import com.lody.virtual.client.hook.proxies.isms.ISmsStub;
import com.lody.virtual.client.hook.proxies.isub.ISubStub;
import com.lody.virtual.client.hook.proxies.job.JobServiceStub;
import com.lody.virtual.client.hook.proxies.libcore.LibCoreStub;
import com.lody.virtual.client.hook.proxies.location.LocationManagerStub;
import com.lody.virtual.client.hook.proxies.media.router.MediaRouterServiceStub;
import com.lody.virtual.client.hook.proxies.media.session.SessionManagerStub;
import com.lody.virtual.client.hook.proxies.mount.MountServiceStub;
import com.lody.virtual.client.hook.proxies.network.NetworkManagementStub;
import com.lody.virtual.client.hook.proxies.notification.NotificationManagerStub;
import com.lody.virtual.client.hook.proxies.persistent_data_block.PersistentDataBlockServiceStub;
import com.lody.virtual.client.hook.proxies.phonesubinfo.PhoneSubInfoStub;
import com.lody.virtual.client.hook.proxies.pm.PackageManagerStub;
import com.lody.virtual.client.hook.proxies.power.PowerManagerStub;
import com.lody.virtual.client.hook.proxies.restriction.RestrictionStub;
import com.lody.virtual.client.hook.proxies.search.SearchManagerStub;
import com.lody.virtual.client.hook.proxies.shortcut.ShortcutServiceStub;
import com.lody.virtual.client.hook.proxies.telephony.TelephonyRegistryStub;
import com.lody.virtual.client.hook.proxies.telephony.TelephonyStub;
import com.lody.virtual.client.hook.proxies.usage.UsageStatsManagerStub;
import com.lody.virtual.client.hook.proxies.user.UserManagerStub;
import com.lody.virtual.client.hook.proxies.vibrator.VibratorStub;
import com.lody.virtual.client.hook.proxies.view.AutoFillManagerStub;
import com.lody.virtual.client.hook.proxies.wifi.WifiManagerStub;
import com.lody.virtual.client.hook.proxies.wifi_scanner.WifiScannerStub;
import com.lody.virtual.client.hook.proxies.window.WindowManagerStub;
import com.lody.virtual.client.interfaces.IInjector;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.utils.VLog;

import java.util.HashMap;
import java.util.Map;

import static android.os.Build.VERSION_CODES.JELLY_BEAN_MR1;
import static android.os.Build.VERSION_CODES.JELLY_BEAN_MR2;
import static android.os.Build.VERSION_CODES.KITKAT;
import static android.os.Build.VERSION_CODES.LOLLIPOP;
import static android.os.Build.VERSION_CODES.LOLLIPOP_MR1;
import static android.os.Build.VERSION_CODES.M;
import static android.os.Build.VERSION_CODES.N;

/**
 * @author Lody
 *
 */
public final class InvocationStubManager {

    private static final String TAG = "InvocationStubManager";
    private static InvocationStubManager sInstance = new InvocationStubManager();
    private static boolean sInit;

	private Map<Class<?>, IInjector> mInjectors = new HashMap<>(13);

	private InvocationStubManager() {
	}

	public static InvocationStubManager getInstance() {
		return sInstance;
	}

	void injectAll() throws Throwable {
		for (IInjector injector : mInjectors.values()) {
			try {
				injector.inject();
				if (injector.isEnvBad()) {
					Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED,
							injector.getClass().getSimpleName() + " verification failed (isEnvBad=true)", null);
				}
			} catch (Throwable e) {
				VLog.e(TAG, "Hook inject failed for " + injector.getClass().getSimpleName() + ": " + e);
				Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED,
						"Hook inject failed for " + injector.getClass().getSimpleName(), e);
			}
		}
		// Only virtual app client processes need Activity instrumentation hooks.
		if (VirtualCore.get().isVAppProcess()) {
			try {
				AppInstrumentation instrumentation = AppInstrumentation.getDefault();
				instrumentation.inject();
				addInjector(instrumentation);
				if (instrumentation.isEnvBad()) {
					Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED,
							"AppInstrumentation verification failed (isEnvBad=true)", null);
				}
			} catch (Throwable e) {
				VLog.e(TAG, "AppInstrumentation inject failed: " + e);
				Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED,
						"AppInstrumentation inject failed", e);
			}
		}
	}

    /**
	 * @return if the InvocationStubManager has been initialized.
	 */
	public boolean isInit() {
		return sInit;
	}


	public void init() throws Throwable {
		if (isInit()) {
			throw new IllegalStateException("InvocationStubManager Has been initialized.");
		}
		injectInternal();
		sInit = true;

	}

	private void injectInternal() throws Throwable {
		if (VirtualCore.get().isMainProcess()) {
			return;
		}
		if (VirtualCore.get().isServerProcess()) {
			safeAddInjector("ActivityManagerStub", ActivityManagerStub::new);
			safeAddInjector("PackageManagerStub", PackageManagerStub::new);
			return;
		}
		if (VirtualCore.get().isVAppProcess()) {
			safeAddInjector("LibCoreStub", LibCoreStub::new);
			safeAddInjector("ActivityManagerStub", ActivityManagerStub::new);
			safeAddInjector("PackageManagerStub", PackageManagerStub::new);
			safeAddInjector("HCallbackStub", HCallbackStub::getDefault);
			safeAddInjector("ISmsStub", ISmsStub::new);
			safeAddInjector("ISubStub", ISubStub::new);
			safeAddInjector("DropBoxManagerStub", DropBoxManagerStub::new);
			safeAddInjector("NotificationManagerStub", NotificationManagerStub::new);
			safeAddInjector("LocationManagerStub", LocationManagerStub::new);
			safeAddInjector("WindowManagerStub", WindowManagerStub::new);
			safeAddInjector("ClipBoardStub", ClipBoardStub::new);
			safeAddInjector("MountServiceStub", MountServiceStub::new);
			safeAddInjector("BackupManagerStub", BackupManagerStub::new);
			safeAddInjector("TelephonyStub", TelephonyStub::new);
			safeAddInjector("TelephonyRegistryStub", TelephonyRegistryStub::new);
			safeAddInjector("PhoneSubInfoStub", PhoneSubInfoStub::new);
			safeAddInjector("PowerManagerStub", PowerManagerStub::new);
			safeAddInjector("AppWidgetManagerStub", AppWidgetManagerStub::new);
			safeAddInjector("AccountManagerStub", AccountManagerStub::new);
			safeAddInjector("AudioManagerStub", AudioManagerStub::new);
			safeAddInjector("SearchManagerStub", SearchManagerStub::new);
			safeAddInjector("ContentServiceStub", ContentServiceStub::new);
			safeAddInjector("ConnectivityStub", ConnectivityStub::new);

			if (Build.VERSION.SDK_INT >= JELLY_BEAN_MR2) {
				safeAddInjector("VibratorStub", VibratorStub::new);
				safeAddInjector("WifiManagerStub", WifiManagerStub::new);
				safeAddInjector("BluetoothStub", BluetoothStub::new);
				safeAddInjector("ContextHubServiceStub", ContextHubServiceStub::new);
			}
			if (Build.VERSION.SDK_INT >= JELLY_BEAN_MR1) {
				safeAddInjector("UserManagerStub", UserManagerStub::new);
			}

			if (Build.VERSION.SDK_INT >= JELLY_BEAN_MR1) {
				safeAddInjector("DisplayStub", DisplayStub::new);
			}
			if (Build.VERSION.SDK_INT >= LOLLIPOP) {
				safeAddInjector("PersistentDataBlockServiceStub", PersistentDataBlockServiceStub::new);
				safeAddInjector("InputMethodManagerStub", InputMethodManagerStub::new);
				safeAddInjector("MmsStub", MmsStub::new);
				safeAddInjector("SessionManagerStub", SessionManagerStub::new);
				safeAddInjector("JobServiceStub", JobServiceStub::new);
				safeAddInjector("RestrictionStub", RestrictionStub::new);
			}
			if (Build.VERSION.SDK_INT >= KITKAT) {
				safeAddInjector("AlarmManagerStub", AlarmManagerStub::new);
				safeAddInjector("AppOpsManagerStub", AppOpsManagerStub::new);
				safeAddInjector("MediaRouterServiceStub", MediaRouterServiceStub::new);
			}
			if (Build.VERSION.SDK_INT >= LOLLIPOP_MR1) {
				safeAddInjector("GraphicsStatsStub", GraphicsStatsStub::new);
				safeAddInjector("UsageStatsManagerStub", UsageStatsManagerStub::new);
			}
			if (Build.VERSION.SDK_INT >= M) {
				safeAddInjector("FingerprintManagerStub", FingerprintManagerStub::new);
				safeAddInjector("NetworkManagementStub", NetworkManagementStub::new);
			}
			if (Build.VERSION.SDK_INT >= N) {
				safeAddInjector("WifiScannerStub", WifiScannerStub::new);
				safeAddInjector("ShortcutServiceStub", ShortcutServiceStub::new);
				safeAddInjector("DevicePolicyManagerStub", DevicePolicyManagerStub::new);
			}
			if (Build.VERSION.SDK_INT >= 26) {
				safeAddInjector("AutoFillManagerStub", AutoFillManagerStub::new);
			}
			if (Build.VERSION.SDK_INT >= 29) {
				safeAddInjector("ActivityTaskManagerStub", ActivityTaskManagerStub::new);
			}
		}
	}

	private interface InjectorFactory {
		IInjector create() throws Throwable;
	}

	private void safeAddInjector(String name, InjectorFactory factory) {
		try {
			IInjector injector = factory.create();
			if (injector != null) {
				addInjector(injector);
			}
		} catch (Throwable e) {
			VLog.w(TAG, "Optional injector init skipped (%s): %s", name, e.getMessage());
			Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED, TAG,
					"Failed constructing injector " + name, e);
		}
	}

	private void addInjector(IInjector IInjector) {
		mInjectors.put(IInjector.getClass(), IInjector);
	}

	public <T extends IInjector> T findInjector(Class<T> clazz) {
		// noinspection unchecked
		return (T) mInjectors.get(clazz);
	}

	public <T extends IInjector> void checkEnv(Class<T> clazz) {
		IInjector IInjector = findInjector(clazz);
		if (IInjector != null && IInjector.isEnvBad()) {
			try {
				IInjector.inject();
				if (IInjector.isEnvBad()) {
					Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED,
							IInjector.getClass().getSimpleName() + " remained unhooked after checkEnv re-inject", null);
				}
			} catch (Throwable e) {
				VLog.e(TAG, "checkEnv re-inject failed for " + IInjector.getClass().getSimpleName() + ": " + e);
				Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED,
						"checkEnv re-inject failed for " + IInjector.getClass().getSimpleName(), e);
			}
		}
	}

	public <T extends IInjector, H extends MethodInvocationStub> H getInvocationStub(Class<T> injectorClass) {
		T injector = findInjector(injectorClass);
		if (injector != null && injector instanceof MethodInvocationProxy) {
			// noinspection unchecked
			return (H) ((MethodInvocationProxy) injector).getInvocationStub();
		}
		return null;
	}

}