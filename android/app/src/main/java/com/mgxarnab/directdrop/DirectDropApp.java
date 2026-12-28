package com.mgxarnab.directdrop;

import android.app.Application;
import android.util.Log;

public final class DirectDropApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            if (BuildConfig.DEBUG) {
                Log.e("DirectDrop", "Uncaught exception on " + thread.getName(), throwable);
            }
            if (previous != null) previous.uncaughtException(thread, throwable);
        });
    }
}
