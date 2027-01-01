package android.net.wifi.aware;

/* AOSP frameworks/base/net/wifi/aware/WifiAwareManager.java (public API surface; no backing network service in ATL, bodies follow the AOSP no-service path) */
public class WifiAwareManager {
    /* AOSP's answer when Wi-Fi Aware is not available */
    public void attach(android.net.wifi.aware.AttachCallback arg0, android.os.Handler arg1) {
        attach(arg0, null, arg1);
    }
    public void attach(android.net.wifi.aware.AttachCallback arg0, android.net.wifi.aware.IdentityChangedListener arg1, android.os.Handler arg2) {
        if (arg0 == null)
            throw new IllegalArgumentException("Null callback provided");
        (arg2 != null ? arg2 : new android.os.Handler(android.os.Looper.getMainLooper())).post(arg0::onAttachFailed);
    }
    public android.net.wifi.aware.AwareResources getAvailableAwareResources() { return null; }
    public android.net.wifi.aware.Characteristics getCharacteristics() { return null; }
    public void getPairedDevices(java.util.concurrent.Executor arg0, java.util.function.Consumer<java.util.List<java.lang.String>> arg1) {  }
    public boolean isAvailable() { return false; }
    public boolean isDeviceAttached() { return false; }
    public boolean isInstantCommunicationModeEnabled() { return false; }
    public void isOpportunisticModeEnabled(java.util.concurrent.Executor arg0, java.util.function.Consumer<java.lang.Boolean> arg1) {  }
    public boolean isSetChannelOnDataPathSupported() { return false; }
    public void removePairedDevice(String arg0) {  }
    public void resetPairedDevices() {  }
    public void setOpportunisticModeEnabled(boolean arg0) {  }
    public static final String ACTION_WIFI_AWARE_RESOURCE_CHANGED = "android.net.wifi.aware.action.WIFI_AWARE_RESOURCE_CHANGED";
    public static final String ACTION_WIFI_AWARE_STATE_CHANGED = "android.net.wifi.aware.action.WIFI_AWARE_STATE_CHANGED";
    public static final String EXTRA_AWARE_RESOURCES = "android.net.wifi.aware.extra.AWARE_RESOURCES";
    public static final int WIFI_AWARE_DATA_PATH_ROLE_INITIATOR = 0; // 0x0;
    public static final int WIFI_AWARE_DATA_PATH_ROLE_RESPONDER = 1; // 0x1;
    public static final int WIFI_AWARE_DISCOVERY_LOST_REASON_PEER_NOT_VISIBLE = 1; // 0x1;
    public static final int WIFI_AWARE_DISCOVERY_LOST_REASON_UNKNOWN = 0; // 0x0;

    /* for the session classes; as attach() always fails, there never is a session */
    void disconnect(int clientId, android.os.Binder binder) {}
    void publish(int clientId, android.os.Looper looper, PublishConfig config, DiscoverySessionCallback callback) {}
    void updatePublish(int clientId, int sessionId, PublishConfig config) {}
    void subscribe(int clientId, android.os.Looper looper, SubscribeConfig config, DiscoverySessionCallback callback) {}
    void updateSubscribe(int clientId, int sessionId, SubscribeConfig config) {}
    void setMasterPreference(int clientId, android.os.Binder binder, int preference) {}
    void getMasterPreference(int clientId, android.os.Binder binder, java.util.concurrent.Executor executor, java.util.function.Consumer<Integer> callback) {}
    void suspend(int clientId, int sessionId) {}
    void resume(int clientId, int sessionId) {}
    void terminateSession(int clientId, int sessionId) {}
    void sendMessage(int clientId, int sessionId, PeerHandle peer, byte[] message, int messageId, int retryCount) {}
    void initiateNanPairingSetupRequest(int clientId, int sessionId, PeerHandle peer, String password, String alias, int cipherSuite) {}
    void responseNanPairingSetupRequest(int clientId, int sessionId, PeerHandle peer, int requestId, String password, String alias, boolean accept, int cipherSuite) {}
    void initiateBootStrappingSetupRequest(int clientId, int sessionId, PeerHandle peer, int method) {}
    android.net.NetworkSpecifier createNetworkSpecifier(int clientId, int role, int sessionId, PeerHandle peer, byte[] pmk, String passphrase) { return null; }
    android.net.NetworkSpecifier createNetworkSpecifier(int clientId, int role, byte[] peer, byte[] pmk, String passphrase) { return null; }
}
