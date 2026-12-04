package com.airsim.remote;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** DNS-SD browser for the short-lived _airsim-pair._tcp window. */
public final class PairingBrowser implements AutoCloseable {
    public interface Listener {
        void onService(PairingClient.Discovery discovery);
        void onState(String state);
        void onError(String message);
    }

    private static final String SERVICE_TYPE = "_airsim-pair._tcp.";
    private final NsdManager manager;
    private final Listener listener;
    private final AtomicBoolean resolving = new AtomicBoolean();
    private NsdManager.DiscoveryListener discovery;
    private volatile boolean running;

    public PairingBrowser(Context context, Listener listener) {
        this.manager = context.getApplicationContext().getSystemService(NsdManager.class);
        this.listener = listener;
    }

    public void start() {
        if (manager == null) {
            listener.onError("系统不支持局域网配对发现，请使用手动地址");
            return;
        }
        if (running) return;
        running = true;
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) {
                listener.onState("正在发现附近处于配对窗口的安卓设备");
            }

            @Override public void onServiceFound(NsdServiceInfo service) {
                if (!SERVICE_TYPE.equals(service.getServiceType())) return;
                resolve(service);
            }

            @Override public void onServiceLost(NsdServiceInfo service) {}

            @Override public void onDiscoveryStopped(String type) {
                listener.onState("配对扫描已停止");
            }

            @Override public void onStartDiscoveryFailed(String type, int code) {
                running = false;
                listener.onError("无法启动局域网发现（" + code + "），请改用手动地址");
            }

            @Override public void onStopDiscoveryFailed(String type, int code) {}
        };
        try {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery);
        } catch (RuntimeException error) {
            running = false;
            listener.onError("局域网发现启动失败，请改用手动地址");
        }
    }

    private void resolve(NsdServiceInfo service) {
        if (!resolving.compareAndSet(false, true)) return;
        try {
            manager.resolveService(service, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo failed, int code) {
                    resolving.set(false);
                }

                @Override public void onServiceResolved(NsdServiceInfo resolved) {
                    resolving.set(false);
                    if (!running) return;
                    try {
                        Map<String, byte[]> attributes = resolved.getAttributes();
                        if (attributes == null || attributes.isEmpty()) {
                            attributes = service.getAttributes();
                        }
                        String session = text(attributes, "session");
                        String keyText = text(attributes, "key");
                        long expires = parseLong(text(attributes, "expires"));
                        byte[] key = PairingCrypto.decodeBase64URL(keyText);
                        String host = resolved.getHost() == null
                                ? "" : resolved.getHost().getHostAddress();
                        if (host.isEmpty() || session.isEmpty() || key.length != 32
                                || resolved.getPort() <= 0) {
                            return;
                        }
                        listener.onService(new PairingClient.Discovery(host, resolved.getPort(),
                                session, key, expires));
                    } catch (Exception ignored) {
                        // A malformed advertisement is not a pairing target.
                    }
                }
            });
        } catch (RuntimeException error) {
            resolving.set(false);
        }
    }

    private static String text(Map<String, byte[]> attributes, String key) {
        byte[] value = attributes == null ? null : attributes.get(key);
        return value == null ? "" : new String(value, StandardCharsets.UTF_8);
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    @Override public void close() {
        running = false;
        if (manager != null && discovery != null) {
            try {
                manager.stopServiceDiscovery(discovery);
            } catch (RuntimeException ignored) {}
        }
        discovery = null;
    }
}
