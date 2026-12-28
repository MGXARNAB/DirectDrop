package com.mgxarnab.directdrop.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;
import com.mgxarnab.directdrop.R;
import com.mgxarnab.directdrop.util.UiMotion;
import java.util.Locale;

public final class DirectStreamActivity extends Activity {
    public static final String EXTRA_STREAM_URL = "stream_url";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_PEER_NAME = "peer_name";
    public static final String EXTRA_START_MS = "start_ms";

    private static final long HUD_AUTO_HIDE_MS = 3500L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private VideoView videoView;
    private View hud, topBar, bottomBar, loadingBox, errorBox;
    private TextView tvTitle, tvSub, tvElapsed, tvDuration, tvLoading, tvError;
    private ImageView ivPlayPause;
    private SeekBar seekBar;

    private boolean prepared;
    private boolean hudVisible = true;
    private boolean userSeeking;
    private int startMs;

    private final Runnable hideHudTask = () -> {
        if (prepared && videoView != null && videoView.isPlaying()) {
            setHudVisible(false);
        }
    };

    private final Runnable progressTicker = new Runnable() {
        @Override
        public void run() {
            if (prepared && videoView != null && !userSeeking) {
                try {
                    int pos = videoView.getCurrentPosition();
                    int dur = videoView.getDuration();
                    if (dur > 0) {
                        seekBar.setMax(dur);
                        seekBar.setProgress(pos);
                        tvElapsed.setText(formatDuration(pos));
                        tvDuration.setText(formatDuration(dur));
                    }
                    if (videoView.isPlaying()) {
                        mainHandler.postDelayed(this, 250L);
                    }
                } catch (Exception ignored) {}
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureFullscreenWindow();
        setContentView(R.layout.activity_direct_stream);

        Intent intent = getIntent();
        String streamUrl = intent.getStringExtra(EXTRA_STREAM_URL);
        String title = intent.getStringExtra(EXTRA_TITLE);
        String peerName = intent.getStringExtra(EXTRA_PEER_NAME);
        startMs = Math.max(0, intent.getIntExtra(EXTRA_START_MS, 0));

        if (streamUrl == null || streamUrl.trim().isEmpty()) {
            finish();
            return;
        }

        videoView = findViewById(R.id.streamVideoView);
        hud = findViewById(R.id.streamHud);
        topBar = findViewById(R.id.streamTopBar);
        bottomBar = findViewById(R.id.streamBottomBar);
        loadingBox = findViewById(R.id.streamLoadingBox);
        errorBox = findViewById(R.id.streamErrorBox);
        tvTitle = findViewById(R.id.tvStreamTitle);
        tvSub = findViewById(R.id.tvStreamSub);
        tvElapsed = findViewById(R.id.tvStreamElapsed);
        tvDuration = findViewById(R.id.tvStreamDuration);
        tvLoading = findViewById(R.id.tvStreamLoading);
        tvError = findViewById(R.id.tvStreamError);
        ivPlayPause = findViewById(R.id.ivStreamPlayPause);
        seekBar = findViewById(R.id.seekStream);

        applyCutoutSafeHudPadding();

        tvTitle.setText(title != null && !title.isEmpty() ? title : getString(R.string.direct_stream_title));
        if (peerName != null && !peerName.isEmpty()) {
            tvSub.setText(getString(R.string.direct_stream_title) + " · " + peerName);
            tvLoading.setText(getString(R.string.direct_stream_buffering, peerName));
        } else {
            tvSub.setText(R.string.direct_stream_title);
            tvLoading.setText(R.string.preview_loading);
        }

        View btnExit = findViewById(R.id.btnStreamExit);
        UiMotion.attachPressSpring(btnExit);
        btnExit.setOnClickListener(v -> finish()); // Basic clean exit

        View btnPlayPause = findViewById(R.id.btnStreamPlayPause);
        UiMotion.attachPressSpring(btnPlayPause);
        btnPlayPause.setOnClickListener(v -> togglePlayPause());

        findViewById(R.id.streamTapOverlay).setOnClickListener(v -> {
            setHudVisible(!hudVisible);
            if (hudVisible) scheduleAutoHide();
        });

        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) tvElapsed.setText(formatDuration(progress));
            }
            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                userSeeking = true;
                mainHandler.removeCallbacks(hideHudTask);
            }
            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                userSeeking = false;
                if (prepared) {
                    try { videoView.seekTo(sb.getProgress()); } catch (Exception ignored) {}
                }
                scheduleAutoHide();
            }
        });

        loadingBox.setVisibility(View.VISIBLE);
        errorBox.setVisibility(View.GONE);

        videoView.setOnPreparedListener(mp -> {
            prepared = true;
            loadingBox.setVisibility(View.GONE);
            int dur = videoView.getDuration();
            if (dur > 0) {
                seekBar.setMax(dur);
                tvDuration.setText(formatDuration(dur));
            }
            if (startMs > 0 && (dur <= 0 || startMs < dur - 500)) {
                videoView.seekTo(startMs);
            }
            videoView.start();
            updatePlayIcon(true);
            mainHandler.post(progressTicker);
            scheduleAutoHide();
        });

        videoView.setOnCompletionListener(mp -> {
            updatePlayIcon(false);
            setHudVisible(true);
            mainHandler.removeCallbacks(hideHudTask);
        });

        videoView.setOnErrorListener((mp, what, extra) -> {
            prepared = false;
            loadingBox.setVisibility(View.GONE);
            errorBox.setVisibility(View.VISIBLE);
            tvError.setText(R.string.direct_stream_error);
            setHudVisible(true);
            return true;
        });

        videoView.setVideoURI(Uri.parse(streamUrl));
        videoView.requestFocus();
    }

    @SuppressWarnings("deprecation")
    private void configureFullscreenWindow() {
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 35
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        } else if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        }
    }

    @SuppressWarnings("deprecation")
    private void applyImmersiveMode() {
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctrl = w.getInsetsController();
            if (ctrl != null) {
                ctrl.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                ctrl.hide(WindowInsets.Type.systemBars());
            }
        } else {
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
            );
        }
    }

    private void applyCutoutSafeHudPadding() {
        float dp = getResources().getDisplayMetrics().density;
        final int padH = Math.round(18f * dp);
        final int padTop = Math.round(12f * dp);
        final int padBot = Math.round(14f * dp);
        hud.setOnApplyWindowInsetsListener((v, insets) -> {
            int left = 0, right = 0, top = 0, bot = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets cut = insets.getInsets(WindowInsets.Type.displayCutout());
                left = cut.left;
                right = cut.right;
                top = cut.top;
                bot = cut.bottom;
            }
            topBar.setPadding(padH + left, padTop + top, padH + right, padTop);
            bottomBar.setPadding(padH + left, padTop, padH + right, padBot + bot);
            return insets;
        });
    }

    private void togglePlayPause() {
        if (!prepared) return;
        try {
            if (videoView.isPlaying()) {
                videoView.pause();
                updatePlayIcon(false);
                mainHandler.removeCallbacks(hideHudTask);
            } else {
                videoView.start();
                updatePlayIcon(true);
                mainHandler.post(progressTicker);
                scheduleAutoHide();
            }
        } catch (Exception ignored) {}
    }

    private void updatePlayIcon(boolean playing) {
        ivPlayPause.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
    }

    private void setHudVisible(boolean visible) {
        hudVisible = visible;
        if (UiMotion.isReducedMotion(this)) {
            hud.setAlpha(visible ? 1f : 0f);
            hud.setVisibility(visible ? View.VISIBLE : View.GONE);
            return;
        }
        if (visible) {
            hud.setVisibility(View.VISIBLE);
            hud.animate().alpha(1f).setDuration(160L).start();
        } else {
            hud.animate().alpha(0f).setDuration(180L).withEndAction(() -> {
                if (!hudVisible) hud.setVisibility(View.GONE);
            }).start();
        }
    }

    private void scheduleAutoHide() {
        mainHandler.removeCallbacks(hideHudTask);
        mainHandler.postDelayed(hideHudTask, HUD_AUTO_HIDE_MS);
    }

    private static String formatDuration(int ms) {
        int totalSec = Math.max(0, ms / 1000);
        int min = totalSec / 60;
        int sec = totalSec % 60;
        return String.format(Locale.US, "%02d:%02d", min, sec);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersiveMode();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersiveMode();
    }

    @Override
    protected void onPause() {
        super.onPause();
        mainHandler.removeCallbacks(progressTicker);
        mainHandler.removeCallbacks(hideHudTask);
        try {
            if (videoView != null && videoView.isPlaying()) {
                startMs = videoView.getCurrentPosition();
                videoView.pause();
                updatePlayIcon(false);
            }
        } catch (Exception ignored) {}
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        try { if (videoView != null) videoView.stopPlayback(); } catch (Exception ignored) {}
        super.onDestroy();
    }
}
