package com.airsim.remote;

import android.net.Uri;
import android.os.Bundle;
import android.telecom.Connection;
import android.telecom.ConnectionRequest;
import android.telecom.ConnectionService;
import android.telecom.DisconnectCause;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;

/**
 * Telecom entry point for the optional system-dialer integration.
 * Bound by the OS (BIND_TELECOM_CONNECTION_SERVICE) for the
 * managed AirSIM account (root-enabled, v40): outgoing when the
 * user picks AirSIM in the system dialer or SystemDialer places a
 * call through it, incoming when SystemDialer reports a gateway
 * call. The system in-call / incoming UI owns the call.
 * All call control/audio work lives in AirSIMConnection and reuses
 * the existing gateway paths; the gateway protocol is unchanged.
 */
public final class AirSIMConnectionService extends ConnectionService {

    @Override public Connection onCreateOutgoingConnection(
            PhoneAccountHandle account, ConnectionRequest request) {
        try {
            return createOutgoing(request);
        } catch (Throwable error) {
            // v44: never let an exception escape into Telecom; the
            // v43 field crash died right after this entry log with
            // no stack recorded.
            DebugLog.logCrash(this, Thread.currentThread(), error);
            return Connection.createFailedConnection(new DisconnectCause(
                    DisconnectCause.ERROR, "AirSIM 系统拨号异常"));
        }
    }

    private Connection createOutgoing(ConnectionRequest request) {
        RemoteHost host = new HostStore(this).active();
        DebugLog.log(this, "telecom", "onCreateOutgoingConnection host="
                + (host != null) + " enabled=" + SystemDialer.enabled(this));
        if (host == null || !SystemDialer.enabled(this)) {
            return Connection.createFailedConnection(new DisconnectCause(
                    DisconnectCause.ERROR, "AirSIM 尚未配对或未开启系统拨号"));
        }
        String number = numberOf(request.getAddress());
        if (number.isEmpty()) {
            return Connection.createFailedConnection(new DisconnectCause(
                    DisconnectCause.ERROR, "号码为空"));
        }
        Bundle extras = request.getExtras() == null
                ? new Bundle() : request.getExtras();
        boolean uiShown = extras.getBoolean(SystemDialer.EXTRA_UI_SHOWN, false);
        DebugLog.log(this, "telecom", "outgoing number=" + DebugLog.mask(number)
                + " uiShown=" + uiShown);
        AirSIMConnection connection =
                new AirSIMConnection(this, host, number, false, "", null);
        DebugLog.log(this, "telecom", "outgoing connection created");
        connection.startOutgoing(uiShown);
        DebugLog.log(this, "telecom", "outgoing startOutgoing returned");
        return connection;
    }

    @Override public Connection onCreateIncomingConnection(
            PhoneAccountHandle account, ConnectionRequest request) {
        try {
            return createIncoming(request);
        } catch (Throwable error) {
            DebugLog.logCrash(this, Thread.currentThread(), error);
            return Connection.createFailedConnection(new DisconnectCause(
                    DisconnectCause.ERROR, "AirSIM 系统来电异常"));
        }
    }

    private Connection createIncoming(ConnectionRequest request) {
        Bundle extras = request.getExtras() == null
                ? new Bundle() : request.getExtras();
        String hostId = extras.getString(SystemDialer.EXTRA_HOST_ID, "");
        RemoteHost host = findHost(hostId);
        if (host == null) {
            return Connection.createFailedConnection(new DisconnectCause(
                    DisconnectCause.ERROR, "AirSIM 尚未配对"));
        }
        String number = extras.getString(SystemDialer.EXTRA_NUMBER, "");
        if (number.isEmpty()) {
            Uri address = extras.getParcelable(
                    TelecomManager.EXTRA_INCOMING_CALL_ADDRESS);
            number = numberOf(address);
        }
        String callId = extras.getString(SystemDialer.EXTRA_CALL_ID, "");
        DebugLog.log(this, "telecom", "onCreateIncomingConnection number="
                + DebugLog.mask(number));
        RelayApi.RelayCall relayCall = null;
        String relayUuid = extras.getString(SystemDialer.EXTRA_RELAY_UUID, "");
        if (!relayUuid.isEmpty()) {
            relayCall = new RelayApi.RelayCall();
            relayCall.callId = callId;
            relayCall.callUuid = relayUuid;
            relayCall.generation = Math.max(1,
                    extras.getLong(SystemDialer.EXTRA_RELAY_GENERATION, 1));
            relayCall.callSecret = extras.getString(SystemDialer.EXTRA_RELAY_SECRET, "");
            relayCall.mediaUrl = extras.getString(SystemDialer.EXTRA_RELAY_MEDIA_URL, "");
            relayCall.agentId = extras.getString(SystemDialer.EXTRA_RELAY_AGENT_ID, "");
            relayCall.number = number;
            relayCall.direction = "incoming";
        }
        AirSIMConnection connection =
                new AirSIMConnection(this, host, number, true, callId, relayCall);
        connection.startIncoming();
        DebugLog.log(this, "telecom", "incoming startIncoming returned");
        return connection;
    }

    @Override public void onCreateOutgoingConnectionFailed(
            PhoneAccountHandle account, ConnectionRequest request) {
        android.util.Log.w("AirSIMRemote", "system outgoing connection failed");
        DebugLog.log(this, "telecom", "onCreateOutgoingConnectionFailed");
    }

    @Override public void onCreateIncomingConnectionFailed(
            PhoneAccountHandle account, ConnectionRequest request) {
        // Telecom refused the incoming report (another call in
        // progress, OEM policy...). The app suppressed its own
        // incoming UI because the report was accepted; re-show it
        // here so the call is not silently lost.
        android.util.Log.w("AirSIMRemote", "system incoming connection failed");
        DebugLog.log(this, "telecom", "onCreateIncomingConnectionFailed");
        try {
            SystemDialer.clearReported("");
            RemoteHost host = new HostStore(this).active();
            RemoteState.ActiveCall active = RemoteState.active;
            if (host != null && active != null && active.ringing()) {
                CallNotifier.showIncoming(this, host, active, true);
            }
        } catch (Throwable error) {
            DebugLog.logCrash(this, Thread.currentThread(), error);
        }
    }

    private RemoteHost findHost(String hostId) {
        HostStore store = new HostStore(this);
        RemoteHost active = store.active();
        if (active == null || hostId == null || hostId.isEmpty()
                || hostId.equals(active.agentId)) return active;
        for (RemoteHost item : store.hosts()) {
            if (hostId.equals(item.agentId)) return item;
        }
        return active;
    }

    private static String numberOf(Uri address) {
        if (address == null) return "";
        String part = address.getSchemeSpecificPart();
        if (part == null) return "";
        return Uri.decode(part).trim();
    }
}
