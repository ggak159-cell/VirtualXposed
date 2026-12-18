package com.lody.virtual.client.hook.proxies.window.session;

import android.os.IInterface;

import com.lody.virtual.client.hook.base.MethodInvocationProxy;
import com.lody.virtual.client.hook.base.MethodInvocationStub;

/**
 * @author Lody
 */
public class WindowSessionPatch extends MethodInvocationProxy<MethodInvocationStub<IInterface>> {

	public WindowSessionPatch(IInterface session) {
		super(new MethodInvocationStub<>(session));
	}

	public static boolean isWrapped(IInterface session) {
		return MethodInvocationStub.isHooked(session);
	}

	public static IInterface wrap(IInterface session) {
		if (session == null || isWrapped(session)) {
			return session;
		}
		return new WindowSessionPatch(session).getInvocationStub().getProxyInterface();
	}

	@Override
	public void onBindMethods() {
		addMethodProxy(new BaseMethodProxy("add"));
		addMethodProxy(new BaseMethodProxy("addToDisplay"));
		addMethodProxy(new BaseMethodProxy("addToDisplayAsUser"));
		addMethodProxy(new BaseMethodProxy("addToDisplayWithoutInputChannel"));
		addMethodProxy(new BaseMethodProxy("addToDisplayWithoutInputChannelAsUser"));
		addMethodProxy(new BaseMethodProxy("addWithoutInputChannel"));
		addMethodProxy(new BaseMethodProxy("relayout"));
		addMethodProxy(new BaseMethodProxy("relayoutAsync"));
		addMethodProxy(new BaseMethodProxy("finishDrawing"));
		addMethodProxy(new BaseMethodProxy("finishMovingTask"));
		addMethodProxy(new BaseMethodProxy("updatePointerIcon"));
		addMethodProxy(new BaseMethodProxy("insetsModified"));
		addMethodProxy(new BaseMethodProxy("performDrag"));
		addMethodProxy(new BaseMethodProxy("reportDropResult"));
		addMethodProxy(new BaseMethodProxy("pokeDrawLock"));
		addMethodProxy(new BaseMethodProxy("grantInputChannel"));
		addMethodProxy(new BaseMethodProxy("updateInputChannel"));
		addMethodProxy(new BaseMethodProxy("generateDisplayHash"));
	}

	@Override
	public void inject() throws Throwable {
		// <EMPTY>
	}

	@Override
	public boolean isEnvBad() {
		return getInvocationStub().getProxyInterface() == null;
	}
}
