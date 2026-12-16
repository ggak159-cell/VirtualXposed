// IUiCallback.aidl
package com.lody.virtual.server.interfaces;

interface IUiCallback {
    void onAppOpened(in String packageName, in int userId);
    void onAppLaunchFailed(in String packageName, in int userId, in String errorCode, in String detail);
}
