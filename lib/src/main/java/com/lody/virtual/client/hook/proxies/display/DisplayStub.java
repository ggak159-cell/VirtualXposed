package com.lody.virtual.client.hook.proxies.display;

import android.annotation.TargetApi;
import android.os.Build;
import android.os.IInterface;

import com.lody.virtual.client.hook.base.MethodInvocationProxy;
import com.lody.virtual.client.hook.base.MethodInvocationStub;
import com.lody.virtual.client.hook.base.ReplaceCallingPkgMethodProxy;

import mirror.android.hardware.display.DisplayManagerGlobal;

/**
 * @author Lody
 */
@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
public class DisplayStub extends MethodInvocationProxy<MethodInvocationStub<IInterface>> {
	private static IInterface resolveDisplayManager() {
		if (DisplayManagerGlobal.getInstance == null || DisplayManagerGlobal.mDm == null) {
			return null;
		}
		Object dmg = DisplayManagerGlobal.getInstance.call();
		return dmg != null ? DisplayManagerGlobal.mDm.get(dmg) : null;
	}

	public DisplayStub() {
		super(new MethodInvocationStub<IInterface>(resolveDisplayManager()));
	}

	@Override
	protected void onBindMethods() {
		super.onBindMethods();
		addMethodProxy(new ReplaceCallingPkgMethodProxy("createVirtualDisplay"));
	}

	@Override
	public void inject() throws Throwable {
		IInterface proxy = getInvocationStub().getProxyInterface();
		if (proxy == null || DisplayManagerGlobal.getInstance == null || DisplayManagerGlobal.mDm == null) {
			return;
		}
		Object dmg = DisplayManagerGlobal.getInstance.call();
		if (dmg != null) {
			DisplayManagerGlobal.mDm.set(dmg, proxy);
		}
	}

	@Override
	public boolean isEnvBad() {
		IInterface mDm = resolveDisplayManager();
		IInterface proxy = getInvocationStub().getProxyInterface();
		return proxy != null && mDm != null && mDm != proxy;
	}
}
