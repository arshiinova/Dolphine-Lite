package com.example.dolphinelite;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Minimal SharedPreferences wrapper for Dolphine Lite configuration and deduplication state.
 */
final class BotConfig {
    private static final String PREFS_NAME = "dolphine_lite_prefs";
    private static final String KEY_TOKEN = "bot_token";
    private static final String KEY_CHAT_ID = "chat_id";
    private static final String KEY_LIVE_ENABLED = "is_live_enabled";
    private static final String KEY_BASELINE_ID = "baseline_photo_id";
    private static final String KEY_SENT_IDS = "sent_photo_ids";
    private static final String KEY_UPDATE_OFFSET = "tg_update_offset";
    private static final String KEY_KEYBOARD_SENT = "tg_keyboard_sent";
    private static final int MAX_TRACKED_IDS = 200;

    private final SharedPreferences prefs;

    BotConfig(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    synchronized String getToken() {
        String token = prefs.getString(KEY_TOKEN, "");
        return token == null ? "" : token.trim();
    }

    /**
     * Saves a new bot token and clears the previously locked chat_id so the
     * first /start message on the new bot becomes the locked destination.
     */
    synchronized void setToken(String token) {
        String cleaned = token == null ? "" : token.trim();
        prefs.edit()
                .putString(KEY_TOKEN, cleaned)
                .remove(KEY_CHAT_ID)
                .remove(KEY_UPDATE_OFFSET)
                .remove(KEY_KEYBOARD_SENT)
                .apply();
    }

    synchronized String getChatId() {
        String id = prefs.getString(KEY_CHAT_ID, "");
        return id == null ? "" : id.trim();
    }

    /**
     * One-time lock: stores chat_id only if none is currently locked for the active token.
     */
    synchronized boolean lockChatIdIfEmpty(String chatId) {
        if (chatId == null || chatId.trim().isEmpty()) {
            return false;
        }
        if (!getChatId().isEmpty()) {
            return false;
        }
        prefs.edit().putString(KEY_CHAT_ID, chatId.trim()).apply();
        return true;
    }

    synchronized boolean isLiveEnabled() {
        return prefs.getBoolean(KEY_LIVE_ENABLED, false);
    }

    synchronized void setLiveEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_LIVE_ENABLED, enabled).apply();
    }

    synchronized long getUpdateOffset() {
        return prefs.getLong(KEY_UPDATE_OFFSET, 0L);
    }

    synchronized void setUpdateOffset(long offset) {
        prefs.edit().putLong(KEY_UPDATE_OFFSET, offset).apply();
    }

    synchronized boolean isKeyboardSent() {
        return prefs.getBoolean(KEY_KEYBOARD_SENT, false);
    }

    synchronized void setKeyboardSent(boolean sent) {
        prefs.edit().putBoolean(KEY_KEYBOARD_SENT, sent).apply();
    }

    synchronized long getBaselineId() {
        return prefs.getLong(KEY_BASELINE_ID, -1L);
    }

    synchronized void setBaselineId(long id) {
        prefs.edit().putLong(KEY_BASELINE_ID, id).apply();
    }

    synchronized boolean hasSentId(long id) {
        return loadSentIds().contains(id);
    }

    synchronized void markSentId(long id) {
        Set<Long> ids = loadSentIds();
        ids.add(id);

        long baseline = getBaselineId();
        if (ids.size() > MAX_TRACKED_IDS) {
            List<Long> sorted = new ArrayList<>(ids);
            Collections.sort(sorted);
            int dropCount = sorted.size() - MAX_TRACKED_IDS;
            for (int i = 0; i < dropCount; i++) {
                long dropped = sorted.get(i);
                if (dropped > baseline) {
                    baseline = dropped;
                }
                ids.remove(dropped);
            }
        }

        StringBuilder sb = new StringBuilder();
        for (Long entry : ids) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(entry);
        }

        prefs.edit()
                .putLong(KEY_BASELINE_ID, baseline)
                .putString(KEY_SENT_IDS, sb.toString())
                .apply();
    }

    private Set<Long> loadSentIds() {
        Set<Long> result = new LinkedHashSet<>();
        String raw = prefs.getString(KEY_SENT_IDS, "");
        if (raw == null || raw.isEmpty()) {
            return result;
        }
        String[] parts = raw.split(",");
        for (String part : parts) {
            try {
                result.add(Long.parseLong(part.trim()));
            } catch (NumberFormatException ignored) {
                // Ignore malformed entries.
            }
        }
        return result;
    }
}
