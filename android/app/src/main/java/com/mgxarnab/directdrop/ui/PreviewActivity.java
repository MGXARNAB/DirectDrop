package com.mgxarnab.directdrop.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.MediaController;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;
import com.mgxarnab.directdrop.R;
import com.mgxarnab.directdrop.server.DirectDropService;
import com.mgxarnab.directdrop.server.DirectTransferManager;
import com.mgxarnab.directdrop.util.FileOpener;
import com.mgxarnab.directdrop.util.PreviewSupport;
import com.mgxarnab.directdrop.util.UiMotion;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public final class PreviewActivity extends Activity {
    public static final String EXTRA_IS_REMOTE = "is_remote";
    public static final String EXTRA_BASE_URL = "base_url";
    public static final String EXTRA_PEER_NAME = "peer_name";
    public static final String EXTRA_NAMES = "names";
    public static final String EXTRA_PATHS = "paths";
    public static final String EXTRA_SIZES = "sizes";
    public static final String EXTRA_MIMES = "mimes";
    public static final String EXTRA_START_INDEX = "start_index";

    private static final int MAX_TEXT_PREVIEW_BYTES = 256 * 1024;
    private static final long MAX_PDF_PREVIEW_BYTES = 35L * 1024L * 1024L;

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger loadToken = new AtomicInteger(0);

    private boolean isRemote;
    private String baseUrl;
    private String peerName;
    private ArrayList<String> names;
    private ArrayList<String> paths;
    private long[] sizes;
    private ArrayList<String> mimes;
    private int currentIndex;

    // Views
    private TextView tvTitle, tvSub, tvActionLabel, tvError, tvLoading;
    private ImageView ivActionIcon;
    private View btnDirectStream, btnDownload, loadingBox, errorBox;
    private ZoomableImageView zoomImageView;
    private View videoContainer, audioContainer, textContainer;
    private VideoView videoView;
    private TextView tvAudioName, tvAudioElapsed, tvAudioDuration, tvAudioPlayPause;
    private ImageView ivAudioPlayPause;
    private SeekBar seekAudio;
    private TextView tvTextContent, tvTextTruncated;
    private View rowPdfControls, rowFileNav, btnFilePrev, btnFileNext;
    private Button btnPdfPrev, btnPdfNext;
    private TextView tvPdfPageCounter, tvFileCounter;

    // Media / PDF state
    private MediaPlayer audioPlayer;
    private boolean audioPrepared;
    private boolean userSeekingAudio;
    private PdfRenderer pdfRenderer;
    private File tempPdfFile;
    private int pdfPageIndex;
    private int pdfPageCount;
    private Bitmap currentBitmap;
    private String currentTextPreview = "";

    private DirectDropService service;
    private boolean bound;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((DirectDropService.LocalBinder) binder).getService();
            bound = true;
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
            bound = false;
        }
    };

    private final Runnable audioTicker = new Runnable() {
        @Override
        public void run() {
            if (audioPlayer != null && audioPrepared && !userSeekingAudio) {
                try {
                    int pos = audioPlayer.getCurrentPosition();
                    int dur = audioPlayer.getDuration();
                    if (dur > 0) {
                        seekAudio.setMax(dur);
                        seekAudio.setProgress(pos);
                        tvAudioElapsed.setText(formatDuration(pos));
                        tvAudioDuration.setText(formatDuration(dur));
                    }
                    if (audioPlayer.isPlaying()) {
                        mainHandler.postDelayed(this, 250L);
                    }
                } catch (Exception ignored) {}
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_preview);
        UiMotion.setupEdgeToEdge(this, findViewById(R.id.rootPreview));

        Intent intent = getIntent();
        isRemote = intent.getBooleanExtra(EXTRA_IS_REMOTE, true);
        baseUrl = intent.getStringExtra(EXTRA_BASE_URL);
        peerName = intent.getStringExtra(EXTRA_PEER_NAME);
        names = intent.getStringArrayListExtra(EXTRA_NAMES);
        paths = intent.getStringArrayListExtra(EXTRA_PATHS);
        sizes = intent.getLongArrayExtra(EXTRA_SIZES);
        mimes = intent.getStringArrayListExtra(EXTRA_MIMES);
        currentIndex = intent.getIntExtra(EXTRA_START_INDEX, 0);

        if (names == null || paths == null || names.isEmpty() || names.size() != paths.size()) {
            finish();
            return;
        }
        if (currentIndex < 0 || currentIndex >= names.size()) currentIndex = 0;

        bindViews();
        bindActions();
        if (isRemote) {
            bindService(new Intent(this, DirectDropService.class), connection, Context.BIND_AUTO_CREATE);
        }
        loadCurrentItem();
    }

    private void bindViews() {
        tvTitle = findViewById(R.id.tvPreviewTitle);
        tvSub = findViewById(R.id.tvPreviewSub);
        btnDirectStream = findViewById(R.id.btnDirectStream);
        btnDownload = findViewById(R.id.btnPreviewDownload);
        ivActionIcon = findViewById(R.id.ivPreviewActionIcon);
        tvActionLabel = findViewById(R.id.tvPreviewActionLabel);
        loadingBox = findViewById(R.id.previewLoadingBox);
        tvLoading = findViewById(R.id.tvPreviewLoading);
        errorBox = findViewById(R.id.previewErrorBox);
        tvError = findViewById(R.id.tvPreviewError);

        zoomImageView = findViewById(R.id.zoomImageView);
        videoContainer = findViewById(R.id.videoContainer);
        videoView = findViewById(R.id.videoView);
        audioContainer = findViewById(R.id.audioContainer);
        tvAudioName = findViewById(R.id.tvAudioName);
        seekAudio = findViewById(R.id.seekAudio);
        tvAudioElapsed = findViewById(R.id.tvAudioElapsed);
        tvAudioDuration = findViewById(R.id.tvAudioDuration);
        ivAudioPlayPause = findViewById(R.id.ivAudioPlayPause);
        tvAudioPlayPause = findViewById(R.id.tvAudioPlayPause);

        textContainer = findViewById(R.id.textContainer);
        tvTextContent = findViewById(R.id.tvTextContent);
        tvTextTruncated = findViewById(R.id.tvTextTruncated);

        rowPdfControls = findViewById(R.id.rowPdfControls);
        btnPdfPrev = findViewById(R.id.btnPdfPrev);
        btnPdfNext = findViewById(R.id.btnPdfNext);
        tvPdfPageCounter = findViewById(R.id.tvPdfPageCounter);

        rowFileNav = findViewById(R.id.rowFileNav);
        btnFilePrev = findViewById(R.id.btnFilePrev);
        btnFileNext = findViewById(R.id.btnFileNext);
        tvFileCounter = findViewById(R.id.tvFileCounter);
    }

    private void bindActions() {
        View back = findViewById(R.id.btnPreviewBack);
        UiMotion.attachPressSpring(back);
        back.setOnClickListener(v -> finish());

        UiMotion.attachPressSpring(btnDownload);
        if (!isRemote) {
            ivActionIcon.setImageResource(R.drawable.ic_open_in_new);
            tvActionLabel.setText(R.string.preview_open_external);
        }
        UiMotion.attachPressSpring(btnDirectStream);
        btnDirectStream.setOnClickListener(v -> launchDirectStream());
        btnDownload.setOnClickListener(v -> onPrimaryActionClick());

        View btnPlayPause = findViewById(R.id.btnAudioPlayPause);
        UiMotion.attachPressSpring(btnPlayPause);
        btnPlayPause.setOnClickListener(v -> toggleAudioPlayPause());

        seekAudio.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) tvAudioElapsed.setText(formatDuration(progress));
            }
            @Override
            public void onStartTrackingTouch(SeekBar sb) { userSeekingAudio = true; }
            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                userSeekingAudio = false;
                if (audioPlayer != null && audioPrepared) {
                    try { audioPlayer.seekTo(sb.getProgress()); } catch (Exception ignored) {}
                }
            }
        });

        View btnCopyText = findViewById(R.id.btnPreviewCopyText);
        UiMotion.attachPressSpring(btnCopyText);
        btnCopyText.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && !currentTextPreview.isEmpty()) {
                cm.setPrimaryClip(ClipData.newPlainText(names.get(currentIndex), currentTextPreview));
                toast(getString(R.string.text_copied));
            }
        });

        UiMotion.attachPressSpring(btnPdfPrev);
        UiMotion.attachPressSpring(btnPdfNext);
        btnPdfPrev.setOnClickListener(v -> {
            if (pdfPageIndex > 0) renderPdfPage(pdfPageIndex - 1);
        });
        btnPdfNext.setOnClickListener(v -> {
            if (pdfPageIndex < pdfPageCount - 1) renderPdfPage(pdfPageIndex + 1);
        });

        UiMotion.attachPressSpring(btnFilePrev);
        UiMotion.attachPressSpring(btnFileNext);
        btnFilePrev.setOnClickListener(v -> {
            if (currentIndex > 0) {
                currentIndex--;
                loadCurrentItem();
            }
        });
        btnFileNext.setOnClickListener(v -> {
            if (currentIndex < names.size() - 1) {
                currentIndex++;
                loadCurrentItem();
            }
        });
    }


    private void launchDirectStream() {
        String name = names.get(currentIndex);
        String path = paths.get(currentIndex);
        String streamUrl = isRemote ? buildRemoteStreamUrl(path) : path;
        int posMs = 0;
        try {
            if (videoView != null && videoView.getCurrentPosition() > 0) {
                posMs = videoView.getCurrentPosition();
            }
            if (videoView != null && videoView.isPlaying()) videoView.pause();
        } catch (Exception ignored) {}

        Intent i = new Intent(this, DirectStreamActivity.class);
        i.putExtra(DirectStreamActivity.EXTRA_STREAM_URL, streamUrl);
        i.putExtra(DirectStreamActivity.EXTRA_TITLE, name);
        i.putExtra(DirectStreamActivity.EXTRA_PEER_NAME, isRemote ? peerName : "Local");
        i.putExtra(DirectStreamActivity.EXTRA_START_MS, posMs);
        startActivity(i);
    }

    private void onPrimaryActionClick() {
        String name = names.get(currentIndex);
        String path = paths.get(currentIndex);
        long size = (sizes != null && currentIndex < sizes.length) ? sizes[currentIndex] : 0L;
        String mime = (mimes != null && currentIndex < mimes.size()) ? mimes.get(currentIndex) : "application/octet-stream";

        if (isRemote) {
            if (service == null) {
                toast("Service connecting, tap again");
                return;
            }
            DirectTransferManager.RemoteEntry entry = new DirectTransferManager.RemoteEntry(
                    name, path, size, "file", mime);
            service.getTransferManager().downloadRemoteFile(baseUrl, peerName != null ? peerName : baseUrl, entry);
            toast(getString(R.string.preview_downloading, name));
        } else {
            Uri uri = Uri.parse(path);
            if (!FileOpener.openUri(this, uri, name, mime, getString(R.string.btn_open))) {
                toast("No app installed to open this file");
            }
        }
    }

    private String buildRemoteStreamUrl(String vpath) {
        try {
            return baseUrl + "/api/drive/stream?path=" + URLEncoder.encode(vpath, "UTF-8");
        } catch (Exception e) {
            return baseUrl + "/api/drive/stream?path=" + vpath;
        }
    }

    private void releaseActiveMedia() {
        mainHandler.removeCallbacks(audioTicker);
        try { videoView.stopPlayback(); } catch (Exception ignored) {}
        if (audioPlayer != null) {
            try { audioPlayer.stop(); } catch (Exception ignored) {}
            try { audioPlayer.release(); } catch (Exception ignored) {}
            audioPlayer = null;
        }
        audioPrepared = false;
        closePdfResources();
        if (currentBitmap != null && !currentBitmap.isRecycled()) {
            zoomImageView.setImageBitmap(null);
            currentBitmap.recycle();
            currentBitmap = null;
        }
        currentTextPreview = "";
    }

    private void closePdfResources() {
        if (pdfRenderer != null) {
            try { pdfRenderer.close(); } catch (Exception ignored) {}
            pdfRenderer = null;
        }
        if (tempPdfFile != null) {
            try { tempPdfFile.delete(); } catch (Exception ignored) {}
            tempPdfFile = null;
        }
        pdfPageIndex = 0;
        pdfPageCount = 0;
    }

    private void hideAllStages() {
        zoomImageView.setVisibility(View.GONE);
        videoContainer.setVisibility(View.GONE);
        audioContainer.setVisibility(View.GONE);
        textContainer.setVisibility(View.GONE);
        rowPdfControls.setVisibility(View.GONE);
        errorBox.setVisibility(View.GONE);
    }

    private void loadCurrentItem() {
        final int token = loadToken.incrementAndGet();
        releaseActiveMedia();
        hideAllStages();

        String name = names.get(currentIndex);
        String path = paths.get(currentIndex);
        long size = (sizes != null && currentIndex < sizes.length) ? sizes[currentIndex] : 0L;
        String mime = (mimes != null && currentIndex < mimes.size()) ? mimes.get(currentIndex) : "";
        PreviewSupport.Type type = PreviewSupport.classify(name, mime);

        tvTitle.setText(name);
        StringBuilder sub = new StringBuilder(PreviewSupport.labelFor(type));
        if (size > 0L) sub.append(" · ").append(UiMotion.formatBytes(size));
        if (isRemote && peerName != null && !peerName.isEmpty()) sub.append(" · ").append(peerName);
        tvSub.setText(sub.toString());

        if (names.size() > 1) {
            rowFileNav.setVisibility(View.VISIBLE);
            tvFileCounter.setText((currentIndex + 1) + " / " + names.size());
            btnFilePrev.setEnabled(currentIndex > 0);
            btnFilePrev.setAlpha(currentIndex > 0 ? 1f : 0.45f);
            btnFileNext.setEnabled(currentIndex < names.size() - 1);
            btnFileNext.setAlpha(currentIndex < names.size() - 1 ? 1f : 0.45f);
        } else {
            rowFileNav.setVisibility(View.GONE);
        }

        btnDirectStream.setVisibility(type == PreviewSupport.Type.VIDEO ? View.VISIBLE : View.GONE);
        Uri mediaUri = isRemote ? Uri.parse(buildRemoteStreamUrl(path)) : Uri.parse(path);

        switch (type) {
            case IMAGE:
                loadPhoto(token, path, mediaUri);
                break;
            case VIDEO:
                loadVideo(token, mediaUri);
                break;
            case AUDIO:
                loadAudio(token, name, mediaUri);
                break;
            case PDF:
                loadPdf(token, path, size);
                break;
            case TEXT:
                loadText(token, path);
                break;
            default:
                showError(getString(R.string.preview_error));
                break;
        }
    }

    // ==================== 1. PHOTO LIVE PREVIEW ====================

    private void loadPhoto(final int token, final String path, final Uri uri) {
        showLoading(getString(R.string.preview_loading));
        bg.execute(() -> {
            try {
                byte[] imgBytes = readSourceBytes(path, 25 * 1024 * 1024);
                if (token != loadToken.get()) return;
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.length, bounds);

                int maxDim = Math.max(getResources().getDisplayMetrics().widthPixels,
                        getResources().getDisplayMetrics().heightPixels) * 2;
                int inSample = 1;
                while ((bounds.outWidth / inSample) > maxDim || (bounds.outHeight / inSample) > maxDim) {
                    inSample *= 2;
                }
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = inSample;
                final Bitmap bmp = BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.length, opts);
                if (bmp == null) throw new IOException("Unsupported image format");

                safeUi(() -> {
                    if (token != loadToken.get()) { bmp.recycle(); return; }
                    hideLoading();
                    currentBitmap = bmp;
                    zoomImageView.setVisibility(View.VISIBLE);
                    zoomImageView.setImageBitmap(bmp);
                });
            } catch (Exception e) {
                safeUi(() -> {
                    if (token == loadToken.get()) showError(getString(R.string.preview_error));
                });
            }
        });
    }

    // ==================== 2. VIDEO LIVE STREAMING ====================

    private void loadVideo(final int token, final Uri uri) {
        showLoading("Buffering video…");
        videoContainer.setVisibility(View.VISIBLE);
        MediaController mc = new MediaController(this);
        mc.setAnchorView(videoContainer);
        videoView.setMediaController(mc);

        videoView.setOnPreparedListener(mp -> {
            if (token != loadToken.get()) return;
            hideLoading();
            videoView.start();
        });
        videoView.setOnErrorListener((mp, what, extra) -> {
            if (token != loadToken.get()) return true;
            videoContainer.setVisibility(View.GONE);
            showError(getString(R.string.preview_video_error));
            return true;
        });
        videoView.setVideoURI(uri);
        videoView.requestFocus();
    }

    // ==================== 3. AUDIO LIVE STREAMING ====================

    private void loadAudio(final int token, final String name, final Uri uri) {
        showLoading("Buffering audio…");
        audioContainer.setVisibility(View.VISIBLE);
        tvAudioName.setText(name);
        tvAudioElapsed.setText("00:00");
        tvAudioDuration.setText("00:00");
        seekAudio.setProgress(0);
        updateAudioButton(false);

        try {
            MediaPlayer mp = new MediaPlayer();
            audioPlayer = mp;
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build());
            mp.setDataSource(this, uri);
            mp.setOnPreparedListener(player -> {
                if (token != loadToken.get()) return;
                audioPrepared = true;
                hideLoading();
                int dur = player.getDuration();
                if (dur > 0) {
                    seekAudio.setMax(dur);
                    tvAudioDuration.setText(formatDuration(dur));
                }
                player.start();
                updateAudioButton(true);
                mainHandler.post(audioTicker);
            });
            mp.setOnCompletionListener(player -> {
                if (token != loadToken.get()) return;
                updateAudioButton(false);
            });
            mp.setOnErrorListener((player, what, extra) -> {
                if (token != loadToken.get()) return true;
                audioContainer.setVisibility(View.GONE);
                showError(getString(R.string.preview_error));
                return true;
            });
            mp.prepareAsync();
        } catch (Exception e) {
            audioContainer.setVisibility(View.GONE);
            showError(getString(R.string.preview_error));
        }
    }

    private void toggleAudioPlayPause() {
        if (audioPlayer == null || !audioPrepared) return;
        try {
            if (audioPlayer.isPlaying()) {
                audioPlayer.pause();
                updateAudioButton(false);
            } else {
                audioPlayer.start();
                updateAudioButton(true);
                mainHandler.post(audioTicker);
            }
        } catch (Exception ignored) {}
    }

    private void updateAudioButton(boolean playing) {
        ivAudioPlayPause.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        tvAudioPlayPause.setText(playing ? R.string.preview_pause : R.string.preview_play);
    }

    // ==================== 4. PDF NATIVE PREVIEW (PdfRenderer) ====================

    private void loadPdf(final int token, final String path, final long fileSize) {
        if (fileSize > MAX_PDF_PREVIEW_BYTES) {
            showError("PDF is larger than 35 MB. Tap Download to open it locally.");
            return;
        }
        showLoading("Loading PDF…");
        bg.execute(() -> {
            File tmp = null;
            try {
                ParcelFileDescriptor pfd;
                if (isRemote) {
                    tmp = File.createTempFile("dd_pdf_", ".pdf", getCacheDir());
                    HttpURLConnection conn = (HttpURLConnection) new URL(buildRemoteStreamUrl(path)).openConnection();
                    conn.setConnectTimeout(10_000);
                    conn.setReadTimeout(30_000);
                    try (InputStream is = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(tmp)) {
                        byte[] buf = new byte[64 * 1024];
                        long total = 0L;
                        int n;
                        while ((n = is.read(buf)) > 0) {
                            if (token != loadToken.get()) throw new IOException("Canceled");
                            total += n;
                            if (total > MAX_PDF_PREVIEW_BYTES) throw new IOException("PDF too large");
                            fos.write(buf, 0, n);
                        }
                    } finally {
                        conn.disconnect();
                    }
                    pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY);
                } else {
                    pfd = getContentResolver().openFileDescriptor(Uri.parse(path), "r");
                    if (pfd == null) throw new IOException("Cannot open PDF");
                }

                // PdfRenderer takes ownership of pfd and closes it on renderer.close()
                final PdfRenderer renderer = new PdfRenderer(pfd);
                final int count = renderer.getPageCount();
                if (count <= 0) {
                    renderer.close();
                    throw new IOException("Empty PDF");
                }
                final File finalTmp = tmp;
                safeUi(() -> {
                    if (token != loadToken.get()) {
                        try { renderer.close(); } catch (Exception ignored) {}
                        if (finalTmp != null) finalTmp.delete();
                        return;
                    }
                    tempPdfFile = finalTmp;
                    pdfRenderer = renderer;
                    pdfPageCount = count;
                    pdfPageIndex = 0;
                    renderPdfPage(0);
                });
            } catch (Exception e) {
                if (tmp != null) tmp.delete();
                safeUi(() -> {
                    if (token == loadToken.get()) showError(getString(R.string.preview_error));
                });
            }
        });
    }

    private void renderPdfPage(final int pageIdx) {
        if (pdfRenderer == null || pageIdx < 0 || pageIdx >= pdfPageCount) return;
        final int token = loadToken.get();
        pdfPageIndex = pageIdx;
        showLoading("Rendering page " + (pageIdx + 1) + "…");

        bg.execute(() -> {
            try {
                if (pdfRenderer == null || token != loadToken.get()) return;
                PdfRenderer.Page page = pdfRenderer.openPage(pageIdx);
                Bitmap bmp;
                try {
                    float scale = Math.min(2.2f, Math.max(1.5f, getResources().getDisplayMetrics().density));
                    int w = Math.max(1, Math.round(page.getWidth() * scale));
                    int h = Math.max(1, Math.round(page.getHeight() * scale));
                    if (w > 2400) {
                        float ratio = 2400f / w;
                        w = 2400;
                        h = Math.max(1, Math.round(h * ratio));
                    }
                    bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    Canvas c = new Canvas(bmp);
                    c.drawColor(Color.WHITE);
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                } finally {
                    page.close();
                }

                final Bitmap rendered = bmp;
                safeUi(() -> {
                    if (token != loadToken.get()) { rendered.recycle(); return; }
                    hideLoading();
                    if (currentBitmap != null && !currentBitmap.isRecycled()) {
                        zoomImageView.setImageBitmap(null);
                        currentBitmap.recycle();
                    }
                    currentBitmap = rendered;
                    zoomImageView.setVisibility(View.VISIBLE);
                    zoomImageView.setImageBitmap(rendered);

                    rowPdfControls.setVisibility(pdfPageCount > 1 ? View.VISIBLE : View.GONE);
                    tvPdfPageCounter.setText("Page " + (pageIdx + 1) + " / " + pdfPageCount);
                    btnPdfPrev.setEnabled(pageIdx > 0);
                    btnPdfPrev.setAlpha(pageIdx > 0 ? 1f : 0.45f);
                    btnPdfNext.setEnabled(pageIdx < pdfPageCount - 1);
                    btnPdfNext.setAlpha(pageIdx < pdfPageCount - 1 ? 1f : 0.45f);
                });
            } catch (Exception e) {
                safeUi(() -> {
                    if (token == loadToken.get()) showError(getString(R.string.preview_error));
                });
            }
        });
    }

    // ==================== 5. TEXT / CODE / LOG LIVE PREVIEW ====================

    private void loadText(final int token, final String path) {
        showLoading(getString(R.string.preview_loading));
        bg.execute(() -> {
            try {
                byte[] raw = readSourceBytes(path, MAX_TEXT_PREVIEW_BYTES + 1);
                if (token != loadToken.get()) return;
                final boolean truncated = raw.length > MAX_TEXT_PREVIEW_BYTES;
                int len = truncated ? MAX_TEXT_PREVIEW_BYTES : raw.length;
                final String text = new String(raw, 0, len, StandardCharsets.UTF_8);
                safeUi(() -> {
                    if (token != loadToken.get()) return;
                    hideLoading();
                    currentTextPreview = text;
                    textContainer.setVisibility(View.VISIBLE);
                    tvTextTruncated.setVisibility(truncated ? View.VISIBLE : View.GONE);
                    tvTextContent.setText(text.isEmpty() ? "(Empty file)" : text);
                });
            } catch (Exception e) {
                safeUi(() -> {
                    if (token == loadToken.get()) showError(getString(R.string.preview_error));
                });
            }
        });
    }

    private byte[] readSourceBytes(String path, int maxBytes) throws IOException {
        InputStream in = null;
        HttpURLConnection conn = null;
        try {
            if (isRemote) {
                conn = (HttpURLConnection) new URL(buildRemoteStreamUrl(path)).openConnection();
                conn.setConnectTimeout(10_000);
                conn.setReadTimeout(20_000);
                if (maxBytes <= MAX_TEXT_PREVIEW_BYTES + 1) {
                    conn.setRequestProperty("Range", "bytes=0-" + maxBytes);
                }
                int code = conn.getResponseCode();
                if (code != 200 && code != 206) throw new IOException("HTTP " + code);
                in = conn.getInputStream();
            } else {
                in = getContentResolver().openInputStream(Uri.parse(path));
                if (in == null) throw new IOException("Cannot read file");
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[32 * 1024];
            int total = 0;
            int n;
            while (total < maxBytes && (n = in.read(buf, 0, Math.min(buf.length, maxBytes - total))) > 0) {
                bos.write(buf, 0, n);
                total += n;
            }
            return bos.toByteArray();
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) {}
            if (conn != null) conn.disconnect();
        }
    }

    private void showLoading(String msg) {
        errorBox.setVisibility(View.GONE);
        tvLoading.setText(msg);
        loadingBox.setVisibility(View.VISIBLE);
    }

    private void hideLoading() {
        loadingBox.setVisibility(View.GONE);
    }

    private void showError(String msg) {
        hideLoading();
        tvError.setText(msg);
        errorBox.setVisibility(View.VISIBLE);
    }

    private static String formatDuration(int ms) {
        int totalSec = Math.max(0, ms / 1000);
        int min = totalSec / 60;
        int sec = totalSec % 60;
        return String.format(Locale.US, "%02d:%02d", min, sec);
    }

    private boolean isUiAlive() { return !isFinishing() && !isDestroyed(); }
    private void safeUi(Runnable r) { runOnUiThread(() -> { if (isUiAlive()) r.run(); }); }
    private void toast(String msg) { if (isUiAlive()) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); }

    @Override
    protected void onPause() {
        super.onPause();
        try { if (videoView.isPlaying()) videoView.pause(); } catch (Exception ignored) {}
        try {
            if (audioPlayer != null && audioPlayer.isPlaying()) {
                audioPlayer.pause();
                updateAudioButton(false);
            }
        } catch (Exception ignored) {}
    }

    @Override
    protected void onDestroy() {
        loadToken.incrementAndGet();
        releaseActiveMedia();
        bg.shutdownNow();
        if (bound) {
            try { unbindService(connection); } catch (Exception ignored) {}
            bound = false;
        }
        super.onDestroy();
    }
}
