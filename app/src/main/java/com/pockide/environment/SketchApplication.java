package com.pockide.environment;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Shows the stack trace in DebugActivity instead of closing silently when the app crashes. */
public class SketchApplication extends Application {

	private static Context mApplicationContext;

	public static Context getContext() {
		return mApplicationContext;
	}

	@Override
	public void onCreate() {
		super.onCreate();
		mApplicationContext = getApplicationContext();

		final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
		Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
			@Override
			public void uncaughtException(Thread thread, Throwable ex) {
				try {
					Intent intent = new Intent(getApplicationContext(), DebugActivity.class);
					intent.putExtra("error", Log.getStackTraceString(ex));
					intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
					startActivity(intent);
				} catch (Throwable ignored) {
					if (previous != null) previous.uncaughtException(thread, ex);
					return;
				}
				android.os.Process.killProcess(android.os.Process.myPid());
				System.exit(2);
			}
		});
	}
}
