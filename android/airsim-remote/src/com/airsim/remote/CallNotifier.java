package com.airsim.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;

import org.json.JSONObject;

/** Notification surfaces for remote incoming calls, messages and the poller. */
public final class CallNotifier {
    public static final String CALL_CHANNEL = "airsim_remote_calls_v1";
    public static final String MESSAGE_CHANNEL = "airsim_remote_messages_v1";
    public static final String STATUS_CHANNEL = "airsim_remote_status_v1";
    public static final String AUDIO_CHANNEL = "airsim_remote_audio_v1";
    public static final int STATUS_ID = 7001;
    public static final int AUDIO_ID = 7002;
    private static final int CALL_BASE = 7100;
    private static final int MESSAGE_BASE = 7200;

    private CallNotifier() {}

    public static void ensureChannels(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        NotificationChannel calls = new NotificationChannel(CALL_CHANNEL, "AirSIM 远程来电",
                NotificationManager.IMPORTANCE_HIGH);
        calls.setDescription("已配对设备上的来电");
        AudioAttributes audio = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
        Uri sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
        if (sound != null) calls.setSound(sound, audio);
        calls.enableVibration(true);
        calls.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        manager.createNotificationChannel(calls);

        NotificationChannel messages = new NotificationChannel(MESSAGE_CHANNEL, "AirSIM 短信",
                NotificationManager.IMPORTANCE_HIGH);
        messages.setDescription("已配对设备收到的短信");
        messages.enableVibration(true);
        manager.createNotificationChannel(messages);

        NotificationChannel status = new NotificationChannel(STATUS_CHANNEL, "AirSIM 连接状态",
                NotificationManager.IMPORTANCE_LOW);
        status.setDescription("后台保持与已配对设备的连接");
        status.setSound(null, null);
        status.enableVibration(false);
        manager.createNotificationChannel(status);

        NotificationChannel audioChannel = new NotificationChannel(AUDIO_CHANNEL, "AirSIM 通话音频",
                NotificationManager.IMPORTANCE_LOW);
        audioChannel.setDescription("远程通话音频运行状态");
        audioChannel.setSound(null, null);
        audioChannel.enableVibration(false);
        manager.createNotificationChannel(audioChannel);
    }

    public static void showStatus(Context context, String title, String detail) {
        ensureChannels(context);
        Intent open = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent content = PendingIntent.getActivity(context, STATUS_ID, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification notification = new Notification.Builder(context, STATUS_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(title)
                .setContentText(detail)
                .setContentIntent(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
        manager(context).notify(STATUS_ID, notification);
    }

    public static void showIncoming(Context context, RemoteHost host,
                                    RemoteState.ActiveCall call) {
        showIncoming(context, host, call, false);
    }

    /** {@code force} bypasses the system-dialer suppression; used
     *  only when Telecom refused the incoming report and the app
     *  page is the last resort. */
    public static void showIncoming(Context context, RemoteHost host,
                                    RemoteState.ActiveCall call,
                                    boolean force) {
        if (host == null || call == null) return;
        // v47 defense in depth: never double-pop the app incoming
        // notification/full-screen page while the managed account
        // is enabled and the system incoming UI owns the call.
        if (!force && SystemDialer.active(context)) {
            DebugLog.log(context, "incoming",
                    "app incoming notification suppressed (system UI owns call)"
                    + " number=" + DebugLog.mask(call.number));
            return;
        }
        DebugLog.log(context, "incoming", "app incoming notification shown"
                + " force=" + force + " number=" + DebugLog.mask(call.number));
        ensureChannels(context);
        Intent screen = relayExtras(new Intent(context, CallActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(CallActivity.EXTRA_HOST_ID, host.agentId)
                .putExtra(CallActivity.EXTRA_CALL_ID, call.id)
                .putExtra(CallActivity.EXTRA_NUMBER, call.number), call);
        PendingIntent content = PendingIntent.getActivity(context,
                requestCode(call.id, 1), screen,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent answerIntent = relayExtras(new Intent(context, CallActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(CallActivity.EXTRA_HOST_ID, host.agentId)
                .putExtra(CallActivity.EXTRA_CALL_ID, call.id)
                .putExtra(CallActivity.EXTRA_NUMBER, call.number)
                .putExtra(CallActivity.EXTRA_ACTION, CallActivity.ACTION_ANSWER), call);
        PendingIntent answer = PendingIntent.getActivity(context,
                requestCode(call.id, 2), answerIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent rejectIntent = relayExtras(CallActionReceiver.intent(context, host.agentId, call.id,
                CallActionReceiver.ACTION_REJECT), call);
        PendingIntent reject = PendingIntent.getBroadcast(context,
                requestCode(call.id, 3), rejectIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String name = call.title();
        Notification.Builder builder = new Notification.Builder(context, CALL_CHANNEL)
                .setSmallIcon(android.R.drawable.sym_action_call)
                .setContentTitle(name)
                .setContentText("AirSIM 远程来电")
                .setContentIntent(content)
                .setCategory(Notification.CATEGORY_CALL)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setPriority(Notification.PRIORITY_MAX);
        if (Build.VERSION.SDK_INT >= 31) {
            Person person = new Person.Builder().setName(name).setImportant(true).build();
            builder.setStyle(Notification.CallStyle.forIncomingCall(person, reject, answer));
        } else {
            builder.addAction(android.R.drawable.sym_action_call, "接听", answer)
                    .addAction(android.R.drawable.ic_menu_close_clear_cancel, "拒接", reject);
        }
        if (canUseFullScreenIntent(context)) {
            builder.setFullScreenIntent(content, true);
        }
        manager(context).notify(callNotificationId(call.id), builder.build());
    }

    private static Intent relayExtras(Intent intent, RemoteState.ActiveCall call) {
        if (call == null || !call.relay) return intent;
        return intent
                .putExtra(CallActivity.EXTRA_RELAY_UUID, call.callUuid)
                .putExtra(CallActivity.EXTRA_RELAY_GENERATION, call.generation)
                .putExtra(CallActivity.EXTRA_RELAY_SECRET, call.callSecret)
                .putExtra(CallActivity.EXTRA_RELAY_MEDIA_URL, call.mediaUrl)
                .putExtra(CallActivity.EXTRA_RELAY_AGENT_ID, call.agentId);
    }

    public static void clearIncoming(Context context, String callId) {
        if (callId == null || callId.isEmpty()) return;
        manager(context).cancel(callNotificationId(callId));
    }

    public static void showAudio(Context context, RemoteHost host,
                                 RemoteState.ActiveCall call) {
        ensureChannels(context);
        manager(context).notify(AUDIO_ID, audioNotification(context, host, call));
    }

    public static Notification audioNotification(Context context, RemoteHost host,
                                                 RemoteState.ActiveCall call) {
        ensureChannels(context);
        Intent screen = relayExtras(new Intent(context, CallActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(CallActivity.EXTRA_HOST_ID, host.agentId)
                .putExtra(CallActivity.EXTRA_CALL_ID, call == null ? "" : call.id)
                .putExtra(CallActivity.EXTRA_NUMBER, call == null ? "" : call.number), call);
        PendingIntent content = PendingIntent.getActivity(context, AUDIO_ID, screen,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String text = call == null || call.number.isEmpty() ? "远程通话中" : call.number + " · 远程通话中";
        Notification.Builder builder = new Notification.Builder(context, AUDIO_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_phone_call)
                .setContentTitle("AirSIM 通话")
                .setContentText(text)
                .setContentIntent(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_CALL)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (call != null && Build.VERSION.SDK_INT >= 31) {
            Person person = new Person.Builder().setName(call.title()).setImportant(true).build();
            PendingIntent end = PendingIntent.getBroadcast(context, requestCode(call.id, 4),
                    relayExtras(CallActionReceiver.intent(context, host.agentId, call.id,
                            CallActionReceiver.ACTION_HANGUP), call),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            builder.setStyle(Notification.CallStyle.forOngoingCall(person, end));
        }
        return builder.build();
    }

    /** Ongoing-call notification for system-dialer mode (v39): the
     *  system in-call UI owns the call, so the app shows no call
     *  screen -- this notification is the fallback control surface
     *  (hang up, or tap to open the in-app call screen). Shares
     *  AUDIO_ID so the audio notification replaces it once media
     *  starts. */
    public static void showDialing(Context context, RemoteHost host,
                                   String number) {
        ensureChannels(context);
        Intent screen = new Intent(context, CallActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(CallActivity.EXTRA_HOST_ID, host.agentId)
                .putExtra(CallActivity.EXTRA_NUMBER, number);
        PendingIntent content = PendingIntent.getActivity(context, AUDIO_ID,
                screen, PendingIntent.FLAG_IMMUTABLE
                        | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder = new Notification.Builder(
                context, AUDIO_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_phone_call)
                .setContentTitle("AirSIM 通话")
                .setContentText(number + " · 正在通过系统拨号")
                .setContentIntent(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_CALL)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (Build.VERSION.SDK_INT >= 31) {
            Person person = new Person.Builder().setName(number)
                    .setImportant(true).build();
            PendingIntent end = PendingIntent.getBroadcast(context,
                    requestCode(number, 6),
                    CallActionReceiver.intent(context, host.agentId, "",
                            CallActionReceiver.ACTION_HANGUP),
                    PendingIntent.FLAG_IMMUTABLE
                            | PendingIntent.FLAG_UPDATE_CURRENT);
            builder.setStyle(Notification.CallStyle.forOngoingCall(person, end));
        }
        manager(context).notify(AUDIO_ID, builder.build());
    }

    public static void clearDialing(Context context) {
        manager(context).cancel(AUDIO_ID);
    }

    public static void clearAudio(Context context) {
        manager(context).cancel(AUDIO_ID);
    }

    public static void showMessage(Context context, RemoteHost host, JSONObject message) {
        if (message == null) return;
        String peer = message.optString("peer", message.optString("sender", "未知号码"));
        String body = message.optString("body", message.optString("content", ""));
        Intent open = new Intent(context, ConversationActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(ConversationActivity.EXTRA_PEER, peer);
        PendingIntent content = PendingIntent.getActivity(context,
                requestCode(peer, 5), open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder = new Notification.Builder(context, MESSAGE_CHANNEL)
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle(peer)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(content)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setVisibility(Notification.VISIBILITY_PRIVATE);
        manager(context).notify(messageNotificationId(peer), builder.build());
    }

    public static void clearMessage(Context context, String peer) {
        manager(context).cancel(messageNotificationId(peer));
    }

    public static boolean canUseFullScreenIntent(Context context) {
        if (Build.VERSION.SDK_INT < 34) return true;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        return manager != null && manager.canUseFullScreenIntent();
    }

    private static NotificationManager manager(Context context) {
        return context.getSystemService(NotificationManager.class);
    }

    private static int callNotificationId(String callId) {
        return CALL_BASE + Math.abs((callId == null ? "" : callId).hashCode() % 900);
    }

    private static int messageNotificationId(String peer) {
        return MESSAGE_BASE + Math.abs((peer == null ? "" : peer).hashCode() % 700);
    }

    private static int requestCode(String value, int salt) {
        return Math.abs(((value == null ? "" : value).hashCode() * 31) + salt) % 100_000;
    }
}
