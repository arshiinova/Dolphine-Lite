package com.example.dolphinelite;

import android.content.ContentResolver;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Lightweight Telegram Bot API client using only HttpURLConnection and org.json.
 * Never logs or exposes bot tokens in error messages.
 */
final class BotUploader {
    private static final String TAG = "DolphineLite";
    private static final String API_BASE = "https://api.telegram.org/bot";
    private static final String STATUS_KEYBOARD_JSON =
            "{\"keyboard\":[[{\"text\":\"Status\"}]],\"resize_keyboard\":true,\"is_persistent\":true}";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final long MAX_PHOTO_BYTES = 9_500_000L;
    private static final int MAX_DOCUMENT_BYTES = 48_000_000;
    private static final int BUFFER_SIZE = 8192;

    private BotUploader() {
    }

    /**
     * Finds the chat_id of the earliest /start message returned by Telegram getUpdates.
     * Returns null if no /start message is available or if the call fails.
     */
    static String findFirstStartChatId(String token) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            String encodedUpdates = URLEncoder.encode("[\"message\"]", "UTF-8");
            URL url = new URL(API_BASE + token + "/getUpdates?allowed_updates=" + encodedUpdates);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setUseCaches(false);

            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "getUpdates HTTP " + code);
                return null;
            }

            in = conn.getInputStream();
            String body = readStreamAsUtf8(in);
            JSONObject root = new JSONObject(body);
            if (!root.optBoolean("ok", false)) {
                return null;
            }

            JSONArray results = root.optJSONArray("result");
            if (results == null || results.length() == 0) {
                return null;
            }

            long earliestUpdateId = Long.MAX_VALUE;
            String firstChatId = null;

            for (int i = 0; i < results.length(); i++) {
                JSONObject update = results.optJSONObject(i);
                if (update == null) {
                    continue;
                }
                long updateId = update.optLong("update_id", Long.MAX_VALUE);
                JSONObject message = update.optJSONObject("message");
                if (message == null) {
                    continue;
                }
                String text = message.optString("text", "").trim();
                if (!isStartCommand(text)) {
                    continue;
                }
                JSONObject chat = message.optJSONObject("chat");
                if (chat == null || !chat.has("id")) {
                    continue;
                }
                if (updateId < earliestUpdateId) {
                    earliestUpdateId = updateId;
                    firstChatId = String.valueOf(chat.getLong("id"));
                }
            }

            if (firstChatId == null) {
                Log.i(TAG, "getUpdates ok, no /start yet (count=" + results.length() + ")");
            }
            return firstChatId;
        } catch (Exception e) {
            Log.w(TAG, "getUpdates failed: " + e.getClass().getSimpleName());
            return null;
        } finally {
            closeQuietly(in);
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * Checks Telegram updates after offset for /status from the locked chat_id.
     * Replies "Live" once per batch and returns the next offset to persist.
     */
    static long pollStatusCommands(String token, String lockedChatId, long offset) {
        if (token == null || token.isEmpty() || lockedChatId == null || lockedChatId.isEmpty()) {
            return offset;
        }
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            String encodedUpdates = URLEncoder.encode("[\"message\"]", "UTF-8");
            String query = API_BASE + token + "/getUpdates?timeout=0&allowed_updates=" + encodedUpdates;
            if (offset > 0L) {
                query += "&offset=" + offset;
            }
            URL url = new URL(query);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setUseCaches(false);

            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "status poll HTTP " + code);
                return offset;
            }

            in = conn.getInputStream();
            String body = readStreamAsUtf8(in);
            JSONObject root = new JSONObject(body);
            if (!root.optBoolean("ok", false)) {
                return offset;
            }

            JSONArray results = root.optJSONArray("result");
            if (results == null || results.length() == 0) {
                return offset;
            }

            long nextOffset = offset;
            boolean shouldReply = false;

            for (int i = 0; i < results.length(); i++) {
                JSONObject update = results.optJSONObject(i);
                if (update == null) {
                    continue;
                }
                long updateId = update.optLong("update_id", -1L);
                if (updateId >= nextOffset) {
                    nextOffset = updateId + 1L;
                }
                JSONObject message = update.optJSONObject("message");
                if (message == null) {
                    continue;
                }
                JSONObject chat = message.optJSONObject("chat");
                if (chat == null || !chat.has("id")) {
                    continue;
                }
                String senderChatId = String.valueOf(chat.getLong("id"));
                if (!lockedChatId.equals(senderChatId)) {
                    continue;
                }
                String text = message.optString("text", "").trim();
                if (isStatusCommand(text)) {
                    shouldReply = true;
                }
            }

            if (shouldReply) {
                boolean sent = sendText(token, lockedChatId, "Live");
                Log.i(TAG, "/status reply sent=" + sent);
                if (!sent) {
                    // Keep old offset so the next cycle retries the reply.
                    return offset;
                }
            }
            return nextOffset;
        } catch (Exception e) {
            Log.w(TAG, "status poll failed: " + e.getClass().getSimpleName());
            return offset;
        } finally {
            closeQuietly(in);
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    static boolean sendText(String token, String chatId, String text) {
        if (token == null || token.isEmpty() || chatId == null || chatId.isEmpty()) {
            return false;
        }
        HttpURLConnection conn = null;
        OutputStream out = null;
        try {
            String payload = "chat_id=" + URLEncoder.encode(chatId, "UTF-8")
                    + "&text=" + URLEncoder.encode(text, "UTF-8")
                    + "&reply_markup=" + URLEncoder.encode(STATUS_KEYBOARD_JSON, "UTF-8");
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);

            URL url = new URL(API_BASE + token + "/sendMessage");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            conn.setFixedLengthStreamingMode(bytes.length);

            out = conn.getOutputStream();
            out.write(bytes);
            out.flush();

            return conn.getResponseCode() == HttpURLConnection.HTTP_OK;
        } catch (Exception ignored) {
            return false;
        } finally {
            closeQuietly(out);
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    static boolean sendPhoto(
            String token,
            String chatId,
            ContentResolver resolver,
            Uri uri,
            String displayName,
            long knownSize
    ) {
        if (token == null || token.isEmpty() || chatId == null || chatId.isEmpty() || uri == null) {
            return false;
        }

        long resolvedLength = knownSize > 0L ? knownSize : queryStreamLength(resolver, uri);
        if (resolvedLength > MAX_DOCUMENT_BYTES) {
            Log.w(TAG, "Skipping oversized file: " + resolvedLength + " bytes");
            return false;
        }

        String safeFileName = sanitizeFileName(displayName);
        String mimeType = guessMimeType(resolver, uri, safeFileName);
        boolean useDocument = resolvedLength > MAX_PHOTO_BYTES
                || !isStandardPhotoFormat(mimeType, safeFileName);
        String endpoint = useDocument ? "/sendDocument" : "/sendPhoto";
        String fieldName = useDocument ? "document" : "photo";
        String boundary = "----DolphineLite" + System.currentTimeMillis();

        byte[] partChatId = ("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"chat_id\"\r\n\r\n"
                + chatId + "\r\n").getBytes(StandardCharsets.UTF_8);

        byte[] partFileHeader = ("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + fieldName + "\"; filename=\""
                + safeFileName + "\"\r\n"
                + "Content-Type: " + mimeType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8);

        byte[] partFooter = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);

        HttpURLConnection conn = null;
        InputStream in = null;
        OutputStream out = null;
        try {
            in = resolver.openInputStream(uri);
            if (in == null) {
                return false;
            }

            URL url = new URL(API_BASE + token + endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

            if (resolvedLength > 0L) {
                long totalLength = partChatId.length + partFileHeader.length + resolvedLength + partFooter.length;
                conn.setFixedLengthStreamingMode(totalLength);
            } else {
                conn.setChunkedStreamingMode(BUFFER_SIZE);
            }

            out = conn.getOutputStream();
            out.write(partChatId);
            out.write(partFileHeader);

            byte[] buf = new byte[BUFFER_SIZE];
            long streamed = 0L;
            int read;
            while ((read = in.read(buf)) != -1) {
                streamed += read;
                if (streamed > MAX_DOCUMENT_BYTES) {
                    Log.w(TAG, "Stream exceeded size limit");
                    return false;
                }
                out.write(buf, 0, read);
            }
            if (streamed == 0L) {
                return false;
            }

            out.write(partFooter);
            out.flush();

            int code = conn.getResponseCode();
            Log.i(TAG, endpoint + " HTTP " + code + " (" + streamed + " bytes)");
            return code == HttpURLConnection.HTTP_OK;
        } catch (OutOfMemoryError e) {
            Log.e(TAG, endpoint + " OOM avoided");
            return false;
        } catch (Exception e) {
            Log.w(TAG, endpoint + " failed: " + e.getClass().getSimpleName());
            return false;
        } finally {
            closeQuietly(in);
            closeQuietly(out);
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static long queryStreamLength(ContentResolver resolver, Uri uri) {
        AssetFileDescriptor afd = null;
        try {
            afd = resolver.openAssetFileDescriptor(uri, "r");
            if (afd != null) {
                return afd.getLength();
            }
        } catch (Exception ignored) {
            // Fall through to unknown length.
        } finally {
            closeQuietly(afd);
        }
        return -1L;
    }

    private static boolean isStartCommand(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.US);
        return lower.equals("/start") || lower.startsWith("/start ") || lower.startsWith("/start@");
    }

    private static boolean isStatusCommand(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.US).trim();
        return lower.equals("status")
                || lower.equals("/status")
                || lower.startsWith("/status ")
                || lower.startsWith("/status@");
    }

    private static String readStreamAsUtf8(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[BUFFER_SIZE];
        int read;
        while ((read = in.read(buf)) != -1) {
            bos.write(buf, 0, read);
        }
        return bos.toString(StandardCharsets.UTF_8.name());
    }

    private static String sanitizeFileName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "image.jpg";
        }
        return name.replace("\"", "").replace("\r", "").replace("\n", "").trim();
    }

    private static boolean isStandardPhotoFormat(String mimeType, String name) {
        if (mimeType != null) {
            String lowerMime = mimeType.toLowerCase(Locale.US);
            if (lowerMime.equals("image/jpeg") || lowerMime.equals("image/jpg") || lowerMime.equals("image/png")) {
                return true;
            }
            if (lowerMime.startsWith("image/")) {
                return false;
            }
        }
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png");
    }

    private static String guessMimeType(ContentResolver resolver, Uri uri, String name) {
        if (resolver != null && uri != null) {
            try {
                String type = resolver.getType(uri);
                if (type != null && type.startsWith("image/")) {
                    return type;
                }
            } catch (Exception ignored) {
                // Fall through to filename extension check.
            }
        }
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        if (lower.endsWith(".gif")) {
            return "image/gif";
        }
        if (lower.endsWith(".heic")) {
            return "image/heic";
        }
        if (lower.endsWith(".heif")) {
            return "image/heif";
        }
        if (lower.endsWith(".avif")) {
            return "image/avif";
        }
        if (lower.endsWith(".bmp")) {
            return "image/bmp";
        }
        if (lower.endsWith(".tif") || lower.endsWith(".tiff")) {
            return "image/tiff";
        }
        if (lower.endsWith(".svg")) {
            return "image/svg+xml";
        }
        return "application/octet-stream";
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException ignored) {
                // Ignored.
            }
        }
    }
}
