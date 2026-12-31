package com.mgxarnab.directdrop;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import com.mgxarnab.directdrop.server.ClientAccessManager;
import com.mgxarnab.directdrop.server.DirectDropService;
import com.mgxarnab.directdrop.server.DirectTransferManager;
import com.mgxarnab.directdrop.server.LanRoomHub;
import com.mgxarnab.directdrop.server.SafDriveManager;
import com.mgxarnab.directdrop.server.ServerState;
import com.mgxarnab.directdrop.ui.AboutActivity;
import com.mgxarnab.directdrop.ui.DirectStreamActivity;
import com.mgxarnab.directdrop.ui.PreviewActivity;
import com.mgxarnab.directdrop.ui.StatusPillView;
import com.mgxarnab.directdrop.ui.SettingsActivity;
import com.mgxarnab.directdrop.util.FileOpener;
import com.mgxarnab.directdrop.util.M3Dialog;
import com.mgxarnab.directdrop.util.PrefsStore;
import com.mgxarnab.directdrop.util.PreviewSupport;
import com.mgxarnab.directdrop.util.QrEncoder;
import com.mgxarnab.directdrop.util.SecurityUtils;
import com.mgxarnab.directdrop.util.ShareIntentHelper;
import com.mgxarnab.directdrop.util.UiMotion;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity
        implements DirectDropService.ServiceListener, DirectTransferManager.TransferListener {

    private static final int REQ_NOTIF = 101;
    private static final int REQ_PICK_FOLDER = 102;
    private static final int REQ_PICK_SEND_FILES = 103;
    private static final int REQ_PICK_UPLOAD_FILES = 104;

    private static final int TAB_SHARE = 0;
    private static final int TAB_FILES = 1;
    private static final int TAB_TRANSFERS = 2;

    private final ExecutorService bg = Executors.newCachedThreadPool();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Set<String> activeIpDialogs = new HashSet<>();
    private final Map<String, Dialog> activeOfferDialogs = new HashMap<>();
    private final Map<String, View> transferCardViews = new HashMap<>();

    // Top-level tabs & sliding bottom nav
    private View tabShare, tabFiles, tabTransfers;
    private View bottomNav, navSlidingIndicator;
    private View navShare, navFiles, navTransfers;
    private ImageView navShareIcon, navFilesIcon, navTransfersIcon;
    private TextView navShareLabel, navFilesLabel, navTransfersLabel, tvTransfersBadge;
    private UiMotion.SpringAnim navSlideSpring;
    private boolean navIndicatorPositioned = false;

    // Share tab views
    private ViewGroup shareContentContainer;
    private View topLogoBadge, cardServerHero, rowQuickActions, rowSecondarySend, rowNearbyHeader, nearbyEmptyCard, btnScanSubnet, ivScanIcon;
    private StatusPillView statusPill;
    private ObjectAnimator scanSpinAnim;
    private ServerState.Status lastRenderedStatus;
    private TextView tvServerStatus, tvServerSub, tvServerError, tvScanLabel;
    private Button btnToggleServer;
    private LinearLayout nearbyListContainer;
    private String lastNearbySignature = "";

    // Files tab views
    private TextView tvFilesHeader, tvFolderBreadcrumb, tvFilesEmpty;
    private View rowFolderBar;
    private Button btnAddFolder, btnFilesBackLocal, btnFolderUpload, btnFolderPaste;
    private LinearLayout filesListContainer;

    // Transfers tab views
    private TextView tvTransfersEmpty;
    private Button btnClearTransfers;
    private LinearLayout transfersListContainer;

    // State
    private DirectDropService service;
    private boolean bound;
    private int currentTab = TAB_SHARE;

    private String pendingSendUrl;
    private String pendingSendPeerName;

    private String localBrowsePath = "";
    private String remotePeerUrl;
    private String remotePeerName;
    private String remoteBrowsePath = "";
    private String remoteBrowsePassword = "";
    private int filesRenderGen = 0;

    private final AtomicBoolean transferRenderPending = new AtomicBoolean(false);
    private final Runnable transferRenderTask = () -> {
        transferRenderPending.set(false);
        if (isUiAlive()) renderTransfers();
    };

    private final Runnable nearbyPollTask = new Runnable() {
        @Override
        public void run() {
            if (service != null && currentTab == TAB_SHARE) {
                renderNearbyDevices(false);
            }
            mainHandler.postDelayed(this, 2500L);
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((DirectDropService.LocalBinder) binder).getService();
            bound = true;
            service.addListener(MainActivity.this);
            service.getTransferManager().addListener(MainActivity.this);
            renderNearbyDevices(true);
            renderTransfers();
            if (currentTab == TAB_FILES) refreshFilesTab();
            for (DirectTransferManager.TransferItem pending : service.getTransferManager().getPendingOffersSnapshot()) {
                showIncomingOfferDialog(pending);
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
            bound = false;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        UiMotion.setupEdgeToEdge(this, findViewById(R.id.rootMain));

        bindViews();
        bindActions();
        initNavSpring();
        selectTab(TAB_SHARE, false);
        renderServerState(ServerState.starting());
        UiMotion.animateHomeEntrance(
                cardServerHero,
                findViewById(R.id.btnQuickSend),
                rowSecondarySend,
                rowNearbyHeader,
                nearbyEmptyCard
        );

        startServerService();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
        processShareIntent(getIntent());
    }

    private void bindViews() {
        tabShare = findViewById(R.id.tabShare);
        tabFiles = findViewById(R.id.tabFiles);
        tabTransfers = findViewById(R.id.tabTransfers);

        bottomNav = findViewById(R.id.bottomNav);
        navSlidingIndicator = findViewById(R.id.navSlidingIndicator);
        navShare = findViewById(R.id.navShare);
        navFiles = findViewById(R.id.navFiles);
        navTransfers = findViewById(R.id.navTransfers);
        navShareIcon = findViewById(R.id.navShareIcon);
        navFilesIcon = findViewById(R.id.navFilesIcon);
        navTransfersIcon = findViewById(R.id.navTransfersIcon);
        navShareLabel = findViewById(R.id.navShareLabel);
        navFilesLabel = findViewById(R.id.navFilesLabel);
        navTransfersLabel = findViewById(R.id.navTransfersLabel);
        tvTransfersBadge = findViewById(R.id.tvTransfersBadge);

        topLogoBadge = findViewById(R.id.topLogoBadge);
        shareContentContainer = findViewById(R.id.shareContentContainer);
        cardServerHero = findViewById(R.id.cardServerHero);
        statusPill = findViewById(R.id.statusPill);
        tvServerStatus = findViewById(R.id.tvServerStatus);
        tvServerSub = findViewById(R.id.tvServerSub);
        tvServerError = findViewById(R.id.tvServerError);
        btnToggleServer = findViewById(R.id.btnToggleServer);
        rowQuickActions = findViewById(R.id.rowQuickActions);
        rowSecondarySend = findViewById(R.id.rowSecondarySend);
        rowNearbyHeader = findViewById(R.id.rowNearbyHeader);
        nearbyEmptyCard = findViewById(R.id.nearbyEmptyCard);
        nearbyListContainer = findViewById(R.id.nearbyListContainer);
        btnScanSubnet = findViewById(R.id.btnScanSubnet);
        ivScanIcon = findViewById(R.id.ivScanIcon);
        tvScanLabel = findViewById(R.id.tvScanLabel);

        tvFilesHeader = findViewById(R.id.tvFilesHeader);
        tvFolderBreadcrumb = findViewById(R.id.tvFolderBreadcrumb);
        tvFilesEmpty = findViewById(R.id.tvFilesEmpty);
        rowFolderBar = findViewById(R.id.rowFolderBar);
        btnAddFolder = findViewById(R.id.btnAddFolder);
        btnFilesBackLocal = findViewById(R.id.btnFilesBackLocal);
        btnFolderUpload = findViewById(R.id.btnFolderUpload);
        btnFolderPaste = findViewById(R.id.btnFolderPaste);
        filesListContainer = findViewById(R.id.filesListContainer);

        tvTransfersEmpty = findViewById(R.id.tvTransfersEmpty);
        btnClearTransfers = findViewById(R.id.btnClearTransfers);
        transfersListContainer = findViewById(R.id.transfersListContainer);
    }

    private void initNavSpring() {
        navSlideSpring = new UiMotion.SpringAnim(
                0f, UiMotion.STIFFNESS_NAV, UiMotion.DAMPING_NAV, 0.35f,
                (x, settled) -> navSlidingIndicator.setTranslationX(x)
        );
        bottomNav.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) > 0) {
                float targetX = calcNavIndicatorX(currentTab);
                if (!navIndicatorPositioned) {
                    navIndicatorPositioned = true;
                    navSlideSpring.setImmediate(targetX);
                } else {
                    navSlideSpring.animateTo(targetX, UiMotion.isReducedMotion(this));
                }
            }
        });
    }

    private float calcNavIndicatorX(int tab) {
        View targetNav = (tab == TAB_SHARE) ? navShare : (tab == TAB_FILES ? navFiles : navTransfers);
        float center = targetNav.getLeft() + targetNav.getWidth() * 0.5f;
        return Math.max(0f, center - navSlidingIndicator.getWidth() * 0.5f);
    }

    private void bindActions() {
        UiMotion.attachPressSpring(topLogoBadge);
        topLogoBadge.setOnClickListener(v -> UiMotion.popView(topLogoBadge));
        View topClients = findViewById(R.id.btnTopClients);
        View topSettings = findViewById(R.id.btnTopSettings);
        View topAbout = findViewById(R.id.btnTopAbout);
        UiMotion.attachPressSpring(topClients);
        UiMotion.attachPressSpring(topSettings);
        UiMotion.attachPressSpring(topAbout);
        topClients.setOnClickListener(v -> showClientsDialog());
        topSettings.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        topAbout.setOnClickListener(v -> startActivity(new Intent(this, AboutActivity.class)));

        navShare.setOnClickListener(v -> selectTab(TAB_SHARE, true));
        navFiles.setOnClickListener(v -> selectTab(TAB_FILES, true));
        navTransfers.setOnClickListener(v -> selectTab(TAB_TRANSFERS, true));

        UiMotion.attachPressSpring(btnToggleServer);
        btnToggleServer.setOnClickListener(v -> {
            ServerState cur = service != null ? service.getState() : ServerState.stopped();
            if (cur.status == ServerState.Status.RUNNING
                    || cur.status == ServerState.Status.STARTING
                    || cur.status == ServerState.Status.AWAIT_NETWORK) {
                stopServerService();
            } else {
                requestNotifAndStart();
            }
        });

        View btnCopy = findViewById(R.id.btnCopyUrl);
        View btnQr = findViewById(R.id.btnShowQr);
        View btnQuickSend = findViewById(R.id.btnQuickSend);
        View btnSendText = findViewById(R.id.btnSendText);
        View btnSendApps = findViewById(R.id.btnSendApps);
        View btnSendIp = findViewById(R.id.btnSendToIp);

        UiMotion.attachPressSpring(btnCopy);
        UiMotion.attachPressSpring(btnQr);
        UiMotion.attachPressSpring(btnQuickSend);
        UiMotion.attachPressSpring(btnSendText);
        UiMotion.attachPressSpring(btnSendApps);
        UiMotion.attachPressSpring(btnSendIp);
        UiMotion.attachPressSpring(btnScanSubnet);

        btnCopy.setOnClickListener(v -> {
            ServerState st = service != null ? service.getState() : null;
            if (st == null || st.status != ServerState.Status.RUNNING) return;
            copyToClipboard("DirectDrop Address", st.getLanUrl());
            toast(getString(R.string.url_copied));
        });

        btnQr.setOnClickListener(v -> {
            ServerState st = service != null ? service.getState() : null;
            if (st != null && st.status == ServerState.Status.RUNNING) showQrDialog(st.getLanUrl());
        });

        btnQuickSend.setOnClickListener(v -> {
            pendingSendUrl = null;
            pendingSendPeerName = null;
            launchMultiFilePicker(REQ_PICK_SEND_FILES);
        });

        btnSendText.setOnClickListener(v -> showSendTextDialog());
        btnSendApps.setOnClickListener(v -> showApkPickerDialog());
        btnSendIp.setOnClickListener(v -> showSendToIpDialog());

        btnScanSubnet.setOnClickListener(v -> {
            if (service == null || service.isScanningSubnet()) return;
            btnScanSubnet.setEnabled(false);
            tvScanLabel.setText("Scanning…");
            UiMotion.stopSpin(scanSpinAnim, ivScanIcon);
            scanSpinAnim = UiMotion.startSpin(ivScanIcon);
            toast(getString(R.string.scanning_subnet));
            service.triggerSubnetScan(() -> safeUi(() -> {
                btnScanSubnet.setEnabled(true);
                tvScanLabel.setText(R.string.btn_scan);
                UiMotion.stopSpin(scanSpinAnim, ivScanIcon);
                scanSpinAnim = null;
                renderNearbyDevices(true);
            }));
        });

        UiMotion.attachPressSpring(btnAddFolder);
        UiMotion.attachPressSpring(btnFilesBackLocal);
        UiMotion.attachPressSpring(btnFolderUpload);
        UiMotion.attachPressSpring(btnFolderPaste);
        UiMotion.attachPressSpring(btnClearTransfers);

        btnAddFolder.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(intent, REQ_PICK_FOLDER);
        });

        btnFilesBackLocal.setOnClickListener(v -> {
            remotePeerUrl = null; remotePeerName = null; remoteBrowsePath = ""; remoteBrowsePassword = "";
            refreshFilesTab();
        });

        findViewById(R.id.btnFolderUp).setOnClickListener(v -> navigateFolderUp());
        btnFolderUpload.setOnClickListener(v -> launchMultiFilePicker(REQ_PICK_UPLOAD_FILES));
        btnFolderPaste.setOnClickListener(v -> showPasteTextDialog());

        btnClearTransfers.setOnClickListener(v -> {
            if (service != null) service.getTransferManager().clearCompleted();
        });
    }

    private void selectTab(int tab, boolean animate) {
        int prev = currentTab;
        currentTab = tab;
        tabShare.setVisibility(tab == TAB_SHARE ? View.VISIBLE : View.GONE);
        tabFiles.setVisibility(tab == TAB_FILES ? View.VISIBLE : View.GONE);
        tabTransfers.setVisibility(tab == TAB_TRANSFERS ? View.VISIBLE : View.GONE);

        styleNavItem(navShareIcon, navShareLabel, tab == TAB_SHARE);
        styleNavItem(navFilesIcon, navFilesLabel, tab == TAB_FILES);
        styleNavItem(navTransfersIcon, navTransfersLabel, tab == TAB_TRANSFERS);

        if (navIndicatorPositioned) {
            navSlideSpring.animateTo(calcNavIndicatorX(tab), !animate || UiMotion.isReducedMotion(this));
        }
        if (animate && prev != tab) {
            View activeView = (tab == TAB_SHARE) ? tabShare : (tab == TAB_FILES ? tabFiles : tabTransfers);
            View activeIcon = (tab == TAB_SHARE) ? navShareIcon : (tab == TAB_FILES ? navFilesIcon : navTransfersIcon);
            UiMotion.animateTabEnter(activeView, tab > prev ? 1 : -1);
            UiMotion.popView(activeIcon);
            UiMotion.animateNavIndicatorStretch(navSlidingIndicator);
        }
        syncAmbientAnimations();

        if (tab == TAB_SHARE) renderNearbyDevices(false);
        else if (tab == TAB_FILES) refreshFilesTab();
        else if (tab == TAB_TRANSFERS) renderTransfers();
    }

    private void styleNavItem(ImageView icon, TextView label, boolean active) {
        icon.setImageTintList(ColorStateList.valueOf(getColor(
                active ? R.color.m3_on_secondary_container : R.color.m3_on_surface_variant)));
        label.setTextColor(getColor(active ? R.color.m3_on_surface : R.color.m3_on_surface_variant));
        label.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
    }

    private void launchMultiFilePicker(int reqCode) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(intent, reqCode);
    }

    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); processShareIntent(intent); }

    @Override
    protected void onResume() {
        super.onResume();
        UiMotion.invalidateMotionCache();
        syncAmbientAnimations();
    }

    @Override
    protected void onPause() {
        stopAmbientAnimations();
        super.onPause();
    }

    private void syncAmbientAnimations() {
        if (!isUiAlive() || statusPill == null) return;
        boolean onShare = (currentTab == TAB_SHARE);
        ServerState st = service != null ? service.getState() : ServerState.starting();
        if (onShare && st.status == ServerState.Status.RUNNING) {
            statusPill.setRotating(true, 1300L);
        } else if (onShare && (st.status == ServerState.Status.STARTING || st.status == ServerState.Status.AWAIT_NETWORK)) {
            statusPill.setRotating(true, 900L);
        } else {
            statusPill.setRotating(false, 1300L);
        }
    }

    private void stopAmbientAnimations() {
        if (statusPill != null) statusPill.stopAnim();
        UiMotion.stopSpin(scanSpinAnim, ivScanIcon);
        scanSpinAnim = null;
    }

    @Override
    protected void onStart() {
        super.onStart();
        bindService(new Intent(this, DirectDropService.class), connection, Context.BIND_AUTO_CREATE);
        mainHandler.removeCallbacks(nearbyPollTask);
        mainHandler.postDelayed(nearbyPollTask, 1200L);
        // Only refresh here if already bound; otherwise onServiceConnected() refreshes once bound
        if (bound && currentTab == TAB_FILES) refreshFilesTab();
    }

    @Override
    protected void onStop() {
        super.onStop();
        mainHandler.removeCallbacks(nearbyPollTask);
        mainHandler.removeCallbacks(transferRenderTask);
        transferRenderPending.set(false);
        if (service != null) {
            service.removeListener(this);
            service.getTransferManager().removeListener(this);
        }
        if (bound) {
            try { unbindService(connection); } catch (Exception ignored) {}
            bound = false;
        }
    }

    @Override
    protected void onDestroy() {
        stopAmbientAnimations();
        if (navSlideSpring != null) navSlideSpring.stop();
        if (isFinishing()) stopServerService();
        bg.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (currentTab == TAB_FILES) {
            if (remotePeerUrl != null) {
                if (!remoteBrowsePath.isEmpty()) { navigateFolderUp(); return; }
                remotePeerUrl = null; remotePeerName = null; refreshFilesTab(); return;
            }
            if (!localBrowsePath.isEmpty()) { navigateFolderUp(); return; }
        }
        if (currentTab != TAB_SHARE) { selectTab(TAB_SHARE, true); return; }
        super.onBackPressed();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIF && (service == null || service.getState().status == ServerState.Status.STOPPED)) {
            startServerService();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;

        if (requestCode == REQ_PICK_FOLDER && data.getData() != null) {
            Uri uri = data.getData();
            boolean added = PrefsStore.addSharedFolder(this, uri);
            if (added) {
                if (service != null) service.invalidateDriveCache();
                refreshFilesTab();
                List<PrefsStore.SharedFolderEntry> list = PrefsStore.getSharedFolders(this);
                String name = list.isEmpty() ? "folder" : list.get(list.size() - 1).name;
                toast(getString(R.string.folder_added, name));
            } else {
                toast(getString(R.string.folder_already_added));
            }
            return;
        }

        List<Uri> picked = extractPickedUris(data);
        if (picked.isEmpty()) return;
        if (requestCode == REQ_PICK_SEND_FILES) handlePickedSendFiles(picked);
        else if (requestCode == REQ_PICK_UPLOAD_FILES) handlePickedLocalUpload(picked);
    }

    private List<Uri> extractPickedUris(Intent data) {
        List<Uri> out = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) out.add(u);
            }
        } else if (data.getData() != null) {
            out.add(data.getData());
        }
        return out;
    }

    private interface PeerPickedAction {
        void onPeerChosen(String baseUrl, String peerName);
    }

    private void pickTargetPeerOrIp(String dialogTitle, PeerPickedAction action) {
        if (service == null) { toast("Starting service, try again"); return; }
        final List<LanRoomHub.NearbyHostInfo> peers = service.getNearbyDevicesSnapshot();
        if (peers.isEmpty()) {
            showIpInputForAction(dialogTitle, action);
            return;
        }
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        float dp = getResources().getDisplayMetrics().density;

        M3Dialog dlg = new M3Dialog(this)
                .setTitle(dialogTitle)
                .setView(body)
                .addAction(R.string.btn_send_to_ip, M3Dialog.Style.TONAL, d -> {
                    d.dismiss();
                    showIpInputForAction(dialogTitle, action);
                })
                .addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null);

        final Dialog shown = dlg.show();
        if (shown == null) return;

        for (int i = 0; i < peers.size(); i++) {
            final LanRoomHub.NearbyHostInfo p = peers.get(i);
            Button rowBtn = new Button(this);
            String sub = (p.os != null && !p.os.isEmpty()) ? p.os : p.ip;
            rowBtn.setText(p.name + "  ·  " + sub);
            rowBtn.setAllCaps(false);
            rowBtn.setTextSize(14f);
            rowBtn.setTypeface(null, Typeface.BOLD);
            rowBtn.setStateListAnimator(null);
            rowBtn.setBackgroundResource(R.drawable.bg_m3_btn_tonal);
            rowBtn.setTextColor(getColor(R.color.m3_on_secondary_container));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.round(46f * dp));
            if (i > 0) lp.topMargin = Math.round(8f * dp);
            rowBtn.setLayoutParams(lp);
            UiMotion.attachPressSpring(rowBtn);
            rowBtn.setOnClickListener(v -> {
                shown.dismiss();
                action.onPeerChosen(p.url, p.name);
            });
            body.addView(rowBtn);
        }
    }

    private void appendRecentPeersSection(LinearLayout wrap, Dialog[] dialogRef, PeerPickedAction onSelect) {
        List<PrefsStore.RecentPeer> recents = PrefsStore.getRecentPeers(this);
        if (recents.isEmpty()) return;
        float dp = getResources().getDisplayMetrics().density;
        TextView hdr = new TextView(this);
        hdr.setText("Recent devices");
        hdr.setTextColor(getColor(R.color.m3_on_surface_variant));
        hdr.setTextSize(12f);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = Math.round(12f * dp);
        hlp.bottomMargin = Math.round(6f * dp);
        hdr.setLayoutParams(hlp);
        wrap.addView(hdr);

        for (int i = 0; i < recents.size(); i++) {
            final PrefsStore.RecentPeer rp = recents.get(i);
            Button btn = new Button(this);
            String label = rp.name.equals(rp.url) ? rp.url : (rp.name + "  ·  " + rp.url.replaceFirst("^https?://", ""));
            btn.setText(label);
            btn.setAllCaps(false);
            btn.setTextSize(13f);
            btn.setTypeface(null, Typeface.BOLD);
            btn.setStateListAnimator(null);
            btn.setBackgroundResource(R.drawable.bg_m3_btn_tonal);
            btn.setTextColor(getColor(R.color.m3_on_secondary_container));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.round(42f * dp));
            if (i > 0) lp.topMargin = Math.round(6f * dp);
            btn.setLayoutParams(lp);
            UiMotion.attachPressSpring(btn);
            btn.setOnClickListener(v -> {
                if (dialogRef[0] != null) dialogRef[0].dismiss();
                onSelect.onPeerChosen(rp.url, rp.name);
            });
            wrap.addView(btn);
        }
    }

    private void showIpInputForAction(String title, PeerPickedAction action) {
        if (!isUiAlive()) return;
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        View view = getLayoutInflater().inflate(R.layout.dialog_input, wrap, false);
        EditText input = view.findViewById(R.id.etDialogInput);
        input.setHint(R.string.send_ip_hint);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        wrap.addView(view);

        final Dialog[] dlgRef = new Dialog[1];
        appendRecentPeersSection(wrap, dlgRef, action);

        dlgRef[0] = new M3Dialog(this)
                .setTitle(title)
                .setView(wrap)
                .addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction(R.string.btn_send, M3Dialog.Style.FILLED, d -> {
                    String raw = input.getText() != null ? input.getText().toString().trim() : "";
                    if (raw.isEmpty()) return;
                    d.dismiss();
                    String norm = DirectTransferManager.normalizeBaseUrl(raw);
                    PrefsStore.recordRecentPeer(this, raw, norm);
                    action.onPeerChosen(norm, raw);
                })
                .show();
    }

    private void handlePickedSendFiles(final List<Uri> uris) {
        if (service == null) { toast("Starting service, try again"); return; }
        if (pendingSendUrl != null) {
            String targetUrl = pendingSendUrl;
            String targetName = pendingSendPeerName != null ? pendingSendPeerName : targetUrl;
            pendingSendUrl = null;
            pendingSendPeerName = null;
            PrefsStore.recordRecentPeer(this, targetName, targetUrl);
            service.getTransferManager().sendUrisToPeer(targetUrl, targetName, uris);
            selectTab(TAB_TRANSFERS, true);
            return;
        }
        String title = "Send " + uris.size() + (uris.size() == 1 ? " file to" : " files to");
        pickTargetPeerOrIp(title, (url, name) -> {
            PrefsStore.recordRecentPeer(this, name, url);
            service.getTransferManager().sendUrisToPeer(url, name, uris);
            selectTab(TAB_TRANSFERS, true);
        });
    }

    private void showSendTextDialog() {
        if (!isUiAlive()) return;
        View view = getLayoutInflater().inflate(R.layout.dialog_input, null);
        EditText input = view.findViewById(R.id.etDialogInput);
        input.setHint(R.string.send_text_hint);
        input.setSingleLine(false);
        input.setMinLines(3);
        input.setMaxLines(6);

        new M3Dialog(this)
                .setTitle(R.string.send_text_title)
                .setView(view)
                .addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction(R.string.btn_paste_text, M3Dialog.Style.TONAL, d -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                        CharSequence clip = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                        if (clip != null && clip.length() > 0) {
                            input.setText(clip);
                            input.setSelection(input.length());
                            return;
                        }
                    }
                    toast("Clipboard is empty");
                })
                .addAction(R.string.btn_send, M3Dialog.Style.FILLED, d -> {
                    String txt = input.getText() != null ? input.getText().toString().trim() : "";
                    if (txt.isEmpty()) return;
                    d.dismiss();
                    pickTargetPeerOrIp("Send message to", (url, name) -> {
                        if (service != null) {
                            PrefsStore.recordRecentPeer(this, name, url);
                            service.getTransferManager().sendTextToPeer(url, name, txt);
                            selectTab(TAB_TRANSFERS, true);
                        }
                    });
                })
                .show();
    }

    private static final class InstalledAppItem {
        final String label;
        final String pkg;
        final File apkFile;
        InstalledAppItem(String label, String pkg, File apkFile) {
            this.label = label; this.pkg = pkg; this.apkFile = apkFile;
        }
    }

    /** Cherry-picked from LocalSend's apk_picker_page: pick any installed user app APK in one tap. */
    private void showApkPickerDialog() {
        if (!isUiAlive()) return;
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        EditText search = new EditText(this);
        search.setHint(R.string.search_apps_hint);
        search.setBackgroundResource(R.drawable.bg_m3_input);
        search.setTextColor(getColor(R.color.m3_on_surface));
        search.setHintTextColor(getColor(R.color.m3_outline));
        search.setTextSize(14f);
        search.setSingleLine(true);
        int p14 = Math.round(14f * dp);
        int p10 = Math.round(10f * dp);
        search.setPadding(p14, p10, p14, p10);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.bottomMargin = Math.round(10f * dp);
        search.setLayoutParams(slp);
        body.addView(search);

        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(listBox);

        TextView loading = new TextView(this);
        loading.setText("Loading installed apps…");
        loading.setTextColor(getColor(R.color.m3_on_surface_variant));
        loading.setPadding(p10, p10, p10, p10);
        listBox.addView(loading);

        final Dialog shown = new M3Dialog(this)
                .setTitle(R.string.pick_app_title)
                .setView(body)
                .addAction(R.string.close, M3Dialog.Style.OUTLINED, null)
                .show();
        if (shown == null) return;

        bg.execute(() -> {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            List<InstalledAppItem> userApps = new ArrayList<>();
            for (ApplicationInfo ai : apps) {
                if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                if (ai.publicSourceDir == null) continue;
                File apk = new File(ai.publicSourceDir);
                if (!apk.isFile()) continue;
                CharSequence lbl = pm.getApplicationLabel(ai);
                String name = lbl != null ? lbl.toString() : ai.packageName;
                userApps.add(new InstalledAppItem(name, ai.packageName, apk));
            }
            Collections.sort(userApps, (a, b) -> a.label.compareToIgnoreCase(b.label));

            safeUi(() -> {
                Runnable renderFilter = () -> {
                    String q = search.getText() != null ? search.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
                    listBox.removeAllViews();
                    int shownCount = 0;
                    for (final InstalledAppItem app : userApps) {
                        if (!q.isEmpty() && !app.label.toLowerCase(Locale.ROOT).contains(q)
                                && !app.pkg.toLowerCase(Locale.ROOT).contains(q)) continue;
                        if (shownCount >= 60) break;
                        shownCount++;
                        Button btn = new Button(this);
                        btn.setText(app.label + "  ·  " + UiMotion.formatBytes(app.apkFile.length()));
                        btn.setAllCaps(false);
                        btn.setTextSize(13.5f);
                        btn.setTypeface(null, Typeface.BOLD);
                        btn.setStateListAnimator(null);
                        btn.setBackgroundResource(R.drawable.bg_m3_card);
                        btn.setTextColor(getColor(R.color.m3_on_surface));
                        btn.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
                        btn.setPadding(p14, 0, p14, 0);
                        btn.setSingleLine(true);
                        btn.setEllipsize(android.text.TextUtils.TruncateAt.END);
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, Math.round(44f * dp));
                        lp.bottomMargin = Math.round(4f * dp);
                        btn.setLayoutParams(lp);
                        UiMotion.attachPressSpring(btn);
                        btn.setOnClickListener(v -> {
                            shown.dismiss();
                            pickTargetPeerOrIp("Send " + app.label + " to", (url, name) -> {
                                if (service != null) {
                                    service.getTransferManager().sendApkFileToPeer(url, name, app.apkFile, app.label);
                                    selectTab(TAB_TRANSFERS, true);
                                }
                            });
                        });
                        listBox.addView(btn);
                    }
                    if (shownCount == 0) {
                        TextView empty = new TextView(this);
                        empty.setText("No matching apps found.");
                        empty.setTextColor(getColor(R.color.m3_on_surface_variant));
                        empty.setPadding(p10, p10, p10, p10);
                        listBox.addView(empty);
                    }
                };
                renderFilter.run();
                search.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                    @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                    @Override public void afterTextChanged(Editable s) { renderFilter.run(); }
                });
            });
        });
    }

    private void handlePickedLocalUpload(final List<Uri> uris) {
        if (service == null || localBrowsePath.isEmpty()) return;
        final String destPath = localBrowsePath;
        toast("Copying " + uris.size() + " file(s)…");
        bg.execute(() -> {
            SafDriveManager drive = service.getDriveManager();
            int ok = 0;
            for (Uri u : uris) {
                String name = queryUriName(u);
                try (InputStream in = getContentResolver().openInputStream(u)) {
                    if (in != null && drive.uploadStream(destPath, name, in, -1L, false).savedName != null) ok++;
                } catch (Exception ignored) {}
            }
            final int saved = ok;
            safeUi(() -> { toast("Added " + saved + " file(s)"); refreshFilesTab(); });
        });
    }

    private String queryUriName(Uri uri) {
        if ("content".equals(uri.getScheme())) {
            try (android.database.Cursor c = getContentResolver().query(
                    uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
            } catch (Exception ignored) {}
        }
        String seg = uri.getLastPathSegment();
        return seg != null ? seg.substring(seg.lastIndexOf('/') + 1) : ("file_" + System.currentTimeMillis());
    }

    @Override public void onStateChanged(final ServerState state) { safeUi(() -> renderServerState(state)); }
    @Override public void onPendingClient(final ClientAccessManager.ClientRecord client) { safeUi(() -> showIpApprovalPrompt(client)); }
    @Override public void onFoldersChanged() { safeUi(this::refreshFilesTab); }
    @Override public void onTransfersUpdated() {
        if (transferRenderPending.compareAndSet(false, true)) {
            mainHandler.post(transferRenderTask);
        }
    }
    @Override public void onIncomingOffer(final DirectTransferManager.TransferItem offer) {
        safeUi(() -> {
            renderTransfers();
            showIncomingOfferDialog(offer);
        });
    }
    @Override public void onOfferDismissed(final String offerId) {
        safeUi(() -> {
            Dialog d = activeOfferDialogs.remove(offerId);
            if (d != null && d.isShowing()) {
                try { d.dismiss(); } catch (Exception ignored) {}
            }
        });
    }
    @Override public void onPinRequired(final DirectTransferManager.TransferItem item) {
        safeUi(() -> showEnterPinDialog(item));
    }

    private void requestNotifAndStart() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        } else {
            startServerService();
        }
    }

    private void startServerService() {
        Intent i = new Intent(this, DirectDropService.class).setAction(DirectDropService.ACTION_START);
        try { startForegroundService(i); }
        catch (Exception e) { try { startService(i); } catch (Exception ignored) {} }
    }

    private void stopServerService() {
        try { startService(new Intent(this, DirectDropService.class).setAction(DirectDropService.ACTION_STOP)); }
        catch (Exception e) { stopService(new Intent(this, DirectDropService.class)); }
    }

    private void renderServerState(ServerState st) {
        if (lastRenderedStatus != null && lastRenderedStatus != st.status) {
            UiMotion.animateLayoutChange(shareContentContainer);
        }
        lastRenderedStatus = st.status;
        int dotColor;
        switch (st.status) {
            case RUNNING:
                dotColor = getColor(R.color.dd_status_running);
                cardServerHero.setBackgroundResource(R.drawable.bg_m3_hero_active);
                tvServerStatus.setTextColor(getColor(R.color.m3_on_primary_container));
                tvServerStatus.setText(R.string.status_running);
                tvServerSub.setVisibility(View.GONE);
                tvServerError.setVisibility(View.GONE);
                rowQuickActions.setVisibility(View.VISIBLE);
                btnToggleServer.setText(R.string.btn_stop);
                break;
            case STARTING:
                dotColor = getColor(R.color.dd_status_warn);
                cardServerHero.setBackgroundResource(R.drawable.bg_m3_hero);
                tvServerStatus.setTextColor(getColor(R.color.m3_on_surface));
                tvServerStatus.setText(R.string.status_starting);
                tvServerSub.setVisibility(View.GONE);
                tvServerError.setVisibility(View.GONE);
                rowQuickActions.setVisibility(View.GONE);
                btnToggleServer.setText(R.string.btn_stop);
                break;
            case AWAIT_NETWORK:
                dotColor = getColor(R.color.dd_status_warn);
                cardServerHero.setBackgroundResource(R.drawable.bg_m3_hero);
                tvServerStatus.setTextColor(getColor(R.color.m3_on_surface));
                tvServerStatus.setText(R.string.status_waiting_network);
                tvServerSub.setText(R.string.status_stopped_hint);
                tvServerSub.setVisibility(View.VISIBLE);
                tvServerError.setVisibility(View.GONE);
                rowQuickActions.setVisibility(View.GONE);
                btnToggleServer.setText(R.string.btn_stop);
                break;
            case ERROR:
                dotColor = getColor(R.color.m3_error);
                cardServerHero.setBackgroundResource(R.drawable.bg_m3_hero);
                tvServerStatus.setTextColor(getColor(R.color.m3_on_surface));
                tvServerStatus.setText(R.string.status_stopped);
                tvServerSub.setVisibility(View.GONE);
                tvServerError.setText(st.errorMessage);
                tvServerError.setVisibility(View.VISIBLE);
                rowQuickActions.setVisibility(View.GONE);
                btnToggleServer.setText(R.string.btn_start);
                break;
            default:
                dotColor = getColor(R.color.dd_status_stopped);
                cardServerHero.setBackgroundResource(R.drawable.bg_m3_hero);
                tvServerStatus.setTextColor(getColor(R.color.m3_on_surface));
                tvServerStatus.setText(R.string.status_stopped);
                tvServerSub.setText(R.string.status_stopped_hint);
                tvServerSub.setVisibility(View.VISIBLE);
                tvServerError.setVisibility(View.GONE);
                rowQuickActions.setVisibility(View.GONE);
                btnToggleServer.setText(R.string.btn_start);
                break;
        }
        statusPill.setPillColor(dotColor);
        syncAmbientAnimations();
    }

    private void renderNearbyDevices(boolean force) {
        if (service == null) return;
        List<LanRoomHub.NearbyHostInfo> list = service.getNearbyDevicesSnapshot();
        Set<String> trustedIds = PrefsStore.getTrustedDeviceIds(this);

        StringBuilder sig = new StringBuilder();
        for (LanRoomHub.NearbyHostInfo d : list) {
            sig.append(d.deviceId).append('|').append(d.name).append('|').append(d.ip).append('|')
                    .append(trustedIds.contains(d.deviceId)).append(';');
        }
        String nextSig = sig.toString();
        if (!force && nextSig.equals(lastNearbySignature)) return;
        lastNearbySignature = nextSig;

        UiMotion.animateLayoutChange(shareContentContainer);
        nearbyEmptyCard.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
        syncAmbientAnimations();
        nearbyListContainer.removeAllViews();
        LayoutInflater inf = LayoutInflater.from(this);
        for (int i = 0; i < list.size(); i++) {
            final LanRoomHub.NearbyHostInfo dev = list.get(i);
            final boolean isTrusted = trustedIds.contains(dev.deviceId);
            View row = inf.inflate(R.layout.item_nearby_device, nearbyListContainer, false);
            applyGroupShape(row, i, list.size());
            boolean isMobile = dev.os != null && dev.os.toLowerCase(Locale.ROOT).contains("android");
            ((ImageView) row.findViewById(R.id.ivDeviceIcon))
                    .setImageResource(isMobile ? R.drawable.ic_device_phone : R.drawable.ic_device_pc);
            ((TextView) row.findViewById(R.id.tvDeviceName)).setText(dev.name);
            String osLabel = (dev.os != null && !dev.os.isEmpty()) ? dev.os : "LAN";
            ((TextView) row.findViewById(R.id.tvDeviceMeta)).setText(
                    isTrusted ? (osLabel + " · Trusted") : osLabel);

            ImageButton trustBtn = row.findViewById(R.id.btnDeviceTrust);
            if (dev.deviceId != null && !dev.deviceId.isEmpty()) {
                trustBtn.setVisibility(View.VISIBLE);
                trustBtn.setImageResource(isTrusted ? R.drawable.ic_star : R.drawable.ic_star_outline);
                UiMotion.attachPressSpring(trustBtn);
                trustBtn.setOnClickListener(v -> {
                    boolean now = PrefsStore.toggleTrustedDevice(this, dev.deviceId);
                    toast(getString(now ? R.string.device_trusted : R.string.device_untrusted));
                    renderNearbyDevices(true);
                });
            } else {
                trustBtn.setVisibility(View.GONE);
            }

            Button btnBrowse = row.findViewById(R.id.btnDeviceBrowse);
            Button btnSend = row.findViewById(R.id.btnDeviceSend);
            UiMotion.attachPressSpring(btnBrowse);
            UiMotion.attachPressSpring(btnSend);

            btnBrowse.setOnClickListener(v -> {
                PrefsStore.recordRecentPeer(this, dev.name, dev.url);
                remotePeerUrl = dev.url;
                remotePeerName = dev.name;
                remoteBrowsePath = "";
                remoteBrowsePassword = "";
                selectTab(TAB_FILES, true);
            });

            btnSend.setOnClickListener(v -> {
                pendingSendUrl = dev.url;
                pendingSendPeerName = dev.name;
                launchMultiFilePicker(REQ_PICK_SEND_FILES);
            });

            nearbyListContainer.addView(row);
            UiMotion.animateListStagger(row, i);
        }
    }

    private void refreshFilesTab() {
        if (remotePeerUrl != null) renderRemoteFiles();
        else renderLocalFiles();
    }

    private void renderLocalFiles() {
        final int gen = ++filesRenderGen;
        tvFilesHeader.setText(R.string.files_title_local);
        btnAddFolder.setVisibility(View.VISIBLE);
        btnFilesBackLocal.setVisibility(View.GONE);

        if (localBrowsePath.isEmpty()) {
            rowFolderBar.setVisibility(View.GONE);
            List<PrefsStore.SharedFolderEntry> roots = PrefsStore.getSharedFolders(this);
            tvFilesEmpty.setText(R.string.empty_shared_folders);
            tvFilesEmpty.setVisibility(roots.isEmpty() ? View.VISIBLE : View.GONE);
            filesListContainer.removeAllViews();
            LayoutInflater inf = LayoutInflater.from(this);
            for (int i = 0; i < roots.size(); i++) {
                final PrefsStore.SharedFolderEntry entry = roots.get(i);
                View row = inf.inflate(R.layout.item_file_entry, filesListContainer, false);
                applyGroupShape(row, i, roots.size());
                ((ImageView) row.findViewById(R.id.ivEntryIcon)).setImageResource(R.drawable.ic_folder);
                ((TextView) row.findViewById(R.id.tvEntryName)).setText(entry.name);
                ((TextView) row.findViewById(R.id.tvEntryMeta)).setText(entry.displayPath);
                row.setOnClickListener(v -> { localBrowsePath = entry.name; renderLocalFiles(); });
                ImageButton rm = row.findViewById(R.id.btnEntryAction);
                rm.setImageResource(R.drawable.ic_delete);
                rm.setOnClickListener(v -> {
                    PrefsStore.removeSharedFolder(this, entry.uri);
                    if (service != null) service.invalidateDriveCache();
                    renderLocalFiles();
                    toast(getString(R.string.folder_removed, entry.name));
                });
                filesListContainer.addView(row);
                UiMotion.animateListStagger(row, i);
            }
            return;
        }

        rowFolderBar.setVisibility(View.VISIBLE);
        tvFolderBreadcrumb.setText(localBrowsePath);
        boolean ro = PrefsStore.isReadOnly(this);
        btnFolderUpload.setVisibility(ro ? View.GONE : View.VISIBLE);
        btnFolderPaste.setVisibility(ro ? View.GONE : View.VISIBLE);

        final String targetPath = localBrowsePath;
        bg.execute(() -> {
            SafDriveManager drive = service != null ? service.getDriveManager() : new SafDriveManager(this);
            SafDriveManager.ResolvedEntry res = drive.resolvePath(targetPath);
            if (res == null || !res.item.isDirectory) {
                safeUi(() -> { localBrowsePath = ""; renderLocalFiles(); });
                return;
            }
            List<SafDriveManager.SafItem> sorted = new ArrayList<>(drive.listChildren(res.item.uri, false));
            sorted.sort((a, b) -> (a.isDirectory != b.isDirectory) ? (a.isDirectory ? -1 : 1) : a.name.compareToIgnoreCase(b.name));
            safeUi(() -> {
                if (gen != filesRenderGen || remotePeerUrl != null || !targetPath.equals(localBrowsePath)) return;
                tvFilesEmpty.setText(R.string.empty_folder);
                tvFilesEmpty.setVisibility(sorted.isEmpty() ? View.VISIBLE : View.GONE);
                filesListContainer.removeAllViews();
                LayoutInflater inf = LayoutInflater.from(this);
                for (int i = 0; i < sorted.size(); i++) {
                    final SafDriveManager.SafItem item = sorted.get(i);
                    final String itemVpath = targetPath + "/" + item.name;
                    View row = inf.inflate(R.layout.item_file_entry, filesListContainer, false);
                    applyGroupShape(row, i, sorted.size());
                    ((ImageView) row.findViewById(R.id.ivEntryIcon)).setImageResource(iconForName(item.name, item.isDirectory));
                    ((TextView) row.findViewById(R.id.tvEntryName)).setText(item.name);
                    ((TextView) row.findViewById(R.id.tvEntryMeta)).setText(item.isDirectory ? "Folder" : UiMotion.formatBytes(item.size));
                    row.setOnClickListener(v -> {
                        if (item.isDirectory) {
                            localBrowsePath = itemVpath;
                            renderLocalFiles();
                        } else if (PreviewSupport.isPreviewable(item.name, item.mimeType)) {
                            openLocalPreview(sorted, item);
                        } else {
                            openUriExternally(item.uri, item.name, item.mimeType);
                        }
                    });
                    ImageButton delBtn = row.findViewById(R.id.btnEntryAction);
                    delBtn.setVisibility(ro ? View.GONE : View.VISIBLE);
                    delBtn.setImageResource(R.drawable.ic_delete);
                    delBtn.setOnClickListener(v -> confirmLocalDelete(itemVpath, item.name));
                    filesListContainer.addView(row);
                }
            });
        });
    }

    private void renderRemoteFiles() {
        final int gen = ++filesRenderGen;
        tvFilesHeader.setText(getString(R.string.files_title_remote, remotePeerName));
        btnAddFolder.setVisibility(View.GONE);
        btnFilesBackLocal.setVisibility(View.VISIBLE);
        rowFolderBar.setVisibility(remoteBrowsePath.isEmpty() ? View.GONE : View.VISIBLE);
        tvFolderBreadcrumb.setText(remoteBrowsePath);
        btnFolderUpload.setVisibility(View.GONE);
        btnFolderPaste.setVisibility(View.GONE);

        if (service == null) return;
        final String url = remotePeerUrl;
        final String peerName = remotePeerName;
        final String path = remoteBrowsePath;
        final String pw = remoteBrowsePassword;
        tvFilesEmpty.setText("Loading files…");
        tvFilesEmpty.setVisibility(View.VISIBLE);
        filesListContainer.removeAllViews();

        bg.execute(() -> {
            final DirectTransferManager.RemoteListing listing = service.getTransferManager().fetchRemoteFiles(url, path, pw);
            safeUi(() -> {
                if (gen != filesRenderGen || !url.equals(remotePeerUrl) || !path.equals(remoteBrowsePath)) return;
                filesListContainer.removeAllViews();
                if (listing.error != null) {
                    tvFilesEmpty.setText(listing.error);
                    tvFilesEmpty.setVisibility(View.VISIBLE);
                    if (listing.error.toLowerCase(Locale.ROOT).contains("password")) {
                        promptRemoteFolderPassword();
                    }
                    return;
                }
                tvFilesEmpty.setText(R.string.empty_folder);
                tvFilesEmpty.setVisibility(listing.entries.isEmpty() ? View.VISIBLE : View.GONE);
                LayoutInflater inf = LayoutInflater.from(this);
                for (int i = 0; i < listing.entries.size(); i++) {
                    final DirectTransferManager.RemoteEntry e = listing.entries.get(i);
                    boolean isDir = "folder".equals(e.kind);
                    View row = inf.inflate(R.layout.item_file_entry, filesListContainer, false);
                    applyGroupShape(row, i, listing.entries.size());
                    ((ImageView) row.findViewById(R.id.ivEntryIcon)).setImageResource(iconForName(e.name, isDir));
                    ((TextView) row.findViewById(R.id.tvEntryName)).setText(e.name);
                    ((TextView) row.findViewById(R.id.tvEntryMeta)).setText(isDir ? "Folder" : UiMotion.formatBytes(e.size));
                    ImageButton actBtn = row.findViewById(R.id.btnEntryAction);
                    if (isDir) {
                        actBtn.setVisibility(View.GONE);
                        row.setOnClickListener(v -> { remoteBrowsePath = e.path; renderRemoteFiles(); });
                    } else {
                        PreviewSupport.Type pType = PreviewSupport.classify(e.name, e.mime);
                        boolean previewable = pType != PreviewSupport.Type.NONE;
                        if (previewable && pType != PreviewSupport.Type.VIDEO) {
                            ((TextView) row.findViewById(R.id.tvEntryMeta)).setText(
                                    UiMotion.formatBytes(e.size) + " · Tap to preview");
                        }
                        View dsBtn = row.findViewById(R.id.btnEntryDirectStream);
                        if (pType == PreviewSupport.Type.VIDEO) {
                            dsBtn.setVisibility(View.VISIBLE);
                            UiMotion.attachPressSpring(dsBtn);
                            dsBtn.setOnClickListener(v -> launchRemoteDirectStream(url, peerName, e));
                        } else {
                            dsBtn.setVisibility(View.GONE);
                        }
                        actBtn.setVisibility(View.VISIBLE);
                        actBtn.setImageResource(R.drawable.ic_download);
                        View.OnClickListener dlClick = v -> {
                            service.getTransferManager().downloadRemoteFile(url, peerName, e, remoteBrowsePassword);
                            selectTab(TAB_TRANSFERS, true);
                        };
                        actBtn.setOnClickListener(dlClick);
                        if (previewable) {
                            row.setOnClickListener(v -> openRemotePreview(url, peerName, listing.entries, e));
                        } else {
                            row.setOnClickListener(dlClick);
                        }
                    }
                    filesListContainer.addView(row);
                }
            });
        });
    }

    private void navigateFolderUp() {
        if (remotePeerUrl != null) {
            int slash = remoteBrowsePath.lastIndexOf('/');
            remoteBrowsePath = slash > 0 ? remoteBrowsePath.substring(0, slash) : "";
            renderRemoteFiles();
        } else {
            int slash = localBrowsePath.lastIndexOf('/');
            localBrowsePath = slash > 0 ? localBrowsePath.substring(0, slash) : "";
            renderLocalFiles();
        }
    }

    private void promptRemoteFolderPassword() {
        if (!isUiAlive()) return;
        View view = getLayoutInflater().inflate(R.layout.dialog_input, null);
        EditText input = view.findViewById(R.id.etDialogInput);
        input.setHint("Shared folder password");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        new M3Dialog(this)
                .setTitle("Password Required")
                .setMessage("Enter the shared folder password for " + remotePeerName)
                .setView(view)
                .addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction("Unlock", M3Dialog.Style.FILLED, d -> {
                    remoteBrowsePassword = input.getText() != null ? input.getText().toString() : "";
                    d.dismiss();
                    renderRemoteFiles();
                })
                .show();
    }

    private void confirmLocalDelete(final String vpath, final String name) {
        if (!isUiAlive()) return;
        new M3Dialog(this)
                .setTitle("Delete " + name + "?")
                .addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction(R.string.delete, M3Dialog.Style.ERROR, d -> {
                    d.dismiss();
                    bg.execute(() -> {
                        SafDriveManager drive = service != null ? service.getDriveManager() : new SafDriveManager(this);
                        List<String> list = new ArrayList<>();
                        list.add(vpath);
                        SafDriveManager.DeleteResult r = drive.deletePaths(list);
                        safeUi(() -> { toast(r.deleted > 0 ? ("Deleted " + name) : "Could not delete"); renderLocalFiles(); });
                    });
                })
                .show();
    }

    private void renderTransfers() {
        if (service == null) return;
        final DirectTransferManager mgr = service.getTransferManager();
        List<DirectTransferManager.TransferItem> list = mgr.getTransfersSnapshot();
        int active = mgr.getActiveCount();
        tvTransfersBadge.setVisibility(active > 0 ? View.VISIBLE : View.GONE);
        if (active > 0) tvTransfersBadge.setText(String.valueOf(Math.min(99, active)));

        boolean hasCompleted = false;
        Set<String> presentIds = new HashSet<>();
        for (DirectTransferManager.TransferItem t : list) {
            presentIds.add(t.id);
            if (t.state == DirectTransferManager.TransferItem.State.DONE
                    || t.state == DirectTransferManager.TransferItem.State.DECLINED
                    || t.state == DirectTransferManager.TransferItem.State.CANCELED
                    || t.state == DirectTransferManager.TransferItem.State.FAILED) {
                hasCompleted = true;
            }
        }
        btnClearTransfers.setVisibility(hasCompleted ? View.VISIBLE : View.GONE);
        tvTransfersEmpty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);

        // Remove stale views that were cleared
        Iterator<Map.Entry<String, View>> it = transferCardViews.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, View> e = it.next();
            if (!presentIds.contains(e.getKey())) {
                transfersListContainer.removeView(e.getValue());
                it.remove();
            }
        }

        LayoutInflater inf = LayoutInflater.from(this);
        for (int i = 0; i < list.size(); i++) {
            final DirectTransferManager.TransferItem t = list.get(i);
            View card = transferCardViews.get(t.id);
            if (card == null) {
                card = inf.inflate(R.layout.item_transfer_card, transfersListContainer, false);
                TransferCardHolder holder = new TransferCardHolder(card);
                card.setTag(holder);
                transferCardViews.put(t.id, card);
                transfersListContainer.addView(card, Math.min(i, transfersListContainer.getChildCount()));
                UiMotion.attachPressSpring(holder.copyBtn);
                UiMotion.attachPressSpring(holder.openBtn);
                UiMotion.attachPressSpring(holder.retryBtn);
                UiMotion.attachPressSpring(holder.cancelBtn);
                UiMotion.attachPressSpring(holder.acceptBtn);
                UiMotion.attachPressSpring(holder.declineBtn);
            }
            bindTransferCard(card, t, mgr);
        }
    }

    private static final class TransferCardHolder {
        final ImageView dirIcon;
        final TextView tvName;
        final TextView tvStatus;
        final ProgressBar pb;
        final View approvalRow;
        final Button acceptBtn;
        final Button declineBtn;
        final Button copyBtn;
        final Button openBtn;
        final Button retryBtn;
        final Button cancelBtn;
        int lastIconRes = 0;
        DirectTransferManager.TransferItem.State lastState;
        String lastTitle = "";
        String lastStatus = "";

        TransferCardHolder(View card) {
            dirIcon = card.findViewById(R.id.ivTransferDir);
            tvName = card.findViewById(R.id.tvTransferName);
            tvStatus = card.findViewById(R.id.tvTransferStatus);
            pb = card.findViewById(R.id.pbTransfer);
            approvalRow = card.findViewById(R.id.rowApproval);
            acceptBtn = card.findViewById(R.id.btnAcceptOffer);
            declineBtn = card.findViewById(R.id.btnDeclineOffer);
            copyBtn = card.findViewById(R.id.btnTransferCopy);
            openBtn = card.findViewById(R.id.btnTransferOpen);
            retryBtn = card.findViewById(R.id.btnTransferRetry);
            cancelBtn = card.findViewById(R.id.btnTransferCancel);
        }
    }

    private void bindTransferCard(View card, final DirectTransferManager.TransferItem t, final DirectTransferManager mgr) {
        TransferCardHolder h = (TransferCardHolder) card.getTag();
        if (h == null) {
            h = new TransferCardHolder(card);
            card.setTag(h);
        }

        int iconRes;
        if (t.state == DirectTransferManager.TransferItem.State.DONE) {
            iconRes = t.isTextTransfer ? R.drawable.ic_text : R.drawable.ic_check;
        } else {
            iconRes = t.direction == DirectTransferManager.TransferItem.Direction.OUTGOING
                    ? R.drawable.ic_upload : R.drawable.ic_download;
        }
        if (h.lastIconRes != iconRes) {
            h.lastIconRes = iconRes;
            h.dirIcon.setImageResource(iconRes);
        }

        String title = t.getDisplayTitle();
        if (!title.equals(h.lastTitle)) {
            h.lastTitle = title;
            h.tvName.setText(title);
        }

        StringBuilder sub = new StringBuilder(96);
        sub.append(t.peerName);
        boolean activeTx = t.state == DirectTransferManager.TransferItem.State.TRANSFERRING;
        if (!t.isTextTransfer && t.totalBytes > 0L) {
            if (activeTx && t.transferredBytes > 0L && t.transferredBytes < t.totalBytes) {
                sub.append(" · ").append(UiMotion.formatBytes(t.transferredBytes))
                        .append(" / ").append(UiMotion.formatBytes(t.totalBytes));
            } else {
                sub.append(" · ").append(UiMotion.formatBytes(t.totalBytes));
            }
        }
        if (activeTx && t.speedBps > 0L) {
            sub.append(" · ").append(UiMotion.formatSpeed(t.speedBps));
            String eta = UiMotion.formatEta(t.totalBytes - t.transferredBytes, t.speedBps);
            if (!eta.isEmpty()) sub.append(" · ").append(eta);
        }
        if (t.message != null && !t.message.isEmpty()) sub.append(" · ").append(t.message);
        String statusStr = sub.toString();
        if (!statusStr.equals(h.lastStatus)) {
            h.lastStatus = statusStr;
            h.tvStatus.setText(statusStr);
        }

        if (t.state == DirectTransferManager.TransferItem.State.TRANSFERRING) {
            if (h.pb.getVisibility() != View.VISIBLE) h.pb.setVisibility(View.VISIBLE);
            boolean indet = t.totalBytes <= 0L;
            if (h.pb.isIndeterminate() != indet) h.pb.setIndeterminate(indet);
            if (!indet) UiMotion.animateProgress(h.pb, t.getProgressThousand());
        } else if (h.pb.getVisibility() != View.GONE) {
            h.pb.setVisibility(View.GONE);
        }

        // Only rebind action buttons & visibility when transfer state changes
        if (h.lastState == t.state) return;
        h.lastState = t.state;

        if (t.state == DirectTransferManager.TransferItem.State.PENDING_APPROVAL) {
            h.approvalRow.setVisibility(View.VISIBLE);
            h.acceptBtn.setOnClickListener(v -> mgr.respondToOffer(t.id, true));
            h.declineBtn.setOnClickListener(v -> mgr.respondToOffer(t.id, false));
        } else {
            h.approvalRow.setVisibility(View.GONE);
        }

        if (t.state == DirectTransferManager.TransferItem.State.DONE && t.isTextTransfer && t.receivedText != null) {
            h.copyBtn.setVisibility(View.VISIBLE);
            h.copyBtn.setOnClickListener(v -> {
                copyToClipboard("DirectDrop Message", t.receivedText);
                toast(getString(R.string.text_copied));
            });
            String trimmed = t.receivedText.trim();
            boolean isUrl = trimmed.startsWith("http://") || trimmed.startsWith("https://");
            if (isUrl) {
                h.openBtn.setVisibility(View.VISIBLE);
                h.openBtn.setText(R.string.btn_open_link);
                h.openBtn.setOnClickListener(v -> {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(trimmed))); }
                    catch (Exception ignored) {}
                });
            } else {
                h.openBtn.setVisibility(View.GONE);
            }
        } else {
            h.copyBtn.setVisibility(View.GONE);
            if (t.state == DirectTransferManager.TransferItem.State.DONE && t.lastSavedUri != null) {
                h.openBtn.setVisibility(View.VISIBLE);
                h.openBtn.setText(R.string.btn_open);
                h.openBtn.setOnClickListener(v -> openUriExternally(t.lastSavedUri, t.lastSavedName, t.lastSavedMime));
            } else {
                h.openBtn.setVisibility(View.GONE);
            }
        }

        if (t.canRetry()) {
            h.retryBtn.setVisibility(View.VISIBLE);
            h.retryBtn.setOnClickListener(v -> mgr.retryTransfer(t.id));
        } else {
            h.retryBtn.setVisibility(View.GONE);
        }

        if (t.state == DirectTransferManager.TransferItem.State.TRANSFERRING) {
            h.cancelBtn.setVisibility(View.VISIBLE);
            h.cancelBtn.setOnClickListener(v -> mgr.cancelTransfer(t.id, true));
        } else {
            h.cancelBtn.setVisibility(View.GONE);
        }
    }

    private void showIncomingOfferDialog(final DirectTransferManager.TransferItem offer) {
        if (!isUiAlive() || activeOfferDialogs.containsKey(offer.id)) return;

        View body = getLayoutInflater().inflate(R.layout.dialog_incoming_offer, null);
        ((TextView) body.findViewById(R.id.tvOfferSenderName)).setText(offer.peerName);
        TextView tvSummary = body.findViewById(R.id.tvOfferSummary);
        TextView tvTextPreview = body.findViewById(R.id.tvOfferTextPreview);
        LinearLayout filesBox = body.findViewById(R.id.offerFilesContainer);

        final List<Integer> selectedIndices = new ArrayList<>();
        final M3Dialog[] dialogRef = new M3Dialog[1];

        if (offer.isTextTransfer) {
            tvSummary.setText("Encrypted message");
            tvTextPreview.setVisibility(View.VISIBLE);
            tvTextPreview.setText(offer.receivedText != null ? offer.receivedText : "(encrypted text)");
            filesBox.setVisibility(View.GONE);
            selectedIndices.add(0);
        } else {
            int count = offer.files.size();
            tvSummary.setText("Encrypted · " + count + (count == 1 ? " file · " : " files · ")
                    + UiMotion.formatBytes(offer.totalBytes));
            tvTextPreview.setVisibility(View.GONE);
            filesBox.setVisibility(View.VISIBLE);

            boolean multi = count > 1;
            LayoutInflater inf = LayoutInflater.from(this);
            for (int i = 0; i < count; i++) {
                final int fileIdx = i;
                final DirectTransferManager.FileSpec fs = offer.files.get(i);
                selectedIndices.add(fileIdx);

                View row = inf.inflate(R.layout.item_offer_file, filesBox, false);
                applyGroupShape(row, i, count);
                ((ImageView) row.findViewById(R.id.ivOfferFileIcon)).setImageResource(iconForName(fs.name, false));
                ((TextView) row.findViewById(R.id.tvOfferFileName)).setText(fs.name);
                ((TextView) row.findViewById(R.id.tvOfferFileMeta)).setText(UiMotion.formatBytes(fs.size));

                CheckBox cb = row.findViewById(R.id.cbOfferFile);
                if (multi) {
                    cb.setVisibility(View.VISIBLE);
                    cb.setChecked(true);
                    Runnable syncBtn = () -> {
                        if (dialogRef[0] == null) return;
                        Button accBtn = dialogRef[0].getActionButton(1);
                        if (accBtn != null) {
                            accBtn.setEnabled(!selectedIndices.isEmpty());
                            accBtn.setText(selectedIndices.size() == count
                                    ? getString(R.string.action_accept)
                                    : (getString(R.string.action_accept) + " (" + selectedIndices.size() + ")"));
                        }
                    };
                    cb.setOnCheckedChangeListener((b, checked) -> {
                        if (checked) { if (!selectedIndices.contains(fileIdx)) selectedIndices.add(fileIdx); }
                        else selectedIndices.remove(Integer.valueOf(fileIdx));
                        syncBtn.run();
                    });
                    row.setOnClickListener(v -> cb.toggle());
                } else {
                    cb.setVisibility(View.GONE);
                }
                filesBox.addView(row);
            }
        }

        M3Dialog builder = new M3Dialog(this)
                .setTitle(offer.isTextTransfer ? R.string.incoming_text_title : R.string.incoming_offer_title)
                .setView(body)
                .setCancelable(false)
                .addAction(R.string.action_decline, M3Dialog.Style.ERROR, d -> {
                    d.dismiss();
                    if (service != null) service.getTransferManager().respondToOffer(offer.id, false);
                })
                .addAction(R.string.action_accept, M3Dialog.Style.FILLED, d -> {
                    if (selectedIndices.isEmpty()) return;
                    d.dismiss();
                    if (service != null) service.getTransferManager().respondToOffer(offer.id, true, new ArrayList<>(selectedIndices));
                    selectTab(TAB_TRANSFERS, true);
                })
                .setOnDismiss(() -> activeOfferDialogs.remove(offer.id));
        dialogRef[0] = builder;

        Dialog shown = builder.show();
        if (shown != null) activeOfferDialogs.put(offer.id, shown);
    }

    private void showSendToIpDialog() {
        if (!isUiAlive()) return;
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        View view = getLayoutInflater().inflate(R.layout.dialog_input, wrap, false);
        EditText input = view.findViewById(R.id.etDialogInput);
        input.setHint(R.string.send_ip_hint);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        wrap.addView(view);

        final Dialog[] dlgRef = new Dialog[1];
        appendRecentPeersSection(wrap, dlgRef, (url, name) -> {
            pendingSendUrl = url;
            pendingSendPeerName = name;
            launchMultiFilePicker(REQ_PICK_SEND_FILES);
        });

        dlgRef[0] = new M3Dialog(this)
                .setTitle(R.string.send_ip_title)
                .setView(wrap)
                .addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction(R.string.btn_send_files, M3Dialog.Style.FILLED, d -> {
                    String raw = input.getText() != null ? input.getText().toString().trim() : "";
                    if (raw.isEmpty()) return;
                    d.dismiss();
                    String norm = DirectTransferManager.normalizeBaseUrl(raw);
                    PrefsStore.recordRecentPeer(this, raw, norm);
                    pendingSendUrl = norm;
                    pendingSendPeerName = raw;
                    launchMultiFilePicker(REQ_PICK_SEND_FILES);
                })
                .show();
    }

    private void showPasteTextDialog() {
        if (!isUiAlive() || service == null || localBrowsePath.isEmpty()) return;
        View view = getLayoutInflater().inflate(R.layout.dialog_input, null);
        EditText input = view.findViewById(R.id.etDialogInput);
        input.setHint(R.string.paste_dialog_hint);
        input.setSingleLine(false);
        input.setMinLines(3);

        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
            CharSequence txt = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
            if (txt != null) input.setText(txt);
        }

        final String dest = localBrowsePath;
        new M3Dialog(this)
                .setTitle(R.string.paste_dialog_title)
                .setView(view)
                .addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction(R.string.save, M3Dialog.Style.FILLED, d -> {
                    String val = input.getText() != null ? input.getText().toString() : "";
                    if (val.trim().isEmpty()) return;
                    d.dismiss();
                    bg.execute(() -> {
                        SafDriveManager.UploadResult r = service.getDriveManager().savePastedText(dest, val);
                        safeUi(() -> { toast(r.savedName != null ? ("Saved " + r.savedName) : "Could not save text"); renderLocalFiles(); });
                    });
                })
                .show();
    }

    private void showQrDialog(final String url) {
        if (!isUiAlive()) return;
        View view = getLayoutInflater().inflate(R.layout.dialog_qr, null);
        final ImageView iv = view.findViewById(R.id.ivQrCode);
        bg.execute(() -> {
            try {
                final Bitmap bmp = QrEncoder.renderBitmap(url, 512);
                safeUi(() -> iv.setImageBitmap(bmp));
            } catch (Exception ignored) {}
        });
        new M3Dialog(this)
                .setTitle(R.string.qr_dialog_title)
                .setView(view)
                .addAction(R.string.close, M3Dialog.Style.TONAL, null)
                .show();
    }

    private void showClientsDialog() {
        if (!isUiAlive()) return;
        View view = getLayoutInflater().inflate(R.layout.dialog_clients, null);
        final TextView emptyView = view.findViewById(R.id.tvClientsEmpty);
        final LinearLayout container = view.findViewById(R.id.clientsContainer);
        populateClients(emptyView, container);
        new M3Dialog(this)
                .setTitle(R.string.clients_dialog_title)
                .setView(view)
                .addAction(R.string.close, M3Dialog.Style.TONAL, null)
                .show();
    }

    private void populateClients(TextView emptyView, LinearLayout container) {
        List<ClientAccessManager.ClientRecord> clients = service != null ? service.getClientsSnapshot() : null;
        boolean empty = clients == null || clients.isEmpty();
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        container.removeAllViews();
        if (empty) return;
        for (final ClientAccessManager.ClientRecord c : clients) {
            View row = getLayoutInflater().inflate(R.layout.item_client_row, container, false);
            String tag = "pending".equals(c.status) ? " · Pending" : ("blocked".equals(c.status) ? " · Blocked" : "");
            ((TextView) row.findViewById(R.id.tvClientName)).setText(c.name + tag);
            ((TextView) row.findViewById(R.id.tvClientIp)).setText(c.ip);
            Button primaryBtn = row.findViewById(R.id.btnClientPrimary);
            Button blockBtn = row.findViewById(R.id.btnClientBlock);
            UiMotion.attachPressSpring(primaryBtn);
            UiMotion.attachPressSpring(blockBtn);

            if ("pending".equals(c.status) || "blocked".equals(c.status)) {
                primaryBtn.setVisibility(View.VISIBLE);
                primaryBtn.setText("pending".equals(c.status) ? R.string.action_allow : R.string.action_unblock);
                primaryBtn.setOnClickListener(v -> {
                    if (service != null) service.setClientAccess(c.ip, "allow");
                    populateClients(emptyView, container);
                });
            } else {
                primaryBtn.setVisibility(View.GONE);
            }

            blockBtn.setVisibility(!"blocked".equals(c.status) ? View.VISIBLE : View.GONE);
            blockBtn.setOnClickListener(v -> {
                if (service != null) service.setClientAccess(c.ip, "block");
                populateClients(emptyView, container);
            });
            container.addView(row);
        }
    }

    private void showIpApprovalPrompt(final ClientAccessManager.ClientRecord client) {
        if (!isUiAlive() || !activeIpDialogs.add(client.ip)) return;
        new M3Dialog(this)
                .setTitle(R.string.ip_request_title)
                .setMessage(getString(R.string.ip_request_message, client.name, client.ip))
                .addAction(R.string.action_block, M3Dialog.Style.ERROR, d -> {
                    d.dismiss();
                    if (service != null) service.setClientAccess(client.ip, "block");
                })
                .addAction(R.string.action_allow, M3Dialog.Style.FILLED, d -> {
                    d.dismiss();
                    if (service != null) service.setClientAccess(client.ip, "allow");
                })
                .setOnDismiss(() -> activeIpDialogs.remove(client.ip))
                .show();
    }

    private void processShareIntent(final Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)) return;
        bg.execute(() -> {
            final ShareIntentHelper.ShareResult res = ShareIntentHelper.handleShareIntent(this, intent);
            if (res == null) return;
            safeUi(() -> {
                if (res.folderName == null) toast(getString(R.string.share_no_folder));
                else if (res.savedTextName != null) {
                    if (service != null) service.invalidateDriveCache();
                    toast(getString(R.string.share_saved_text, res.savedTextName));
                } else if (res.savedCount > 0) {
                    if (service != null) service.invalidateDriveCache();
                    toast(getString(R.string.share_saved_files, res.savedCount, res.folderName));
                }
            });
        });
    }

    private void launchRemoteDirectStream(String baseUrl, String peerName, DirectTransferManager.RemoteEntry e) {
        String streamUrl;
        try {
            streamUrl = DirectTransferManager.normalizeBaseUrl(baseUrl)
                    + "/api/drive/stream?path=" + java.net.URLEncoder.encode(e.path, "UTF-8");
        } catch (Exception ex) {
            streamUrl = DirectTransferManager.normalizeBaseUrl(baseUrl) + "/api/drive/stream?path=" + e.path;
        }
        Intent i = new Intent(this, DirectStreamActivity.class);
        i.putExtra(DirectStreamActivity.EXTRA_STREAM_URL, streamUrl);
        i.putExtra(DirectStreamActivity.EXTRA_TITLE, e.name);
        i.putExtra(DirectStreamActivity.EXTRA_PEER_NAME, peerName);
        startActivity(i);
    }

    private void showEnterPinDialog(final DirectTransferManager.TransferItem item) {
        if (!isUiAlive()) return;
        View view = getLayoutInflater().inflate(R.layout.dialog_input, null);
        EditText input = view.findViewById(R.id.etDialogInput);
        input.setHint(R.string.setting_pin_hint);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);

        new M3Dialog(this)
                .setTitle(R.string.pin_prompt_title)
                .setMessage(getString(R.string.pin_prompt_msg, item.peerName))
                .setView(view)
                .addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction(R.string.btn_send, M3Dialog.Style.FILLED, d -> {
                    String pin = input.getText() != null ? input.getText().toString().trim() : "";
                    if (pin.isEmpty() || service == null) return;
                    d.dismiss();
                    service.getTransferManager().retryWithPin(item.id, pin);
                })
                .show();
    }

    private void openRemotePreview(String baseUrl, String peerName,
                                   List<DirectTransferManager.RemoteEntry> allEntries,
                                   DirectTransferManager.RemoteEntry clicked) {
        ArrayList<String> pNames = new ArrayList<>();
        ArrayList<String> pPaths = new ArrayList<>();
        ArrayList<String> pMimes = new ArrayList<>();
        List<Long> pSizes = new ArrayList<>();
        int startIdx = 0;

        for (DirectTransferManager.RemoteEntry e : allEntries) {
            if ("folder".equals(e.kind) || !PreviewSupport.isPreviewable(e.name, e.mime)) continue;
            if (e.path.equals(clicked.path)) startIdx = pNames.size();
            pNames.add(e.name);
            pPaths.add(e.path);
            pMimes.add(e.mime != null ? e.mime : "");
            pSizes.add(e.size);
        }
        if (pNames.isEmpty()) return;
        long[] szArr = new long[pSizes.size()];
        for (int i = 0; i < pSizes.size(); i++) szArr[i] = pSizes.get(i);

        Intent i = new Intent(this, PreviewActivity.class);
        i.putExtra(PreviewActivity.EXTRA_IS_REMOTE, true);
        i.putExtra(PreviewActivity.EXTRA_BASE_URL, baseUrl);
        i.putExtra(PreviewActivity.EXTRA_PEER_NAME, peerName);
        i.putStringArrayListExtra(PreviewActivity.EXTRA_NAMES, pNames);
        i.putStringArrayListExtra(PreviewActivity.EXTRA_PATHS, pPaths);
        i.putStringArrayListExtra(PreviewActivity.EXTRA_MIMES, pMimes);
        i.putExtra(PreviewActivity.EXTRA_SIZES, szArr);
        i.putExtra(PreviewActivity.EXTRA_START_INDEX, startIdx);
        startActivity(i);
    }

    private void openLocalPreview(List<SafDriveManager.SafItem> allItems, SafDriveManager.SafItem clicked) {
        ArrayList<String> pNames = new ArrayList<>();
        ArrayList<String> pPaths = new ArrayList<>();
        ArrayList<String> pMimes = new ArrayList<>();
        List<Long> pSizes = new ArrayList<>();
        int startIdx = 0;

        for (SafDriveManager.SafItem it : allItems) {
            if (it.isDirectory || !PreviewSupport.isPreviewable(it.name, it.mimeType)) continue;
            if (it.uri.equals(clicked.uri)) startIdx = pNames.size();
            pNames.add(it.name);
            pPaths.add(it.uri.toString());
            pMimes.add(it.mimeType != null ? it.mimeType : "");
            pSizes.add(it.size);
        }
        if (pNames.isEmpty()) return;
        long[] szArr = new long[pSizes.size()];
        for (int i = 0; i < pSizes.size(); i++) szArr[i] = pSizes.get(i);

        Intent i = new Intent(this, PreviewActivity.class);
        i.putExtra(PreviewActivity.EXTRA_IS_REMOTE, false);
        i.putStringArrayListExtra(PreviewActivity.EXTRA_NAMES, pNames);
        i.putStringArrayListExtra(PreviewActivity.EXTRA_PATHS, pPaths);
        i.putStringArrayListExtra(PreviewActivity.EXTRA_MIMES, pMimes);
        i.putExtra(PreviewActivity.EXTRA_SIZES, szArr);
        i.putExtra(PreviewActivity.EXTRA_START_INDEX, startIdx);
        startActivity(i);
    }

    private void openUriExternally(Uri uri, String fileName, String mime) {
        if (uri == null) return;
        if ("file".equalsIgnoreCase(uri.getScheme())) { toast("Saved at: " + uri.getPath()); return; }
        if (!FileOpener.openUri(this, uri, fileName, mime, getString(R.string.btn_open))) {
            toast("No app installed to open this file");
        }
    }

    private void copyToClipboard(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
    }

    private static void applyGroupShape(View row, int idx, int total) {
        if (total <= 1) row.setBackgroundResource(R.drawable.bg_m3_card);
        else if (idx == 0) row.setBackgroundResource(R.drawable.bg_m3_group_top);
        else if (idx == total - 1) row.setBackgroundResource(R.drawable.bg_m3_group_bot);
        else row.setBackgroundResource(R.drawable.bg_m3_group_mid);
    }

    private static int iconForName(String name, boolean isDir) {
        if (isDir) return R.drawable.ic_folder;
        PreviewSupport.Type t = PreviewSupport.classify(name, null);
        if (t == PreviewSupport.Type.AUDIO) return R.drawable.ic_audio;
        if (t == PreviewSupport.Type.PDF) return R.drawable.ic_pdf;
        if (t == PreviewSupport.Type.IMAGE || t == PreviewSupport.Type.VIDEO) return R.drawable.ic_media;
        return R.drawable.ic_file;
    }

    private boolean isUiAlive() { return !isFinishing() && !isDestroyed(); }
    private void safeUi(Runnable r) { runOnUiThread(() -> { if (isUiAlive()) r.run(); }); }
    private void toast(String msg) { if (isUiAlive()) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); }
}
