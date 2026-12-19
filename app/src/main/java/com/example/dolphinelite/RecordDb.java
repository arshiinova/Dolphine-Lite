package com.example.dolphinelite;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * Offline-safe SQLite queue (record.db) with WAL mode enabled.
 * Single table `records`: media_id (safe unique key), file_name, send ('yes' / 'no').
 */
final class RecordDb extends SQLiteOpenHelper {
    private static final String TAG = "DolphineLite";
    static final String DB_NAME = "record.db";
    private static final int DB_VERSION = 1;

    private static final String TABLE_RECORDS = "records";
    private static final String COL_MEDIA_ID = "media_id";
    private static final String COL_FILE_NAME = "file_name";
    private static final String COL_SEND = "send";

    private static final String SEND_NO = "no";
    private static final String SEND_YES = "yes";

    private static volatile RecordDb instance;

    static RecordDb getInstance(Context context) {
        if (instance == null) {
            synchronized (RecordDb.class) {
                if (instance == null) {
                    instance = new RecordDb(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private RecordDb(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        try {
            db.enableWriteAheadLogging();
        } catch (Exception e) {
            Log.w(TAG, "WAL enable skipped: " + e.getClass().getSimpleName());
        }
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_RECORDS + " ("
                + COL_MEDIA_ID + " INTEGER PRIMARY KEY, "
                + COL_FILE_NAME + " TEXT NOT NULL, "
                + COL_SEND + " TEXT NOT NULL DEFAULT '" + SEND_NO + "'"
                + ")");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // No schema migrations yet.
    }

    /**
     * Inserts a newly discovered photo with send='no' if media_id is not already recorded.
     */
    synchronized boolean enqueueIfNew(long mediaId, String fileName) {
        if (mediaId <= 0L) {
            return false;
        }
        String safeName = (fileName == null || fileName.trim().isEmpty())
                ? ("image_" + mediaId + ".jpg")
                : fileName.trim();
        try {
            SQLiteDatabase db = getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put(COL_MEDIA_ID, mediaId);
            cv.put(COL_FILE_NAME, safeName);
            cv.put(COL_SEND, SEND_NO);
            long rowId = db.insertWithOnConflict(TABLE_RECORDS, null, cv, SQLiteDatabase.CONFLICT_IGNORE);
            return rowId != -1L;
        } catch (Exception e) {
            Log.w(TAG, "DB enqueue failed: " + e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Returns all pending records (send='no') oldest-first by media_id.
     */
    synchronized List<RecordEntry> getPending() {
        List<RecordEntry> out = new ArrayList<>();
        try {
            SQLiteDatabase db = getReadableDatabase();
            try (Cursor cursor = db.query(
                    TABLE_RECORDS,
                    new String[]{COL_MEDIA_ID, COL_FILE_NAME},
                    COL_SEND + " = ?",
                    new String[]{SEND_NO},
                    null,
                    null,
                    COL_MEDIA_ID + " ASC"
            )) {
                while (cursor.moveToNext()) {
                    out.add(new RecordEntry(cursor.getLong(0), cursor.getString(1)));
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "DB query pending failed: " + e.getClass().getSimpleName());
        }
        return out;
    }

    /**
     * Marks a record as sent ('yes') after HTTP 200 delivery.
     */
    synchronized void markSent(long mediaId) {
        try {
            SQLiteDatabase db = getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put(COL_SEND, SEND_YES);
            db.update(TABLE_RECORDS, cv, COL_MEDIA_ID + " = ?", new String[]{String.valueOf(mediaId)});
        } catch (Exception e) {
            Log.w(TAG, "DB markSent failed: " + e.getClass().getSimpleName());
        }
    }

    /**
     * Removes a stale record whose photo was deleted from the device before uploading.
     */
    synchronized void deleteRecord(long mediaId) {
        try {
            SQLiteDatabase db = getWritableDatabase();
            db.delete(TABLE_RECORDS, COL_MEDIA_ID + " = ?", new String[]{String.valueOf(mediaId)});
        } catch (Exception e) {
            Log.w(TAG, "DB delete failed: " + e.getClass().getSimpleName());
        }
    }

    static final class RecordEntry {
        final long mediaId;
        final String fileName;

        RecordEntry(long mediaId, String fileName) {
            this.mediaId = mediaId;
            this.fileName = fileName;
        }
    }
}
