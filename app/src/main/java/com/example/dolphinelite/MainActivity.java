package com.example.dolphinelite;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Minimal SpaceX-inspired UI with only three static labels:
 * - Dolphine Lite (5s hold opens Bot Token dialog)
 * - Live (double-tap toggles foreground sync; green=on, red=off)
 * - Internet (green=online, red=offline)
 */
public class MainActivity extends Activity {
    private static final long TOKEN_HOLD_MS = 5000L;
    private static final long PING_INTERVAL_MS = 5000L;
    private static final int PING_TIMEOUT_MS = 3000;
    private static final String PING_HOST = "api.telegram.org";
    private static final int PING_PORT = 443;
    private static final int REQ_PERMISSIONS = 201;

    private BotConfig config;
    private TextView tvTitle;
    private TextView tvLive;
    private TextView tvInternet;
    private TextView tvPing;

    private int colorGreen;
    private int colorRed;
    private int colorMuted;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private ExecutorService pingExecutor;
    private volatile boolean pingActive = false;
    private final Runnable pingRunnable = this::schedulePingCheck;
    private final Runnable showTokenRunnable = () -> {
        vibrateShort();
        showTokenDialog();
    };

    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private boolean stateReceiverRegistered = false;
    private boolean pendingStartAfterPermission = false;

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateLiveColor();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        config = new BotConfig(this);
        colorGreen = getColor(R.color.status_green);
        colorRed = getColor(R.color.status_red);
        colorMuted = getColor(R.color.spectral_muted);

        tvTitle = findViewById(R.id.tvTitle);
        tvLive = findViewById(R.id.tvLive);
        tvInternet = findViewById(R.id.tvInternet);
        tvPing = findViewById(R.id.tvPing);

        setupTitleHoldGesture();
        setupLiveDoubleTapGesture();

        autoResumeLiveIfEnabled();
        updateLiveColor();
        updateInternetColor();
    }

    private void toggleLiveService() {
        if (PhotoSyncService.isRunning || config.isLiveEnabled()) {
            config.setLiveEnabled(false);
            SyncScheduler.cancelAll(this);
            stopService(new Intent(this, PhotoSyncService.class));
            updateLiveColor(false);
            return;
        }

        if (config.getToken().isEmpty()) {
            Toast.makeText(this, "HOLD DOLPHINE LITE 5S TO SET TOKEN", Toast.LENGTH_SHORT).show();
            return;
        }

        String[] missing = getMissingMediaPermissions();
        if (missing.length > 0) {
            pendingStartAfterPermission = true;
            requestPermissions(missing, REQ_PERMISSIONS);
            return;
        }

        startLiveService();
    }

    private void startLiveService() {
        config.setLiveEnabled(true);
        // Always schedule notification-free JobScheduler backup so syncing continues even if notifications are off.
        SyncScheduler.scheduleAll(this);
        try {
            Intent intent = new Intent(this, PhotoSyncService.class);
            startForegroundService(intent);
        } catch (Exception ignored) {
            // JobScheduler backup still keeps syncing active.
        }
        updateLiveColor(true);
    }

    private void autoResumeLiveIfEnabled() {
        if (!config.isLiveEnabled() || config.getToken().isEmpty()) {
            return;
        }
        if (getMissingMediaPermissions().length > 0) {
            return;
        }
        SyncScheduler.scheduleAll(this);
        if (!PhotoSyncService.isRunning) {
            startLiveService();
        }
    }

    private String[] getMissingMediaPermissions() {
        List<String> needed = new ArrayList<>();
        String mediaPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        if (checkSelfPermission(mediaPerm) != PackageManager.PERMISSION_GRANTED) {
            needed.add(mediaPerm);
        }
        return needed.toArray(new String[0]);
    }

    @Override
    protected void onStart() {
        super.onStart();
        registerStateReceiver();
        registerNetworkCallback();
        updateLiveColor();
        updateInternetColor();
        startPingLoop();
    }

    @Override
    protected void onStop() {
        stopPingLoop();
        handler.removeCallbacks(showTokenRunnable);
        unregisterStateReceiver();
        unregisterNetworkCallback();
        super.onStop();
    }

    private void startPingLoop() {
        pingActive = true;
        if (pingExecutor == null || pingExecutor.isShutdown()) {
            pingExecutor = Executors.newSingleThreadExecutor();
        }
        handler.removeCallbacks(pingRunnable);
        handler.post(pingRunnable);
    }

    private void stopPingLoop() {
        pingActive = false;
        handler.removeCallbacks(pingRunnable);
        if (pingExecutor != null) {
            pingExecutor.shutdownNow();
            pingExecutor = null;
        }
    }

    private void schedulePingCheck() {
        if (!pingActive || pingExecutor == null || pingExecutor.isShutdown()) {
            return;
        }
        if (!isNetworkConnected()) {
            updatePingUi(-1L);
            handler.postDelayed(pingRunnable, PING_INTERVAL_MS);
            return;
        }
        pingExecutor.execute(() -> {
            long rttMs = measureTcpPingMs();
            if (!pingActive) {
                return;
            }
            handler.post(() -> {
                if (!pingActive) {
                    return;
                }
                updatePingUi(rttMs);
                handler.postDelayed(pingRunnable, PING_INTERVAL_MS);
            });
        });
    }

    private long measureTcpPingMs() {
        long start = SystemClock.elapsedRealtime();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(PING_HOST, PING_PORT), PING_TIMEOUT_MS);
            return SystemClock.elapsedRealtime() - start;
        } catch (Exception ignored) {
            return -1L;
        }
    }

    private void updatePingUi(long rttMs) {
        if (rttMs >= 0L) {
            tvPing.setText(rttMs + " MS");
            tvPing.setTextColor(colorGreen);
        } else {
            tvPing.setText(R.string.label_ping_placeholder);
            tvPing.setTextColor(isNetworkConnected() ? colorMuted : colorRed);
        }
    }

    private void setupTitleHoldGesture() {
        tvTitle.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    handler.removeCallbacks(showTokenRunnable);
                    handler.postDelayed(showTokenRunnable, TOKEN_HOLD_MS);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!isInsideView(view, event.getX(), event.getY())) {
                        handler.removeCallbacks(showTokenRunnable);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(showTokenRunnable);
                    return true;
                default:
                    return false;
            }
        });
    }

    private boolean isInsideView(View view, float x, float y) {
        return x >= 0f && x <= view.getWidth() && y >= 0f && y <= view.getHeight();
    }

    private void setupLiveDoubleTapGesture() {
        GestureDetector detector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                toggleLiveService();
                return true;
            }
        });

        tvLive.setOnTouchListener((view, event) -> detector.onTouchEvent(event));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSIONS || !pendingStartAfterPermission) {
            return;
        }
        pendingStartAfterPermission = false;
        String mediaPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        if (checkSelfPermission(mediaPerm) == PackageManager.PERMISSION_GRANTED) {
            startLiveService();
        } else {
            Toast.makeText(this, "PHOTO PERMISSION REQUIRED", Toast.LENGTH_SHORT).show();
        }
    }

    private void showTokenDialog() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        Dialog dialog = new Dialog(this, R.style.GhostDialog);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_token);
        dialog.setCanceledOnTouchOutside(true);

        EditText etToken = dialog.findViewById(R.id.etBotToken);
        Button btnCancel = dialog.findViewById(R.id.btnCancel);
        Button btnSave = dialog.findViewById(R.id.btnSave);

        String existing = config.getToken();
        if (!existing.isEmpty()) {
            etToken.setText(existing);
            etToken.setSelection(existing.length());
        }

        btnCancel.setOnClickListener(v -> dialog.dismiss());
        btnSave.setOnClickListener(v -> {
            String value = etToken.getText().toString().trim();
            if (value.isEmpty()) {
                Toast.makeText(this, "TOKEN REQUIRED", Toast.LENGTH_SHORT).show();
                return;
            }
            config.setToken(value);
            dialog.dismiss();
            Toast.makeText(this, "TOKEN SAVED", Toast.LENGTH_SHORT).show();

            if (PhotoSyncService.isRunning) {
                Intent refresh = new Intent(this, PhotoSyncService.class);
                refresh.setAction(PhotoSyncService.ACTION_TOKEN_UPDATED);
                startForegroundService(refresh);
            }
        });

        dialog.show();
    }

    private void updateLiveColor() {
        updateLiveColor(PhotoSyncService.isRunning || config.isLiveEnabled());
    }

    private void updateLiveColor(boolean active) {
        tvLive.setTextColor(active ? colorGreen : colorRed);
    }

    private void updateInternetColor() {
        boolean online = isNetworkConnected();
        runOnUiThread(() -> tvInternet.setTextColor(online ? colorGreen : colorRed));
    }

    private boolean isNetworkConnected() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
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

    private void registerNetworkCallback() {
        connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (connectivityManager == null) {
            return;
        }
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                updateInternetColor();
                handler.post(() -> {
                    handler.removeCallbacks(pingRunnable);
                    schedulePingCheck();
                });
            }

            @Override
            public void onLost(Network network) {
                handler.postDelayed(() -> {
                    updateInternetColor();
                    if (!isNetworkConnected()) {
                        updatePingUi(-1L);
                    }
                }, 200L);
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                updateInternetColor();
            }
        };
        try {
            NetworkRequest req = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            connectivityManager.registerNetworkCallback(req, networkCallback);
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

    private void registerStateReceiver() {
        if (stateReceiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter(PhotoSyncService.ACTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stateReceiver, filter);
        }
        stateReceiverRegistered = true;
    }

    private void unregisterStateReceiver() {
        if (!stateReceiverRegistered) {
            return;
        }
        try {
            unregisterReceiver(stateReceiver);
        } catch (Exception ignored) {
            // Ignored.
        }
        stateReceiverRegistered = false;
    }

    private void vibrateShort() {
        Vibrator vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        if (vibrator != null && vibrator.hasVibrator()) {
            vibrator.vibrate(VibrationEffect.createOneShot(40L, VibrationEffect.DEFAULT_AMPLITUDE));
        }
    }
}
