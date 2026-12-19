package com.example.dolphinelite;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Notification-free JobScheduler service that handles MediaStore content triggers
 * and 15-minute fallback syncs even when the user disables notifications.
 */
public class SyncJobService extends JobService {
    private static final String TAG = "DolphineLite";
    private ExecutorService executor;

    @Override
    public boolean onStartJob(JobParameters params) {
        final int jobId = params.getJobId();
        final BotConfig config = new BotConfig(this);
        if (!config.isLiveEnabled()) {
            SyncScheduler.cancelAll(this);
            return false;
        }
        if (executor == null || executor.isShutdown()) {
            executor = Executors.newSingleThreadExecutor();
        }
        executor.execute(() -> {
            boolean needsRetry = false;
            try {
                Log.i(TAG, "JobService running (jobId=" + jobId + ")");
                long next = SyncEngine.runSync(getApplicationContext(), true, true);
                needsRetry = (next == SyncEngine.RETRY_DELAY_MS || next == SyncEngine.PENDING_RETRY_DELAY_MS);
            } finally {
                if (config.isLiveEnabled() && jobId == SyncScheduler.JOB_ID_CONTENT) {
                    // TriggerContentUri jobs are one-shot; re-arm immediately.
                    SyncScheduler.scheduleContentTrigger(getApplicationContext());
                }
                jobFinished(params, needsRetry);
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        return true;
    }

    @Override
    public void onDestroy() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        super.onDestroy();
    }
}
