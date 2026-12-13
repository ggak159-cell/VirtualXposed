package com.lody.virtual.client.stub;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;


/**
 * @author Lody
 *
 */
public class DaemonService extends Service {

    private static final int NOTIFY_ID = 1001;

	public static void startup(Context context) {
		if (context == null || android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
			return;
		}
		try {
			context.startService(new Intent(context, DaemonService.class));
		} catch (Throwable ignored) {
		}
	}

	@Override
	public void onDestroy() {
		super.onDestroy();
		startup(this);
	}

	@Override
	public IBinder onBind(Intent intent) {
		return null;
	}

	@Override
	public void onCreate() {
		super.onCreate();
		if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
			stopSelf();
			return;
		}
		try {
			startService(new Intent(this, InnerService.class));
			startForeground(NOTIFY_ID, new Notification());
		} catch (Throwable ignored) {
			stopSelf();
		}
	}

	@Override
	public int onStartCommand(Intent intent, int flags, int startId) {
		if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
			stopSelf();
			return START_NOT_STICKY;
		}
		return START_STICKY;
	}

	public static final class InnerService extends Service {

		@Override
		public int onStartCommand(Intent intent, int flags, int startId) {
			if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) {
				try {
					startForeground(NOTIFY_ID, new Notification());
					stopForeground(true);
				} catch (Throwable ignored) {
				}
			}
			stopSelf();
			return super.onStartCommand(intent, flags, startId);
		}

		@Override
		public IBinder onBind(Intent intent) {
			return null;
		}
	}


}
