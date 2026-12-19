package com.example.dolphinelite;

import android.app.Application;
import android.util.Log;

/**
 * Installs a lightweight global uncaught-exception guard so unexpected errors are logged cleanly
 * without leaking any credentials.
 */
public class DolphineApp extends Application {
    private static final String TAG = "DolphineLite";

    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            String errType = throwable != null ? throwable.getClass().getSimpleName() : "Unknown";
            Log.e(TAG, "Uncaught exception on " + thread.getName() + ": " + errType);
            if (previous != null) {
                previous.uncaughtException(thread, throwable);
            }
        });
    }
}
