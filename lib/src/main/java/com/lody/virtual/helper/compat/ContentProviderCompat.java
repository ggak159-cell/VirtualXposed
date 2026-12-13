package com.lody.virtual.helper.compat;

import android.content.ContentProviderClient;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Build.VERSION;
import android.os.Bundle;
import android.os.RemoteException;
import android.os.SystemClock;

/**
 * @author Lody
 */
public class ContentProviderCompat {

    public static Bundle call(Context context, Uri uri, String method, String arg, Bundle extras) {
        if (context == null || uri == null) {
            return null;
        }

        // 1. Direct ContentResolver.call is preferred on modern Android as it manages IPC & process life cycle
        try {
            if (VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.getAuthority() != null) {
                Bundle res = context.getContentResolver().call(uri.getAuthority(), method, arg, extras);
                if (res != null) {
                    return res;
                }
            }
            if (VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                Bundle res = context.getContentResolver().call(uri, method, arg, extras);
                if (res != null) {
                    return res;
                }
            }
        } catch (Throwable ignored) {
        }

        // 2. ContentProviderClient fallback with retries
        ContentProviderClient client = crazyAcquireContentProvider(context, uri);
        if (client == null) {
            return null;
        }
        Bundle res = null;
        try {
            if (VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.getAuthority() != null) {
                res = client.call(uri.getAuthority(), method, arg, extras);
            } else {
                res = client.call(method, arg, extras);
            }
        } catch (Throwable e) {
            e.printStackTrace();
        } finally {
            releaseQuietly(client);
        }
        return res;
    }


    private static ContentProviderClient acquireContentProviderClient(Context context, Uri uri) {
        if (context == null || uri == null) {
            return null;
        }
        try {
            if (VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                return context.getContentResolver().acquireUnstableContentProviderClient(uri);
            }
            return context.getContentResolver().acquireContentProviderClient(uri);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static ContentProviderClient crazyAcquireContentProvider(Context context, Uri uri) {
        ContentProviderClient client = acquireContentProviderClient(context, uri);
        if (client == null) {
            int retry = 0;
            while (retry < 20 && client == null) {
                SystemClock.sleep(150);
                retry++;
                client = acquireContentProviderClient(context, uri);
            }
        }
        return client;
    }

    public static ContentProviderClient crazyAcquireContentProvider(Context context, String name) {
        ContentProviderClient client = acquireContentProviderClient(context, name);
        if (client == null) {
            int retry = 0;
            while (retry < 20 && client == null) {
                SystemClock.sleep(150);
                retry++;
                client = acquireContentProviderClient(context, name);
            }
        }
        return client;
    }

    private static ContentProviderClient acquireContentProviderClient(Context context, String name) {
        if (context == null || name == null) {
            return null;
        }
        try {
            if (VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                return context.getContentResolver().acquireUnstableContentProviderClient(name);
            }
            return context.getContentResolver().acquireContentProviderClient(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void releaseQuietly(ContentProviderClient client) {
        if (client != null) {
            try {
                if (VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    client.close();
                } else {
                    client.release();
                }
            } catch (Exception ignored) {
            }
        }
    }
}