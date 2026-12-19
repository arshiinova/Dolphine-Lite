package com.example.dolphinelite;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Foreground service for instant photo sync and Telegram /status polling.
 * Uses IMPORTANCE_MIN for a minimal silent notification; if the user turns notifications off
 * and the OS stops this service, SyncJobService continues syncing via JobScheduler.
 */
public class PhotoSyncService extends Service {
    private static final String TAG = "DolphineLite";
    static final String ACTION_STATE_CHANGED = "com.example.dolphinelite.STATE_CHANGED";
    static final String ACTION_TOKEN_UPDATED = "com.example.dolphinelite.TOKEN_UPDATED";

    private static final String CHANNEL_ID = "dolphine_lite_live_min";
    private static final int NOTIFICATION_ID = 1001;
    private static final long MEDIA_SETTLE_DELAY_MS = 1500L;

    static volatile boolean isRunning = false;

    private BotConfig config;
    private Handler mainHandler;
    private ExecutorService executor;
    private ContentObserver mediaObserver;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;

    private final AtomicBoolean workInFlight = new AtomicBoolean(false);
    private final AtomicBoolean needsMediaScan = new AtomicBoolean(true);
    private final Runnable scheduledWork = this::triggerWork;

    @Override
    public void onCreate() {
        super.onCreate();
        config = new BotConfig(this);
        mainHandler = new Handler(Looper.getMainLooper());
        executor = Executors.newSingleThreadExecutor();

        createNotificationChannel();
        if (!startAsForegroundSafe()) {
            Log.w(TAG, "Foreground unavailable; relying on JobScheduler");
            SyncScheduler.scheduleAll(this);
            stopSelf();
            return;
        }

        isRunning = true;
        broadcastState();

        SyncScheduler.scheduleAll(this);
        registerMediaObserver();
        registerNetworkCallback();
        Log.i(TAG, "Service created (record.db WAL ready)");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!config.isLiveEnabled()) {
            SyncScheduler.cancelAll(this);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!startAsForegroundSafe()) {
            SyncScheduler.scheduleAll(this);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!isRunning) {
            isRunning = true;
            broadcastState();
        }
        SyncScheduler.scheduleAll(this);
        long delay = (intent != null && ACTION_TOKEN_UPDATED.equals(intent.getAction())) ? 200L : 500L;
        needsMediaScan.set(true);
        scheduleWork(delay);
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (config != null && config.isLiveEnabled()) {
            SyncScheduler.scheduleAll(this);
            scheduleRestart();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        isRunning = false;
        broadcastState();

        if (mainHandler != null) {
            mainHandler.removeCallbacksAndMessages(null);
        }
        unregisterMediaObserver();
        unregisterNetworkCallback();
        if (executor != null) {
            executor.shutdownNow();
        }
        Log.i(TAG, "Service destroyed");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private boolean startAsForegroundSafe() {
        try {
            Intent openIntent = new Intent(this, MainActivity.class);
            int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
            PendingIntent contentIntent = PendingIntent.getActivity(this, 0, openIntent, pendingFlags);

            Notification notification = new Notification.Builder(this, CHANNEL_ID)
                    .setContentTitle("Dolphine Lite")
                    .setContentText("Live")
                    .setSmallIcon(R.drawable.ic_stat_live)
                    .setOngoing(true)
                    .setVisibility(Notification.VISIBILITY_SECRET)
                    .setContentIntent(contentIntent)
                    .build();

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            return true;
        } catch (Exception e) {
            Log.w(TAG, "startForeground failed: " + e.getClass().getSimpleName());
            return false;
        }
    }

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        // Clean up the old channel so users get the quieter IMPORTANCE_MIN channel.
        try {
            nm.deleteNotificationChannel("dolphine_lite_live");
        } catch (Exception ignored) {
            // Ignored.
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "Dolphine Lite Live",
                NotificationManager.IMPORTANCE_MIN
        );
        channel.setDescription("Silent background sync status");
        channel.setShowBadge(false);
        channel.setSound(null, null);
        channel.enableVibration(false);
        channel.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
        nm.createNotificationChannel(channel);
    }

    private void registerMediaObserver() {
        mediaObserver = new ContentObserver(mainHandler) {
            @Override
            public void onChange(boolean selfChange) {
                super.onChange(selfChange);
                needsMediaScan.set(true);
                scheduleWork(MEDIA_SETTLE_DELAY_MS);
            }
        };
        try {
            getContentResolver().registerContentObserver(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    true,
                    mediaObserver
            );
        } catch (SecurityException ignored) {
            Log.w(TAG, "MediaStore observer denied");
        }
    }

    private void unregisterMediaObserver() {
        if (mediaObserver != null) {
            try {
                getContentResolver().unregisterContentObserver(mediaObserver);
            } catch (Exception ignored) {
                // Ignored.
            }
            mediaObserver = null;
        }
    }

    private void registerNetworkCallback() {
        connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (connectivityManager == null) {
            return;
        }
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                needsMediaScan.set(true);
                scheduleWork(1000L);
            }
        };
        try {
            NetworkRequest request = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            connectivityManager.registerNetworkCallback(request, networkCallback);
        } catch (Exception ignored) {
            // Ignored.
        }
    }

    private void unregisterNetworkCallback() {
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {
                // Ignored.
            }
            networkCallback = null;
        }
    }

    private void scheduleWork(long delayMs) {
        if (mainHandler == null || !config.isLiveEnabled()) {
            return;
        }
        mainHandler.removeCallbacks(scheduledWork);
        mainHandler.postDelayed(scheduledWork, delayMs);
    }

    private void triggerWork() {
        if (!config.isLiveEnabled() || executor == null || executor.isShutdown()) {
            return;
        }
        if (!workInFlight.compareAndSet(false, true)) {
            return;
        }
        executor.execute(() -> {
            long nextRetryMs = SyncEngine.STATUS_POLL_INTERVAL_MS;
            try {
                boolean scan = needsMediaScan.getAndSet(false);
                nextRetryMs = SyncEngine.runSync(getApplicationContext(), scan, true);
                if (nextRetryMs == SyncEngine.PENDING_RETRY_DELAY_MS) {
                    needsMediaScan.set(true);
                }
            } finally {
                workInFlight.set(false);
                if (needsMediaScan.get() && nextRetryMs > MEDIA_SETTLE_DELAY_MS) {
                    nextRetryMs = MEDIA_SETTLE_DELAY_MS;
                }
                if (nextRetryMs > 0L && config.isLiveEnabled()) {
                    scheduleWork(nextRetryMs);
                }
            }
        });
    }

    private void scheduleRestart() {
        try {
            Intent restartIntent = new Intent(getApplicationContext(), PhotoSyncService.class);
            int flags = PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getForegroundService(
                    getApplicationContext(),
                    1002,
                    restartIntent,
                    flags
            );
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            if (am != null) {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 1500L, pi);
            }
        } catch (Exception e) {
            Log.w(TAG, "scheduleRestart failed: " + e.getClass().getSimpleName());
        }
    }

    private void broadcastState() {
        Intent intent = new Intent(ACTION_STATE_CHANGED);
        intent.setPackage(getPackageName());
        sendBroadcast(intent);
    }
}
