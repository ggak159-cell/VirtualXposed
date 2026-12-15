package com.lody.virtual.sandxposed;

import com.lody.virtual.helper.utils.OSUtils;
import com.swift.sandhook.SandHook;
import com.swift.sandhook.xposedcompat.XposedCompat;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public class SandHookHelper {


    public static void initHookPolicy() {
        com.lody.virtual.sandxposed.backend.ArtHookBackend backend =
                com.lody.virtual.sandxposed.backend.ArtHookBackendRegistry.getActiveBackend();
        if (backend != null) {
            backend.disableVmInline();
            return;
        }
        try {
            SandHook.disableVMInline();
        } catch (Throwable t) {
            android.util.Log.w("SandHook", "disableVMInline failed: " + t.getMessage());
        }
        if (OSUtils.getInstance().isAndroidQ() || android.os.Build.VERSION.SDK_INT >= 29) {
            XposedCompat.useInternalStub = false;
            try {
                if (XposedCompat.context != null) {
                    XposedCompat.cacheDir = XposedCompat.context.getCacheDir();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    //hash to avoid sandbox io redirect
    public static String MD5(String source) {
        try {
            MessageDigest messageDigest = MessageDigest.getInstance("MD5");
            messageDigest.update(source.getBytes());
            return new BigInteger(1, messageDigest.digest()).toString(32);
        } catch (NoSuchAlgorithmException e) {
            e.printStackTrace();
        }
        return source;
    }

}
