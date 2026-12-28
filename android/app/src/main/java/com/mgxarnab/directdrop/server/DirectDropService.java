package com.mgxarnab.directdrop.server;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Binder;
import android.os.Build;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.PowerManager;
import com.mgxarnab.directdrop.MainActivity;
import com.mgxarnab.directdrop.R;
import com.mgxarnab.directdrop.util.PrefsStore;
import java.net.BindException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class DirectDropService extends Service implements SharedPreferences.OnSharedPreferenceChangeListener {
    public static final String ACTION_START = "com.mgxarnab.directdrop.ACTION_START";
    public static final String ACTION_STOP = "com.mgxarnab.directdrop.ACTION_STOP";
    public static final String ACTION_RESTART = "com.mgxarnab.directdrop.ACTION_RESTART";
    private static final String CHANNEL_ID = "directdrop_server";
    private static final int NOTIF_ID = 1001;

    public interface ServiceListener {
        void onStateChanged(ServerState state);
        void onPendingClient(ClientAccessManager.ClientRecord client);
        void onFoldersChanged();
    }

    public final class LocalBinder extends Binder {
        public DirectDropService getService() {
            return DirectDropService.this;
        }
    }

    private final LocalBinder binder = new LocalBinder();
    private final CopyOnWriteArrayList<ServiceListener> listeners = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();

    private LanRoomHub hub;
    private SafDriveManager drive;
    private ClientAccessManager access;
    private DirectTransferManager directTransfers;
    private NetworkMonitor networkMonitor;
    private UdpDiscoveryDaemon udpDaemon;
    private DirectDropHttpServer httpServer;

    private volatile ServerState currentState = ServerState.stopped();
    private volatile boolean userRequestedRunning;
    private final Object perfLockGuard = new Object();
    private PowerManager.WakeLock transferWakeLock;
    private WifiManager.WifiLock transferWifiLock;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        hub = new LanRoomHub();
        drive = new SafDriveManager(getApplicationContext());
        directTransfers = new DirectTransferManager(getApplicationContext());
        directTransfers.setActiveTransferCallback(this::onActiveTransfersChanged);
        access = new ClientAccessManager(PrefsStore.isIpApproveEnabled(getApplicationContext()));
        access.setPendingListener(rec -> {
            for (ServiceListener l : listeners) l.onPendingClient(rec);
        });
        udpDaemon = new UdpDiscoveryDaemon(getApplicationContext(), hub);
        // Listen passively for nearby DirectDrop devices immediately so Share tab discovers them right away
        udpDaemon.startListenerOnly();

        networkMonitor = new NetworkMonitor(getApplicationContext(), newIp -> {
            if (!userRequestedRunning) return;
            ServerState cur = currentState;
            if (newIp == null) {
                if (cur.status == ServerState.Status.RUNNING) {
                    udpDaemon.startListenerOnly();
                    setState(ServerState.awaitNetwork());
                }
            } else if (cur.status == ServerState.Status.AWAIT_NETWORK
                    || (cur.status == ServerState.Status.RUNNING && !newIp.equals(cur.lanIp))) {
                worker.execute(this::startOrRestartInternal);
            }
        });
        networkMonitor.start();
        getSharedPreferences(PrefsStore.PREFS_NAME, MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(this);

        worker.scheduleWithFixedDelay(() -> {
            if (hub != null) hub.reapIdle();
        }, 15L, 15L, TimeUnit.SECONDS);

        // Poll network interfaces every 3s while active so Android Mobile Hotspot toggles are detected immediately
        worker.scheduleWithFixedDelay(() -> {
            if (userRequestedRunning && networkMonitor != null) {
                networkMonitor.refresh();
            }
        }, 3L, 3L, TimeUnit.SECONDS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            shutdownServerNow(false);
            return START_NOT_STICKY;
        }
        if (ACTION_RESTART.equals(action)) {
            userRequestedRunning = true;
            promoteForeground();
            worker.execute(this::startOrRestartInternal);
            return START_NOT_STICKY;
        }
        userRequestedRunning = true;
        promoteForeground();
        ServerState cur = currentState;
        if (httpServer == null || (cur.status != ServerState.Status.RUNNING && cur.status != ServerState.Status.STARTING)) {
            worker.execute(this::startOrRestartInternal);
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // App swiped away from Recents: immediately close server, UDP, and notification
        shutdownServerNow(true);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        shutdownServerNow(true);
    }

    private void shutdownServerNow(boolean stopAll) {
        userRequestedRunning = false;
        stopHttpInternal();
        if (!stopAll) {
            udpDaemon.startListenerOnly();
        }
        setState(ServerState.stopped());
        try { stopForeground(STOP_FOREGROUND_REMOVE); } catch (Exception ignored) {}
        stopSelf();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    public void addListener(ServiceListener l) {
        listeners.addIfAbsent(l);
        l.onStateChanged(currentState);
    }

    public void removeListener(ServiceListener l) {
        listeners.remove(l);
    }

    public ServerState getState() { return currentState; }
    public DirectTransferManager getTransferManager() { return directTransfers; }
    public SafDriveManager getDriveManager() { return drive; }
    public List<ClientAccessManager.ClientRecord> getClientsSnapshot() { return access.listSnapshot(); }

    public List<LanRoomHub.NearbyHostInfo> getNearbyDevicesSnapshot() {
        return hub.listNearbyHostsSnapshot(
                PrefsStore.getDeviceId(getApplicationContext()),
                NetworkMonitor.getAllLocalIpv4s()
        );
    }

    public void setClientAccess(String ip, String action) {
        access.setClientStatus(ip, action);
    }

    public void invalidateDriveCache() {
        drive.invalidateCache();
    }

    public boolean isScanningSubnet() {
        return udpDaemon != null && udpDaemon.isScanningSubnet();
    }

    public void triggerSubnetScan(Runnable onDone) {
        String ip = currentState.status == ServerState.Status.RUNNING ? currentState.lanIp : networkMonitor.refresh();
        int port = PrefsStore.getPort(getApplicationContext());
        if (udpDaemon != null) udpDaemon.scanSubnetAsync(ip, port, onDone);
        else if (onDone != null) onDone.run();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
        if (PrefsStore.KEY_IP_APPROVE.equals(key)) {
            access.setIpApprove(PrefsStore.isIpApproveEnabled(getApplicationContext()));
        } else if (PrefsStore.KEY_SHARED_FOLDERS.equals(key)) {
            drive.invalidateCache();
        } else if ((PrefsStore.KEY_PORT.equals(key) || PrefsStore.KEY_DEVICE_ALIAS.equals(key)
                || PrefsStore.KEY_IP_FILTER.equals(key) || PrefsStore.KEY_MULTICAST_GROUP.equals(key)
                || PrefsStore.KEY_ADVANCED_ENABLED.equals(key)) && userRequestedRunning) {
            worker.execute(this::startOrRestartInternal);
        }
    }

    private void startOrRestartInternal() {
        setState(ServerState.starting());
        stopHttpInternal();

        String lanIp = networkMonitor.refresh();
        if (lanIp == null) {
            setState(ServerState.awaitNetwork());
            return;
        }
        int port = PrefsStore.getPort(getApplicationContext());
        try {
            DirectDropHttpServer srv = new DirectDropHttpServer(
                    getApplicationContext(),
                    drive,
                    access,
                    directTransfers,
                    () -> {
                        String cur = networkMonitor.getCurrentIp();
                        return cur != null ? cur : lanIp;
                    },
                    port,
                    () -> {
                        for (ServiceListener l : listeners) l.onFoldersChanged();
                    }
            );
            srv.start();
            httpServer = srv;
            udpDaemon.start(lanIp, port, PrefsStore.getDeviceAlias(getApplicationContext()));
            setState(ServerState.running(lanIp, port));
            udpDaemon.scanSubnetAsync(lanIp, port, null);
        } catch (Exception e) {
            String msg = (e instanceof BindException || e.getCause() instanceof BindException)
                    ? ("Port " + port + " is already in use. Pick another port in Settings.")
                    : (e.getMessage() != null ? e.getMessage() : "Failed to start server.");
            stopHttpInternal();
            udpDaemon.startListenerOnly();
            setState(ServerState.error(msg));
        }
    }

    private void stopHttpInternal() {
        releaseTransferPerfLocks();
        udpDaemon.stop();
        if (httpServer != null) {
            httpServer.stop();
            httpServer = null;
        }
    }

    private void setState(ServerState next) {
        currentState = next;
        updateNotification();
        for (ServiceListener l : listeners) l.onStateChanged(next);
    }

    private void promoteForeground() {
        try {
            Notification notif = buildNotification();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_ID, notif);
            }
        } catch (Exception ignored) {
        }
    }

    private void updateNotification() {
        if (!userRequestedRunning) return;
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Exception ignored) {
        }
    }

    private Notification buildNotification() {
        PendingIntent openPi = PendingIntent.getActivity(
                this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        PendingIntent stopPi = PendingIntent.getService(
                this, 1,
                new Intent(this, DirectDropService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        String text;
        ServerState s = currentState;
        switch (s.status) {
            case RUNNING: text = getString(R.string.status_running); break;
            case STARTING: text = getString(R.string.status_starting); break;
            case AWAIT_NETWORK: text = getString(R.string.status_waiting_network); break;
            case ERROR: text = s.errorMessage; break;
            default: text = getString(R.string.status_stopped); break;
        }
        Notification.Action stopAction = new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_stop_notif),
                getString(R.string.btn_stop_server),
                stopPi
        ).build();

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_bolt_notif)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(openPi)
                .addAction(stopAction)
                .build();
    }

    private void createNotificationChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW);
        ch.setDescription(getString(R.string.notif_channel_desc));
        nm.createNotificationChannel(ch);
    }

    @Override
    public void onDestroy() {
        getSharedPreferences(PrefsStore.PREFS_NAME, MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(this);
        networkMonitor.stop();
        stopHttpInternal();
        releaseTransferPerfLocks();
        directTransfers.shutdown();
        worker.shutdownNow();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private void onActiveTransfersChanged(boolean hasActive) {
        if (hasActive) {
            synchronized (perfLockGuard) {
                try {
                    if (transferWakeLock == null) {
                        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                        if (pm != null) {
                            transferWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "directdrop:transfer");
                            transferWakeLock.setReferenceCounted(false);
                        }
                    }
                    if (transferWakeLock != null && !transferWakeLock.isHeld()) {
                        transferWakeLock.acquire(15L * 60L * 1000L);
                    }
                } catch (Exception ignored) {}
                try {
                    if (transferWifiLock == null) {
                        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                        if (wm != null) {
                            int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                                    ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                                    : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                            transferWifiLock = wm.createWifiLock(mode, "directdrop:wifi_transfer");
                            transferWifiLock.setReferenceCounted(false);
                        }
                    }
                    if (transferWifiLock != null && !transferWifiLock.isHeld()) {
                        transferWifiLock.acquire();
                    }
                } catch (Exception ignored) {}
            }
        } else {
            releaseTransferPerfLocks();
        }
    }

    private void releaseTransferPerfLocks() {
        synchronized (perfLockGuard) {
            try {
                if (transferWifiLock != null && transferWifiLock.isHeld()) transferWifiLock.release();
            } catch (Exception ignored) {}
            try {
                if (transferWakeLock != null && transferWakeLock.isHeld()) transferWakeLock.release();
            } catch (Exception ignored) {}
        }
    }
}
