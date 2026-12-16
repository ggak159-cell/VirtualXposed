package com.lody.virtual.remote;

import android.content.BroadcastReceiver;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;

import com.lody.virtual.helper.utils.VLog;

import mirror.RefBoolean;
import mirror.RefInt;
import mirror.RefObject;

/**
 * @author Lody
 */

public class PendingResultData implements Parcelable {
    private static final String TAG = "PendingResultData";

    public static final Creator<PendingResultData> CREATOR = new Creator<PendingResultData>() {
        @Override
        public PendingResultData createFromParcel(Parcel source) {
            return new PendingResultData(source);
        }

        @Override
        public PendingResultData[] newArray(int size) {
            return new PendingResultData[size];
        }
    };

    public int mType;
    public boolean mOrderedHint;
    public boolean mInitialStickyHint;
    public IBinder mToken;
    public int mSendingUser;
    public int mFlags;
    public int mResultCode;
    public String mResultData;
    public Bundle mResultExtras;
    public boolean mAbortBroadcast;
    public boolean mFinished;

    private final transient BroadcastReceiver.PendingResult mLocalPendingResult;

    public PendingResultData(BroadcastReceiver.PendingResult result) {
        this(result, false, false);
    }

    public PendingResultData(BroadcastReceiver.PendingResult result, boolean orderedFallback,
                             boolean initialStickyFallback) {
        this.mLocalPendingResult = result;
        if (result == null) {
            this.mOrderedHint = orderedFallback;
            this.mInitialStickyHint = initialStickyFallback;
            return;
        }
        mType = readInt(result, 0,
                mirror.android.content.BroadcastReceiver.PendingResultMNC.mType,
                mirror.android.content.BroadcastReceiver.PendingResultJBMR1.mType,
                mirror.android.content.BroadcastReceiver.PendingResult.mType);
        mOrderedHint = readBoolean(result, orderedFallback,
                mirror.android.content.BroadcastReceiver.PendingResultMNC.mOrderedHint,
                mirror.android.content.BroadcastReceiver.PendingResultJBMR1.mOrderedHint,
                mirror.android.content.BroadcastReceiver.PendingResult.mOrderedHint);
        mInitialStickyHint = readBoolean(result, initialStickyFallback,
                mirror.android.content.BroadcastReceiver.PendingResultMNC.mInitialStickyHint,
                mirror.android.content.BroadcastReceiver.PendingResultJBMR1.mInitialStickyHint,
                mirror.android.content.BroadcastReceiver.PendingResult.mInitialStickyHint);
        mToken = readObject(result, null,
                mirror.android.content.BroadcastReceiver.PendingResultMNC.mToken,
                mirror.android.content.BroadcastReceiver.PendingResultJBMR1.mToken,
                mirror.android.content.BroadcastReceiver.PendingResult.mToken);
        mSendingUser = readInt(result, readSendingUserIdFallback(result),
                mirror.android.content.BroadcastReceiver.PendingResultMNC.mSendingUser,
                mirror.android.content.BroadcastReceiver.PendingResultJBMR1.mSendingUser);
        mFlags = readInt(result, 0,
                mirror.android.content.BroadcastReceiver.PendingResultMNC.mFlags);
        mResultCode = readInt(result, safeGetResultCode(result),
                mirror.android.content.BroadcastReceiver.PendingResultMNC.mResultCode,
                mirror.android.content.BroadcastReceiver.PendingResultJBMR1.mResultCode,
                mirror.android.content.BroadcastReceiver.PendingResult.mResultCode);
        mResultData = readObject(result, safeGetResultData(result),
                mirror.android.content.BroadcastReceiver.PendingResultMNC.mResultData,
                mirror.android.content.BroadcastReceiver.PendingResultJBMR1.mResultData,
                mirror.android.content.BroadcastReceiver.PendingResult.mResultData);
        mResultExtras = readObject(result, safeGetResultExtras(result),
                mirror.android.content.BroadcastReceiver.PendingResultMNC.mResultExtras,
                mirror.android.content.BroadcastReceiver.PendingResultJBMR1.mResultExtras,
                mirror.android.content.BroadcastReceiver.PendingResult.mResultExtras);
        mAbortBroadcast = readBoolean(result, safeGetAbortBroadcast(result),
                mirror.android.content.BroadcastReceiver.PendingResultMNC.mAbortBroadcast,
                mirror.android.content.BroadcastReceiver.PendingResultJBMR1.mAbortBroadcast,
                mirror.android.content.BroadcastReceiver.PendingResult.mAbortBroadcast);
        mFinished = readBoolean(result, false,
                mirror.android.content.BroadcastReceiver.PendingResultMNC.mFinished,
                mirror.android.content.BroadcastReceiver.PendingResultJBMR1.mFinished,
                mirror.android.content.BroadcastReceiver.PendingResult.mFinished);
    }

    protected PendingResultData(Parcel in) {
        this.mLocalPendingResult = null;
        this.mType = in.readInt();
        this.mOrderedHint = in.readByte() != 0;
        this.mInitialStickyHint = in.readByte() != 0;
        this.mToken = in.readStrongBinder();
        this.mSendingUser = in.readInt();
        this.mFlags = in.readInt();
        this.mResultCode = in.readInt();
        this.mResultData = in.readString();
        this.mResultExtras = in.readBundle(PendingResultData.class.getClassLoader());
        this.mAbortBroadcast = in.readByte() != 0;
        this.mFinished = in.readByte() != 0;
    }

    public BroadcastReceiver.PendingResult build() {
        if (mirror.android.content.BroadcastReceiver.PendingResultMNC.ctor != null) {
            BroadcastReceiver.PendingResult built =
                    mirror.android.content.BroadcastReceiver.PendingResultMNC.ctor.newInstance(
                            mResultCode, mResultData, mResultExtras, mType, mOrderedHint,
                            mInitialStickyHint, mToken, mSendingUser, mFlags);
            if (built != null) {
                return built;
            }
        }
        if (mirror.android.content.BroadcastReceiver.PendingResultU.ctor != null) {
            BroadcastReceiver.PendingResult built =
                    mirror.android.content.BroadcastReceiver.PendingResultU.ctor.newInstance(
                            mResultCode, mResultData, mResultExtras, mType, mOrderedHint,
                            mInitialStickyHint, false, mToken, mSendingUser, mFlags, -1, null);
            if (built != null) {
                return built;
            }
        }
        if (mirror.android.content.BroadcastReceiver.PendingResultJBMR1.ctor != null) {
            BroadcastReceiver.PendingResult built =
                    mirror.android.content.BroadcastReceiver.PendingResultJBMR1.ctor.newInstance(
                            mResultCode, mResultData, mResultExtras, mType, mOrderedHint,
                            mInitialStickyHint, mToken, mSendingUser);
            if (built != null) {
                return built;
            }
        }
        if (mirror.android.content.BroadcastReceiver.PendingResult.ctor != null) {
            BroadcastReceiver.PendingResult built =
                    mirror.android.content.BroadcastReceiver.PendingResult.ctor.newInstance(
                            mResultCode, mResultData, mResultExtras, mType, mOrderedHint,
                            mInitialStickyHint, mToken);
            if (built != null) {
                return built;
            }
        }
        return mLocalPendingResult;
    }

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(this.mType);
        dest.writeByte(this.mOrderedHint ? (byte) 1 : (byte) 0);
        dest.writeByte(this.mInitialStickyHint ? (byte) 1 : (byte) 0);
        dest.writeStrongBinder(this.mToken);
        dest.writeInt(this.mSendingUser);
        dest.writeInt(this.mFlags);
        dest.writeInt(this.mResultCode);
        dest.writeString(this.mResultData);
        dest.writeBundle(this.mResultExtras);
        dest.writeByte(this.mAbortBroadcast ? (byte) 1 : (byte) 0);
        dest.writeByte(this.mFinished ? (byte) 1 : (byte) 0);
    }

    public boolean finish() {
        try {
            BroadcastReceiver.PendingResult target = mLocalPendingResult != null
                    ? mLocalPendingResult
                    : build();
            if (target != null) {
                target.finish();
                return true;
            }
        } catch (Throwable e) {
            VLog.w(TAG, "PendingResult.finish() failed: %s", e.getMessage());
        }
        return false;
    }

    public boolean finishWithRemoteState(PendingResultData remoteState) {
        if (mLocalPendingResult != null) {
            try {
                if (remoteState != null) {
                    if (mOrderedHint) {
                        mLocalPendingResult.setResult(remoteState.mResultCode, remoteState.mResultData, remoteState.mResultExtras);
                    }
                    if (remoteState.mAbortBroadcast) {
                        mLocalPendingResult.abortBroadcast();
                    }
                }
                mLocalPendingResult.finish();
                return true;
            } catch (Throwable e) {
                VLog.w(TAG, "finishWithRemoteState() failed: %s", e.getMessage());
            }
        }
        return remoteState != null && remoteState.finish();
    }

    private static int readInt(BroadcastReceiver.PendingResult result, int fallback, RefInt... fields) {
        if (result == null || fields == null) {
            return fallback;
        }
        for (RefInt ref : fields) {
            if (ref != null) {
                return ref.get(result);
            }
        }
        return fallback;
    }

    private static boolean readBoolean(BroadcastReceiver.PendingResult result, boolean fallback, RefBoolean... fields) {
        if (result == null || fields == null) {
            return fallback;
        }
        for (RefBoolean ref : fields) {
            if (ref != null) {
                return ref.get(result);
            }
        }
        return fallback;
    }

    @SafeVarargs
    private static <T> T readObject(BroadcastReceiver.PendingResult result, T fallback, RefObject<T>... fields) {
        if (result == null || fields == null) {
            return fallback;
        }
        for (RefObject<T> ref : fields) {
            if (ref != null) {
                return ref.get(result);
            }
        }
        return fallback;
    }

    private static int safeGetResultCode(BroadcastReceiver.PendingResult result) {
        try {
            return result.getResultCode();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static String safeGetResultData(BroadcastReceiver.PendingResult result) {
        try {
            return result.getResultData();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bundle safeGetResultExtras(BroadcastReceiver.PendingResult result) {
        try {
            return result.getResultExtras(false);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean safeGetAbortBroadcast(BroadcastReceiver.PendingResult result) {
        try {
            return result.getAbortBroadcast();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int readSendingUserIdFallback(BroadcastReceiver.PendingResult result) {
        try {
            return (Integer) BroadcastReceiver.PendingResult.class
                    .getMethod("getSendingUserId")
                    .invoke(result);
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
