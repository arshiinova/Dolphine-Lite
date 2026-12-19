package com.example.dolphinelite;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shared sync engine used by both PhotoSyncService (foreground) and SyncJobService (notification-free).
 * Serializes access with an AtomicBoolean so both never upload the same photo simultaneously.
 */
final class SyncEngine {
    private static final String TAG = "DolphineLite";
    static final long POLL_START_DELAY_MS = 5000L;
    static final long STATUS_POLL_INTERVAL_MS = 6000L;
    static final long RETRY_DELAY_MS = 10000L;
    static final long PENDING_RETRY_DELAY_MS = 3000L;
    private static final long UPLOAD_GAP_MS = 400L;

    private static final AtomicBoolean CYCLE_RUNNING = new AtomicBoolean(false);

    private SyncEngine() {
    }

    /**
     * Runs one serialized sync cycle.
     * Returns positive delay (ms) if a follow-up retry/poll is suggested, or -1L if idle.
     */
    static long runSync(Context context, boolean scanMedia, boolean checkStatusCommands) {
        if (!CYCLE_RUNNING.compareAndSet(false, true)) {
            return PENDING_RETRY_DELAY_MS;
        }
        try {
            return runSyncInternal(context.getApplicationContext(), scanMedia, checkStatusCommands);
        } catch (Exception e) {
            Log.w(TAG, "Sync cycle error: " + e.getClass().getSimpleName());
            return RETRY_DELAY_MS;
        } finally {
            CYCLE_RUNNING.set(false);
        }
    }

    private static long runSyncInternal(Context context, boolean scanMedia, boolean checkStatusCommands) {
        BotConfig config = new BotConfig(context);
        RecordDb recordDb = RecordDb.getInstance(context);

        if (!config.isLiveEnabled()) {
            return -1L;
        }
        if (!hasMediaPermission(context)) {
            Log.w(TAG, "Missing media permission");
            return -1L;
        }

        if (config.getBaselineId() < 0L) {
            long currentMax = queryCurrentMaxPhotoId(context);
            config.setBaselineId(currentMax);
            Log.i(TAG, "MediaStore baseline set to " + currentMax);
        }

        boolean sawPendingWrite = false;

        // Always enqueue newly arrived photos into record.db — even when offline.
        if (scanMedia) {
            List<PhotoItem> newItems = queryNewPhotos(context, config.getBaselineId());
            for (PhotoItem item : newItems) {
                if (config.hasSentId(item.id)) {
                    continue;
                }
                if (item.isPending || item.size <= 0L) {
                    sawPendingWrite = true;
                    continue;
                }
                if (isTelegramCachePath(item.path)) {
                    config.markSentId(item.id);
                    continue;
                }
                boolean added = recordDb.enqueueIfNew(item.id, item.displayName);
                if (added) {
                    Log.i(TAG, "Queued in record.db: id=" + item.id + " send=no");
                }
            }
        }

        String token = config.getToken();
        if (token.isEmpty()) {
            Log.i(TAG, "Token empty; waiting");
            return sawPendingWrite ? PENDING_RETRY_DELAY_MS : -1L;
        }

        if (!isNetworkConnected(context)) {
            return sawPendingWrite ? PENDING_RETRY_DELAY_MS : -1L;
        }

        String chatId = config.getChatId();
        if (chatId.isEmpty()) {
            String foundChatId = BotUploader.findFirstStartChatId(token);
            if (foundChatId == null) {
                return POLL_START_DELAY_MS;
            }
            boolean lockedNow = config.lockChatIdIfEmpty(foundChatId);
            chatId = config.getChatId();
            if (lockedNow) {
                Log.i(TAG, "chat_id locked from first /start");
                if (BotUploader.sendText(token, chatId, "Dolphine Lite connected.")) {
                    config.setKeyboardSent(true);
                }
            }
        }

        if (chatId.isEmpty()) {
            return POLL_START_DELAY_MS;
        }

        if (!config.isKeyboardSent()) {
            if (BotUploader.sendText(token, chatId, "Live")) {
                config.setKeyboardSent(true);
                Log.i(TAG, "Status button keyboard sent");
            }
        }

        if (checkStatusCommands) {
            long currentOffset = config.getUpdateOffset();
            long nextOffset = BotUploader.pollStatusCommands(token, chatId, currentOffset);
            if (nextOffset != currentOffset) {
                config.setUpdateOffset(nextOffset);
            }
        }

        // Drain offline queue (records where send='no').
        List<RecordDb.RecordEntry> pendingQueue = recordDb.getPending();
        for (RecordDb.RecordEntry entry : pendingQueue) {
            if (!config.isLiveEnabled()) {
                return -1L;
            }
            PhotoItem item = queryPhotoById(context, entry.mediaId);
            if (item == null) {
                recordDb.deleteRecord(entry.mediaId);
                Log.i(TAG, "Removed deleted photo from record.db: id=" + entry.mediaId);
                continue;
            }
            if (item.isPending || item.size <= 0L) {
                sawPendingWrite = true;
                continue;
            }
            if (isTelegramCachePath(item.path)) {
                recordDb.markSent(entry.mediaId);
                config.markSentId(entry.mediaId);
                continue;
            }

            Uri uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, entry.mediaId);
            Log.i(TAG, "Uploading record.db id=" + entry.mediaId + " (" + item.size + " bytes)");
            boolean sent = BotUploader.sendPhoto(
                    token,
                    chatId,
                    context.getContentResolver(),
                    uri,
                    entry.fileName,
                    item.size
            );
            if (!sent) {
                return RETRY_DELAY_MS;
            }
            recordDb.markSent(entry.mediaId);
            config.markSentId(entry.mediaId);
            Log.i(TAG, "Updated record.db: id=" + entry.mediaId + " send=yes");

            try {
                Thread.sleep(UPLOAD_GAP_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return -1L;
            }
        }

        return sawPendingWrite ? PENDING_RETRY_DELAY_MS : STATUS_POLL_INTERVAL_MS;
    }

    private static boolean isTelegramCachePath(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        String lower = path.toLowerCase(Locale.US);
        return lower.contains("/telegram/telegram images/")
                || lower.contains("/telegram images/")
                || lower.contains("/pictures/telegram/");
    }

    private static long queryCurrentMaxPhotoId(Context context) {
        String[] projection = new String[]{MediaStore.Images.Media._ID};
        try (Cursor cursor = context.getContentResolver().query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                MediaStore.Images.Media._ID + " DESC"
        )) {
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getLong(0);
            }
        } catch (Exception ignored) {
            // Fall through to 0.
        }
        return 0L;
    }

    @SuppressWarnings("deprecation")
    private static PhotoItem queryPhotoById(Context context, long id) {
        boolean hasPendingCol = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
        String[] projection = hasPendingCol
                ? new String[]{
                        MediaStore.Images.Media._ID,
                        MediaStore.Images.Media.DISPLAY_NAME,
                        MediaStore.Images.Media.SIZE,
                        MediaStore.Images.Media.DATA,
                        MediaStore.Images.Media.IS_PENDING
                }
                : new String[]{
                        MediaStore.Images.Media._ID,
                        MediaStore.Images.Media.DISPLAY_NAME,
                        MediaStore.Images.Media.SIZE,
                        MediaStore.Images.Media.DATA
                };

        Uri uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
        try (Cursor cursor = context.getContentResolver().query(uri, projection, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(1);
                long size = cursor.getLong(2);
                String path = cursor.getString(3);
                boolean pending = hasPendingCol && cursor.getInt(4) != 0;
                return new PhotoItem(id, name, size, path, pending);
            }
        } catch (Exception ignored) {
            // Return null if missing/unreadable.
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static List<PhotoItem> queryNewPhotos(Context context, long baselineId) {
        List<PhotoItem> items = new ArrayList<>();
        boolean hasPendingCol = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
        String[] projection = hasPendingCol
                ? new String[]{
                        MediaStore.Images.Media._ID,
                        MediaStore.Images.Media.DISPLAY_NAME,
                        MediaStore.Images.Media.SIZE,
                        MediaStore.Images.Media.DATA,
                        MediaStore.Images.Media.IS_PENDING
                }
                : new String[]{
                        MediaStore.Images.Media._ID,
                        MediaStore.Images.Media.DISPLAY_NAME,
                        MediaStore.Images.Media.SIZE,
                        MediaStore.Images.Media.DATA
                };

        String selection = MediaStore.Images.Media._ID + " > ?";
        String[] selectionArgs = new String[]{String.valueOf(baselineId)};
        String sortOrder = MediaStore.Images.Media._ID + " ASC";

        try (Cursor cursor = context.getContentResolver().query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
        )) {
            if (cursor == null) {
                return items;
            }
            while (cursor.moveToNext()) {
                long id = cursor.getLong(0);
                String name = cursor.getString(1);
                long size = cursor.getLong(2);
                String path = cursor.getString(3);
                boolean pending = hasPendingCol && cursor.getInt(4) != 0;
                items.add(new PhotoItem(id, name, size, path, pending));
            }
        } catch (Exception ignored) {
            // Return whatever was collected.
        }
        return items;
    }

    static boolean hasMediaPermission(Context context) {
        String perm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        return context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean isNetworkConnected(Context context) {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return false;
        }
        Network active = cm.getActiveNetwork();
        if (active == null) {
            return false;
        }
        NetworkCapabilities caps = cm.getNetworkCapabilities(active);
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    private static final class PhotoItem {
        final long id;
        final String displayName;
        final long size;
        final String path;
        final boolean isPending;

        PhotoItem(long id, String displayName, long size, String path, boolean isPending) {
            this.id = id;
            this.displayName = displayName;
            this.size = size;
            this.path = path;
            this.isPending = isPending;
        }
    }
}
