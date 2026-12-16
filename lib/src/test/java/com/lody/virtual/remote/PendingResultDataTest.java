package com.lody.virtual.remote;

import android.content.BroadcastReceiver;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Constructor;

import mirror.RefBoolean;
import mirror.RefConstructor;
import mirror.RefInt;
import mirror.RefObject;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class PendingResultDataTest {

    private static BroadcastReceiver.PendingResult newFrameworkPendingResult(
            int resultCode,
            String resultData,
            Bundle extras,
            int type,
            boolean ordered,
            boolean sticky,
            IBinder token,
            int sendingUser,
            int flags) throws Exception {
        Constructor<BroadcastReceiver.PendingResult> ctor =
                BroadcastReceiver.PendingResult.class.getDeclaredConstructor(
                        int.class, String.class, Bundle.class, int.class,
                        boolean.class, boolean.class, IBinder.class, int.class, int.class);
        ctor.setAccessible(true);
        return ctor.newInstance(resultCode, resultData, extras, type, ordered, sticky, token, sendingUser, flags);
    }

    @Test
    public void nullMirrorRefFieldsDoNotCrashAndFallbackToPublicGetters() throws Exception {
        RefInt savedMncType = mirror.android.content.BroadcastReceiver.PendingResultMNC.mType;
        RefInt savedMncSendingUser = mirror.android.content.BroadcastReceiver.PendingResultMNC.mSendingUser;
        RefInt savedMncFlags = mirror.android.content.BroadcastReceiver.PendingResultMNC.mFlags;
        RefInt savedMncResultCode = mirror.android.content.BroadcastReceiver.PendingResultMNC.mResultCode;
        RefBoolean savedMncOrdered = mirror.android.content.BroadcastReceiver.PendingResultMNC.mOrderedHint;
        RefBoolean savedMncSticky = mirror.android.content.BroadcastReceiver.PendingResultMNC.mInitialStickyHint;
        RefBoolean savedMncAbort = mirror.android.content.BroadcastReceiver.PendingResultMNC.mAbortBroadcast;
        RefBoolean savedMncFinished = mirror.android.content.BroadcastReceiver.PendingResultMNC.mFinished;
        RefObject<String> savedMncData = mirror.android.content.BroadcastReceiver.PendingResultMNC.mResultData;
        RefObject<Bundle> savedMncExtras = mirror.android.content.BroadcastReceiver.PendingResultMNC.mResultExtras;
        RefObject<IBinder> savedMncToken = mirror.android.content.BroadcastReceiver.PendingResultMNC.mToken;

        try {
            // Reproduce exact Android 15 hidden-API failure where ctor is present but RefInt/Ref* are null.
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mType = null;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mSendingUser = null;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mFlags = null;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mResultCode = null;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mOrderedHint = null;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mInitialStickyHint = null;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mAbortBroadcast = null;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mFinished = null;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mResultData = null;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mResultExtras = null;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mToken = null;

            Bundle extras = new Bundle();
            extras.putString("k", "v");
            Binder token = new Binder();
            BroadcastReceiver.PendingResult result = newFrameworkPendingResult(
                    42, "ok", extras, 1, true, false, token, 0, 0x10);

            PendingResultData data = new PendingResultData(result, true, false);
            assertEquals(42, data.mResultCode);
            assertEquals("ok", data.mResultData);
            assertNotNull(data.mResultExtras);
            assertEquals("v", data.mResultExtras.getString("k"));
            assertTrue(data.mOrderedHint);
            assertFalse(data.mInitialStickyHint);
            assertNotNull(data.mToken);
        } finally {
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mType = savedMncType;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mSendingUser = savedMncSendingUser;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mFlags = savedMncFlags;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mResultCode = savedMncResultCode;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mOrderedHint = savedMncOrdered;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mInitialStickyHint = savedMncSticky;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mAbortBroadcast = savedMncAbort;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mFinished = savedMncFinished;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mResultData = savedMncData;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mResultExtras = savedMncExtras;
            mirror.android.content.BroadcastReceiver.PendingResultMNC.mToken = savedMncToken;
        }
    }

    @Test
    public void nullConstructorsFallbackToLocalPendingResultAndSurviveParcelRoundTrip() throws Exception {
        RefConstructor<BroadcastReceiver.PendingResult> savedMnc = mirror.android.content.BroadcastReceiver.PendingResultMNC.ctor;
        RefConstructor<BroadcastReceiver.PendingResult> savedU = mirror.android.content.BroadcastReceiver.PendingResultU.ctor;
        RefConstructor<BroadcastReceiver.PendingResult> savedJbmr1 = mirror.android.content.BroadcastReceiver.PendingResultJBMR1.ctor;
        RefConstructor<BroadcastReceiver.PendingResult> savedBase = mirror.android.content.BroadcastReceiver.PendingResult.ctor;

        try {
            BroadcastReceiver.PendingResult result = newFrameworkPendingResult(
                    0, null, null, 0, true, false, new Binder(), 0, 0);
            PendingResultData local = new PendingResultData(result, true, false);

            mirror.android.content.BroadcastReceiver.PendingResultMNC.ctor = null;
            mirror.android.content.BroadcastReceiver.PendingResultU.ctor = null;
            mirror.android.content.BroadcastReceiver.PendingResultJBMR1.ctor = null;
            mirror.android.content.BroadcastReceiver.PendingResult.ctor = null;

            // Local copy falls back to mLocalPendingResult cleanly.
            assertSame(result, local.build());

            // Parcelled remote copy has no local reference and no ctors -> returns null safely, never crashes.
            Parcel parcel = Parcel.obtain();
            local.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            PendingResultData unparcelled = PendingResultData.CREATOR.createFromParcel(parcel);
            parcel.recycle();

            assertNull(unparcelled.build());
            assertFalse(unparcelled.finish());

            unparcelled.mResultCode = 77;
            unparcelled.mResultData = "remote";
            unparcelled.mAbortBroadcast = true;
            assertTrue(local.finishWithRemoteState(unparcelled));
            assertEquals(77, result.getResultCode());
            assertEquals("remote", result.getResultData());
            assertTrue(result.getAbortBroadcast());
        } finally {
            mirror.android.content.BroadcastReceiver.PendingResultMNC.ctor = savedMnc;
            mirror.android.content.BroadcastReceiver.PendingResultU.ctor = savedU;
            mirror.android.content.BroadcastReceiver.PendingResultJBMR1.ctor = savedJbmr1;
            mirror.android.content.BroadcastReceiver.PendingResult.ctor = savedBase;
        }
    }

    @Test
    public void nullPendingResultInputProducesSafeDefaultData() {
        PendingResultData empty = new PendingResultData(null, true, false);
        assertTrue(empty.mOrderedHint);
        assertFalse(empty.mInitialStickyHint);
        assertNull(empty.mToken);
    }
}
