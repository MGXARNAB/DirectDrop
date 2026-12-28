package com.mgxarnab.directdrop.server;

public final class ServerState {
    public enum Status { STOPPED, STARTING, AWAIT_NETWORK, RUNNING, ERROR }

    public final Status status;
    public final String lanIp;
    public final int port;
    public final String errorMessage;

    private ServerState(Status status, String lanIp, int port, String errorMessage) {
        this.status = status;
        this.lanIp = lanIp;
        this.port = port;
        this.errorMessage = errorMessage;
    }

    public static ServerState stopped() { return new ServerState(Status.STOPPED, "", 0, ""); }
    public static ServerState starting() { return new ServerState(Status.STARTING, "", 0, ""); }
    public static ServerState awaitNetwork() { return new ServerState(Status.AWAIT_NETWORK, "", 0, ""); }
    public static ServerState running(String ip, int port) { return new ServerState(Status.RUNNING, ip, port, ""); }
    public static ServerState error(String msg) { return new ServerState(Status.ERROR, "", 0, msg == null ? "Server error" : msg); }

    public String getLanUrl() { return "http://" + lanIp + ":" + port; }
    public String getLocalUrl() { return "http://127.0.0.1:" + port; }
}
