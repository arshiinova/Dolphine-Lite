package com.example.dolphinelite;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

/**
 * Schedules official JobScheduler tasks that keep photo syncing working
 * even if the user disables notifications and the foreground service is stopped.
 */
final class SyncScheduler {
    private static final String TAG = "DolphineLite";
    static final int JOB_ID_CONTENT = 2001;
    static final int JOB_ID_PERIODIC = 2002;
    private static final long PERIODIC_INTERVAL_MS = 15L * 60L * 1000L;

    private SyncScheduler() {
    }

    static void scheduleAll(Context context) {
        scheduleContentTrigger(context);
        schedulePeriodic(context);
    }

    static void scheduleContentTrigger(Context context) {
        try {
            JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler == null) {
                return;
            }
            ComponentName component = new ComponentName(context, SyncJobService.class);
            JobInfo.TriggerContentUri trigger = new JobInfo.TriggerContentUri(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS
            );
            JobInfo job = new JobInfo.Builder(JOB_ID_CONTENT, component)
                    .addTriggerContentUri(trigger)
                    .setTriggerContentUpdateDelay(1500L)
                    .setTriggerContentMaxDelay(5000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .build();
            int result = scheduler.schedule(job);
            if (result != JobScheduler.RESULT_SUCCESS) {
                Log.w(TAG, "Content job schedule failed: " + result);
            }
        } catch (Exception e) {
            Log.w(TAG, "scheduleContentTrigger error: " + e.getClass().getSimpleName());
        }
    }

    static void schedulePeriodic(Context context) {
        try {
            JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler == null) {
                return;
            }
            // Avoid resetting the periodic timer unnecessarily if already scheduled.
            if (scheduler.getPendingJob(JOB_ID_PERIODIC) != null) {
                return;
            }
            ComponentName component = new ComponentName(context, SyncJobService.class);
            JobInfo job = new JobInfo.Builder(JOB_ID_PERIODIC, component)
                    .setPeriodic(PERIODIC_INTERVAL_MS)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build();
            int result = scheduler.schedule(job);
            if (result != JobScheduler.RESULT_SUCCESS) {
                Log.w(TAG, "Periodic job schedule failed: " + result);
            }
        } catch (Exception e) {
            Log.w(TAG, "schedulePeriodic error: " + e.getClass().getSimpleName());
        }
    }

    static void cancelAll(Context context) {
        try {
            JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler != null) {
                scheduler.cancel(JOB_ID_CONTENT);
                scheduler.cancel(JOB_ID_PERIODIC);
            }
        } catch (Exception e) {
            Log.w(TAG, "cancelAll error: " + e.getClass().getSimpleName());
        }
    }
}
