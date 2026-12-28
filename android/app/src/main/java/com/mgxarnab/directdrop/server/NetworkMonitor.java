package com.mgxarnab.directdrop.server;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import com.mgxarnab.directdrop.util.PrefsStore;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class NetworkMonitor {
    public interface Listener {
        void onLanIpChanged(String newIp);
    }

    private final Context appContext;
    private final ConnectivityManager cm;
    private final Listener listener;
    private volatile String currentIp;

    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) { refresh(); }
        @Override public void onLost(Network network) { refresh(); }
        @Override public void onLinkPropertiesChanged(Network network, LinkProperties lp) { refresh(); }
    };

    public NetworkMonitor(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.cm = (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
        this.listener = listener;
        this.currentIp = detectLanIpv4(PrefsStore.getIpFilter(appContext));
    }

    public void start() {
        refresh();
        if (cm == null) return;
        try {
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                    .build();
            cm.registerNetworkCallback(req, callback);
        } catch (Exception ignored) {
        }
    }

    public void stop() {
        if (cm == null) return;
        try { cm.unregisterNetworkCallback(callback); } catch (Exception ignored) {}
    }

    public String getCurrentIp() {
        return currentIp;
    }

    public String refresh() {
        String next = detectLanIpv4(PrefsStore.getIpFilter(appContext));
        String prev = currentIp;
        currentIp = next;
        boolean changed = (prev == null ? next != null : !prev.equals(next));
        if (changed && listener != null) listener.onLanIpChanged(next);
        return next;
    }

    private static boolean isPrivateIpv4(String ip) {
        if (ip == null) return false;
        if (ip.startsWith("192.168.") || ip.startsWith("10.")) return true;
        if (ip.startsWith("172.")) {
            int dot2 = ip.indexOf('.', 4);
            if (dot2 > 4) {
                try {
                    int second = Integer.parseInt(ip.substring(4, dot2));
                    return second >= 16 && second <= 31;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return false;
    }


    public static Set<String> getAllLocalIpv4s() {
        Set<String> ips = new HashSet<>();
        ips.add("127.0.0.1");
        ips.add("::1");
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return ips;
            while (ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    String host = addr.getHostAddress();
                    if (host != null) {
                        int pct = host.indexOf('%');
                        if (pct > 0) host = host.substring(0, pct);
                        ips.add(host);
                    }
                }
            }
        } catch (Exception ignored) {}
        return ips;
    }

    public static String detectLanIpv4() { return detectLanIpv4(""); }

    public static String detectLanIpv4(String ipFilter) {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return null;
            int bestPrio = Integer.MAX_VALUE;
            String bestIp = null;
            while (ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback() || iface.isVirtual()) continue;
                String name = iface.getName().toLowerCase(Locale.ROOT);
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun")
                        || name.startsWith("ppp") || name.startsWith("dummy")) continue;
                int prio;
                if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap")) {
                    prio = 0;
                } else if (name.startsWith("eth") || name.startsWith("en") || name.startsWith("rndis") || name.startsWith("usb")) {
                    prio = 1;
                } else {
                    prio = 2;
                }
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()) {
                        String host = addr.getHostAddress();
                        if (isPrivateIpv4(host) && PrefsStore.matchesIpFilter(ipFilter, host) && prio < bestPrio) {
                            bestPrio = prio;
                            bestIp = host;
                        }
                    }
                }
            }
            return bestIp;
        } catch (Exception e) {
            return null;
        }
    }
}
