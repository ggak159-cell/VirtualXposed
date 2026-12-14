package com.lody.virtual.client.natives;

import android.hardware.Camera;
import android.media.AudioRecord;
import android.os.Build;

import com.lody.virtual.helper.utils.VLog;

import java.lang.reflect.Method;

import dalvik.system.DexFile;

/**
 * @author Lody
 */
public class NativeMethods {

    private static final String TAG = "NativeMethods";

    public static int gCameraMethodType;
    public static Method gCameraNativeSetup;

    public static Method gOpenDexFileNative;

    public static Method gAudioRecordNativeCheckPermission;

    public static void init() {
        String methodName =
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT ? "openDexFileNative" : "openDexFile";
        try {
            for (Method method : DexFile.class.getDeclaredMethods()) {
                if (method.getName().equals(methodName)) {
                    gOpenDexFileNative = method;
                    break;
                }
            }
            if (gOpenDexFileNative != null) {
                gOpenDexFileNative.setAccessible(true);
            } else {
                VLog.w(TAG, "DexFile." + methodName + " not found on API " + Build.VERSION.SDK_INT);
            }
        } catch (Throwable err) {
            VLog.w(TAG, "Failed resolving DexFile." + methodName + ": " + err.getMessage());
            gOpenDexFileNative = null;
        }

        gCameraMethodType = -1;
        try {
            gCameraNativeSetup = Camera.class.getDeclaredMethod("native_setup", Object.class, int.class, String.class);
            gCameraMethodType = 1;
        } catch (NoSuchMethodException ignored) {
        }
        if (gCameraNativeSetup == null) {
            try {
                gCameraNativeSetup = Camera.class.getDeclaredMethod("native_setup", Object.class, int.class, int.class, String.class);
                gCameraMethodType = 2;
            } catch (NoSuchMethodException ignored) {
            }
        }
        // HuaWei common
        if (gCameraNativeSetup == null) {
            try {
                gCameraNativeSetup = Camera.class.getDeclaredMethod("native_setup", Object.class, int.class, int.class, String.class, boolean.class);
                gCameraMethodType = 3;
            } catch (NoSuchMethodException ignored) {
            }
        }
        // HUAWEI MediaPad X1 7.0
        if (gCameraNativeSetup == null) {
            try {
                gCameraNativeSetup = Camera.class.getDeclaredMethod("native_setup", Object.class, int.class, String.class, boolean.class);
                gCameraMethodType = 4;
            } catch (NoSuchMethodException ignored) {
            }
        }
        if (gCameraNativeSetup != null) {
            try {
                gCameraNativeSetup.setAccessible(true);
            } catch (Throwable err) {
                VLog.w(TAG, "Unable to set Camera.native_setup accessible: " + err.getMessage());
                gCameraNativeSetup = null;
            }
        }

        try {
            for (Method mth : AudioRecord.class.getDeclaredMethods()) {
                if (mth.getName().equals("native_check_permission")
                        && mth.getParameterTypes().length == 1
                        && mth.getParameterTypes()[0] == String.class) {
                    gAudioRecordNativeCheckPermission = mth;
                    mth.setAccessible(true);
                    break;
                }
            }
        } catch (Throwable err) {
            VLog.w(TAG, "Failed resolving AudioRecord.native_check_permission: " + err.getMessage());
            gAudioRecordNativeCheckPermission = null;
        }
    }

}
