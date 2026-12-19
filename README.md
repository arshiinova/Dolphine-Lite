<p align="center">
  <img src="assets/icon.png" alt="Dolphine Lite Android Telegram photo backup app icon" width="112" />
</p>

# Dolphine Lite — Lightweight Android Photo Backup to Telegram

**Auto-backup new Android photos to Telegram in a 59.8 KB zero-dependency Java APK — offline-safe, notification-optional, no root, and no Google Play Services required.**

[![Release](https://img.shields.io/badge/release-v1.0.0-81D4FA?style=flat-square&logo=github)](https://github.com/arshiinova/Dolphine-Lite/releases/tag/v1.0.0)
[![APK Size](https://img.shields.io/badge/APK-59.8%20KB-81C784?style=flat-square)](https://github.com/arshiinova/Dolphine-Lite/releases/tag/v1.0.0)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026--34)-000000?style=flat-square&logo=android)](https://github.com/arshiinova/Dolphine-Lite)
[![Dependencies](https://img.shields.io/badge/dependencies-0-F0F0FA?style=flat-square)](#why-it-is-only-60-kb)
[![License: MIT](https://img.shields.io/badge/license-MIT-81D4FA?style=flat-square)](LICENSE)

Dolphine Lite turns your own Telegram bot into a **private photo cloud** and automatic **gallery backup** tool. It monitors new images added to Android `MediaStore`, records them in a local SQLite (`WAL`) queue (`record.db`), and streams them directly to Telegram — even if the app is swiped from Recents, restarted, or running with notifications turned off.

---

## Why Dolphine Lite?

Most photo-backup apps bundle heavy frameworks (15–30 MB APKs), cloud accounts, or ads. Dolphine Lite is built with **pure native Java and Android SDK APIs only**.

| Metric | Dolphine Lite | Typical Cross-Platform App |
|---|---|---|
| **Release APK Size** | **59.8 KB** | 15–30 MB |
| **External Libraries** | **0** | Dozens |
| **Offline Queue** | SQLite `WAL` (`record.db`) | Often dropped or memory-only |
| **Notifications Off** | Still syncs via `JobScheduler` | Often stops immediately |
| **Bot Setup** | Token only + first `/start` lock | Manual token + manual `chat_id` |
| **Memory Usage** | 8 KB streaming upload | Full-image RAM buffer |

---

## Key Features

- **Minimal Black UI:** Pure black canvas (`#000000`) with calm, eye-friendly status indicators (`#81C784` green / `#E57373` red).
  - **Top-left (`DOLPHINE LITE`):** Press and hold for **5 seconds** to enter your Telegram **Bot Token only**.
  - **Top-right (`INTERNET` + Ping):** Real-time network status and live TCP latency (`MS`) to `api.telegram.org:443`.
  - **Center (`LIVE`):** **Double-tap** to start or stop syncing.
- **First-`/start` One-Time `chat_id` Lock:** No manual `chat_id` lookup required. Whoever sends `/start` to your bot first becomes the locked destination until the token is changed.
- **One-Tap Telegram `Status` Button:** A persistent `Status` keyboard button is pushed to the locked chat — tap it (or send `/status`) to receive a `"Live"` heartbeat reply.
- **Offline-Safe SQLite Queue (`record.db`):** Single `records` table (`media_id`, `file_name`, `send`: `'no'` / `'yes'`) running in `WAL` mode. Photos captured offline stay queued and upload automatically when internet returns.
- **Anti-Crash Architecture:** 8 KB chunked streaming multipart uploads (avoids `OutOfMemoryError` on large photos), global `UncaughtExceptionHandler`, and guarded database operations.
- **Notification-Free Fallback:** Uses official Android `JobScheduler` (`TriggerContentUri` + 15-minute persisted periodic job) so syncing continues even if notifications are disabled, alongside a quiet `IMPORTANCE_MIN` foreground channel when enabled.
- **All-Format Image Support:**
  - `.jpg`, `.jpeg`, `.png` (≤ 9.5 MB) → sent via `/sendPhoto`
  - `.heic`, `.heif`, `.webp`, `.gif`, `.bmp`, `.avif`, `.tiff`, `.svg`, RAW & files > 9.5 MB (≤ 48 MB) → automatically routed via `/sendDocument` to preserve original quality and avoid Telegram API errors.
- **Auto-Resume & Loop Protection:** Restarts automatically after reboot (`BOOT_COMPLETED`) and app updates (`MY_PACKAGE_REPLACED`), and skips Telegram cache folders to prevent upload/download echo loops.
- **Storage Footprint:** ~3.3–4.7 MB for 90,000 tracked rows in SQLite `WAL` mode.

---

## Quick Start (3 Steps)

1. **Download & Install:** Grab `DolphineLite.apk` (`59.8 KB`) from the [v1.0.0 Release](https://github.com/arshiinova/Dolphine-Lite/releases/tag/v1.0.0) and install on Android 8.0+.
2. **Create a Bot & Set Token:**
   - Create a bot via `@BotFather` on Telegram and copy the token.
   - Open **Dolphine Lite**, hold **`DOLPHINE LITE`** (top-left) for **5 seconds**, paste your **Bot Token**, and tap **SAVE**.
   - Immediately send `/start` to your bot in Telegram to lock your `chat_id`.
3. **Go Live:** Double-tap **`LIVE`** (center), grant photo access, and wait for **`Dolphine Lite connected.`** plus the **`Status`** button in Telegram.

---

## How It Works

```text
New photo saved (MediaStore)
        │
        ▼
record.db (SQLite WAL) ── inserts (media_id, file_name, send='no')
        │
        ├── Internet OFF → stays queued safely on disk
        └── Internet ON  → 8 KB streaming upload to Telegram Bot API
                              │
                              ├── HTTP 200 → UPDATE send='yes'
                              └── Failed   → stays 'no', retries automatically
```

- **Foreground path:** `PhotoSyncService` watches `MediaStore` in real time for ~1.5 s delivery and polls the `Status` button / `/status` command every 6 s.
- **Notification-free path:** `SyncJobService` (`JobScheduler`) handles `TriggerContentUri` wakeups and 15-minute persisted fallback syncs when notifications are disabled.
- **Duplicate prevention:** A shared `SyncEngine` lock (`AtomicBoolean`) plus `record.db` ensures foreground and background jobs never upload the same photo twice.

---

## Why It Is Only 60 KB

- Pure Java + XML Views (no Flutter, React Native, Compose, or AndroidX)
- Built-in `HttpURLConnection`, `org.json`, `SQLiteOpenHelper`, and `JobScheduler`
- R8 minification (`minifyEnabled true`) and resource shrinking (`shrinkResources true`)
- Zero native `.so` libraries or bundled font assets

---

## Build from Source

Requires JDK 17, Android SDK (`compileSdk 34`, `build-tools 34.0.0`), and a system `gradle` installation (Gradle 8.x — no `gradlew` wrapper is bundled to keep the repository minimal).

**Windows (PowerShell):**
```powershell
$env:JAVA_HOME = "<PATH_TO_JDK_17>"
$env:ANDROID_HOME = "<PATH_TO_ANDROID_SDK>"
gradle assembleRelease
```

**Linux / macOS (Bash):**
```bash
export JAVA_HOME="<PATH_TO_JDK_17>"
export ANDROID_HOME="<PATH_TO_ANDROID_SDK>"
gradle assembleRelease
```

Output APK: `app/build/outputs/apk/release/DolphineLite.apk`

---

## Permissions Explained

| Permission | Purpose |
|---|---|
| `INTERNET` | Send photos and check `Status` commands via Telegram Bot API |
| `ACCESS_NETWORK_STATE` | Live `INTERNET` status indicator and offline-to-online retry |
| `READ_EXTERNAL_STORAGE` / `READ_MEDIA_IMAGES` | Detect and stream newly added photos |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_DATA_SYNC` | Keep instant sync active when notifications are enabled |
| `RECEIVE_BOOT_COMPLETED` | Resume syncing and periodic `JobScheduler` jobs after reboot |
| `VIBRATE` | Short haptic feedback when the 5-second token dialog opens |

*(Note: `POST_NOTIFICATIONS` is optional on Android 13+ — denying it does not break background syncing via `JobScheduler`.)*

---

## Security & Privacy

- **Zero hardcoded secrets:** Bot tokens are entered locally at runtime and stored inside private `SharedPreferences` (`MODE_PRIVATE`).
- **One-time chat lock:** Once the first `/start` sender locks `chat_id`, messages and `/status` commands from other users are ignored.
- **Token-safe logging:** Tokens are never printed in logs or error messages.
- **Local-only:** Images stream directly from your device to Telegram's HTTPS Bot API — no third-party servers.
- **Important:** Send `/start` to your bot immediately after entering your token so no one else claims the lock first.

---

## FAQ

**Does Dolphine Lite upload my old gallery photos?**
No. On first start, it records the current maximum `MediaStore` ID as a baseline and only queues newly added photos.

**Will it work if I turn off notifications?**
Yes. Even if the OS stops the foreground service when notifications are disabled, `SyncJobService` (`JobScheduler`) continues syncing new and queued photos via content triggers and 15-minute persisted checks.

**What happens if I force-stop the app?**
Android halts all foreground services and `JobScheduler` jobs after a manual Force Stop until you reopen the app. Once reopened, `Dolphine Lite` auto-resumes if `LIVE` was left enabled.

**Does it send hidden `.nomedia` folders?**
No. It intentionally watches standard `MediaStore` images to prevent duplicate cache/echo loops.

**Why did a `.heic`, `.webp`, or `.gif` arrive as a file?**
Telegram's `/sendPhoto` endpoint rejects or re-encodes non-JPEG/PNG formats. Dolphine Lite automatically sends those via `/sendDocument` to preserve original quality without errors.

---

## Limitations

- Standard Telegram Bot API upload limit applies (files above 48 MB are skipped).
- Aggressive OEM battery savers (MIUI, ColorOS, Funtouch, OneUI) may delay `JobScheduler` triggers until the phone wakes; setting Battery to **Unrestricted** improves immediacy.

---

## License

Released under the [MIT License](LICENSE).
