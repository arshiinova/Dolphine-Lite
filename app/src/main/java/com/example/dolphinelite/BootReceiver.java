package com.example.dolphinelite;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Restarts JobScheduler backups and PhotoSyncService after reboot or app update
 * when Live mode was left enabled.
 */
public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "DolphineLite";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        BotConfig config = new BotConfig(context);
        if (config.isLiveEnabled() && !config.getToken().isEmpty()) {
            SyncScheduler.scheduleAll(context);
            try {
                Intent serviceIntent = new Intent(context, PhotoSyncService.class);
                context.startForegroundService(serviceIntent);
            } catch (Exception e) {
                Log.w(TAG, "Foreground restart skipped; JobScheduler active: " + e.getClass().getSimpleName());
            }
        }
    }
}
