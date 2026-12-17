package com.lody.virtual.helper.compat;

import android.content.ContentProviderClient;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Build.VERSION;
import android.os.Bundle;
import android.os.SystemClock;

import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.utils.VLog;

/**
 * Compatibility wrapper for ContentResolver/ContentProviderClient IPC calls that preserves
 * exact exception causes, error diagnostic Bundles, and null-response details.
 *
 * @author Lody
 */
public class ContentProviderCompat {

    private static final String TAG = "ContentProviderCompat";

    public static final class CallResult {
        public final Bundle bundle;
        public final Throwable error;
        public final String failureReason;
        public final boolean providerReturnedNull;

        public CallResult(Bundle bundle, Throwable error, String failureReason, boolean providerReturnedNull) {
            this.bundle = bundle;
            this.error = error;
            this.failureReason = failureReason;
            this.providerReturnedNull = providerReturnedNull;
        }

        public boolean hasErrorBundle() {
            return bundle != null && bundle.containsKey(Diagnostics.EXTRA_ERROR_CODE);
        }

        public String getBundleErrorCode() {
            return bundle != null ? bundle.getString(Diagnostics.EXTRA_ERROR_CODE) : null;
        }

        public String getBundleErrorMessage() {
            return bundle != null ? bundle.getString(Diagnostics.EXTRA_ERROR_MESSAGE) : null;
        }

        public boolean isSuccess() {
            return bundle != null && !hasErrorBundle() && error == null;
        }
    }

    public static Bundle call(Context context, Uri uri, String method, String arg, Bundle extras) {
        CallResult result = callWithResult(context, uri, method, arg, extras);
        if (result.error != null || result.failureReason != null) {
            VLog.w(TAG, "call(%s, %s) returned diagnostic failure: %s",
                    uri != null ? uri.toString() : "null",
                    method,
                    result.failureReason);
        }
        return result.bundle;
    }

    public static CallResult callWithResult(Context context, Uri uri, String method, String arg, Bundle extras) {
        if (context == null || uri == null) {
            return new CallResult(null, null,
                    "Context or URI is null (context=" + (context != null) + ", uri=" + uri + ")", false);
        }
        String authority = uri.getAuthority();
        Throwable primaryError = null;

        // 1. Direct ContentResolver.call is preferred on modern Android as it manages IPC & process life cycle
        try {
            if (VERSION.SDK_INT >= Build.VERSION_CODES.Q && authority != null) {
                Bundle res = context.getContentResolver().call(authority, method, arg, extras);
                if (res != null) {
                    return evaluateBundle(authority, method, res, null);
                }
            }
            if (VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
                Bundle res = context.getContentResolver().call(uri, method, arg, extras);
                if (res != null) {
                    return evaluateBundle(authority, method, res, null);
                }
            }
        } catch (Throwable t) {
            primaryError = t;
            VLog.w(TAG, "ContentResolver.call failed for authority=%s method=%s: %s",
                    authority, method, t.getMessage());
        }

        // 2. ContentProviderClient fallback with retries
        Throwable[] acquireErrorHolder = new Throwable[1];
        ContentProviderClient client = crazyAcquireContentProvider(context, uri, acquireErrorHolder);
        if (client == null) {
            Throwable combined = acquireErrorHolder[0] != null ? acquireErrorHolder[0] : primaryError;
            String reason = buildFailureReason(authority, method, combined,
                    "Unable to acquire ContentProviderClient for authority=" + authority);
            return new CallResult(null, combined, reason, combined == null);
        }
        Bundle res = null;
        Throwable clientCallError = null;
        try {
            if (VERSION.SDK_INT >= Build.VERSION_CODES.Q && authority != null) {
                res = client.call(authority, method, arg, extras);
            } else {
                res = client.call(method, arg, extras);
            }
        } catch (Throwable e) {
            clientCallError = e;
            VLog.w(TAG, "ContentProviderClient.call failed for authority=%s method=%s: %s",
                    authority, method, e.getMessage());
        } finally {
            releaseQuietly(client);
        }

        if (res != null) {
            return evaluateBundle(authority, method, res, null);
        }
        Throwable effectiveError = clientCallError != null ? clientCallError : primaryError;
        String reason = buildFailureReason(authority, method, effectiveError,
                "ProviderCall returned null Bundle for authority=" + authority + " method=" + method);
        return new CallResult(null, effectiveError, reason, effectiveError == null);
    }

    private static CallResult evaluateBundle(String authority, String method, Bundle res, Throwable error) {
        if (res.containsKey(Diagnostics.EXTRA_ERROR_CODE)) {
            String errCode = res.getString(Diagnostics.EXTRA_ERROR_CODE);
            String errMsg = res.getString(Diagnostics.EXTRA_ERROR_MESSAGE);
            String reason = "Provider authority=" + authority + " method=" + method
                    + " returned error [" + errCode + "]"
                    + (errMsg != null && !errMsg.isEmpty() ? ": " + errMsg : "");
            return new CallResult(res, error, reason, false);
        }
        return new CallResult(res, error, null, false);
    }

    private static String buildFailureReason(String authority, String method, Throwable error, String fallback) {
        if (error == null) {
            return fallback;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(fallback).append(" [").append(error.getClass().getSimpleName());
        if (error.getMessage() != null && !error.getMessage().isEmpty()) {
            sb.append(": ").append(error.getMessage());
        }
        sb.append(']');
        return sb.toString();
    }

    private static ContentProviderClient acquireContentProviderClient(Context context, Uri uri, Throwable[] errorOut) {
        if (context == null || uri == null) {
            return null;
        }
        try {
            if (VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                return context.getContentResolver().acquireUnstableContentProviderClient(uri);
            }
            return context.getContentResolver().acquireContentProviderClient(uri);
        } catch (Throwable t) {
            if (errorOut != null && errorOut.length > 0) {
                errorOut[0] = t;
            }
            return null;
        }
    }

    public static ContentProviderClient crazyAcquireContentProvider(Context context, Uri uri) {
        return crazyAcquireContentProvider(context, uri, null);
    }

    private static ContentProviderClient crazyAcquireContentProvider(Context context, Uri uri, Throwable[] errorOut) {
        ContentProviderClient client = acquireContentProviderClient(context, uri, errorOut);
        if (client == null && (errorOut == null || !(errorOut[0] instanceof SecurityException || errorOut[0] instanceof IllegalArgumentException))) {
            int retry = 0;
            while (retry < 20 && client == null) {
                SystemClock.sleep(150);
                retry++;
                client = acquireContentProviderClient(context, uri, errorOut);
                if (errorOut != null && (errorOut[0] instanceof SecurityException || errorOut[0] instanceof IllegalArgumentException)) {
                    break;
                }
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