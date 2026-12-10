package com.cue90.timer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 前台服务：持有 WakeLock + MediaSession，并在 uptime 时间轴上精确投递提示音。
 * 熄屏时网页的 JS 可能被冻结，但这里的 Handler 与 SoundPool 照常工作。
 */
public class TimerService extends Service {

    private static final String TAG = "Cue90";
    static final String CH = "cue90";
    static final int NID = 90;
    static final String ACTION_START = "com.cue90.START";
    static final String ACTION_UPDATE = "com.cue90.UPDATE";
    static final String ACTION_STOP = "com.cue90.STOP";

    private static volatile boolean running = false;

    static boolean isRunning() {
        return running;
    }

    private Handler h;
    private PowerManager.WakeLock wl;
    private final List<Runnable> pending = new ArrayList<>();
    private MediaSession session;
    private AudioManager am;
    private AudioFocusRequest afr;
    private boolean fg = false;
    private String kind = "bell";
    private float vol = 0.65f;
    private long endAt = 0;

    @Override
    public void onCreate() {
        super.onCreate();
        h = new Handler(Looper.getMainLooper());
        am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        TonePlayer.preload(this);
        createChannel();
        createSession();
    }

    @Override
    public int onStartCommand(Intent it, int flags, int startId) {
        if (it != null) {
            String a = it.getAction();
            if (ACTION_STOP.equals(a)) {
                stopSelf();
                return START_NOT_STICKY;
            }
            if (ACTION_START.equals(a) || ACTION_UPDATE.equals(a)) {
                String k = it.getStringExtra("kind");
                if (k != null) kind = k;
                int v = it.getIntExtra("vol", -1);
                if (v >= 0) vol = v / 100f;

                // 先确保是前台服务，再按时间表决定是否持锁
                if (ACTION_START.equals(a) || !fg) goForeground();

                String sc = it.getStringExtra("schedule");
                if (sc != null) applySchedule(sc);
                else updateNotif();
                return START_NOT_STICKY;
            }
        }
        return START_NOT_STICKY;
    }

    private void acquireWake() {
        try {
            if (wl == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cue90:focus");
                wl.setReferenceCounted(false);
            }
            if (!wl.isHeld()) wl.acquire();
        } catch (Exception e) {
            Log.w(TAG, "wakelock", e);
        }
    }

    private void releaseWake() {
        try {
            if (wl != null && wl.isHeld()) wl.release();
        } catch (Exception ignored) {
        }
    }

    private void goForeground() {
        if (fg) return;
        acquireWake();
        Notification n = buildNotif("随机提示音 · 专注中", "等待第一声提示");
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NID, n);
            }
            fg = true;
            running = true;
        } catch (Exception e) {
            Log.w(TAG, "startForeground", e);
        }
        requestFocus();
        if (session != null) {
            try {
                session.setActive(true);
            } catch (Exception ignored) {
            }
        }
        updateNotif();
        h.postDelayed(this::tickNotif, 15000);
    }

    /** 时间表：[{t:毫秒偏移, k:"cue"|"end"}, ...]；空表表示暂停或休息中 */
    private void applySchedule(String json) {
        cancelAll();
        boolean any = false;
        try {
            JSONArray arr = new JSONArray(json);
            long base = SystemClock.uptimeMillis();
            long end = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                long t = o.optLong("t", -1);
                final String k = o.optString("k", "cue");
                if (t < 0) continue;
                long at = base + t;
                if ("end".equals(k)) end = at;
                Runnable r = () -> TonePlayer.play("cue".equals(k) ? kind : k, vol);
                h.postAtTime(r, at);
                pending.add(r);
                any = true;
            }
            endAt = end;
        } catch (Exception e) {
            Log.w(TAG, "schedule: " + e.getMessage());
        }
        // 没有待响的提示音就别占着 CPU，省电
        if (any) acquireWake();
        else releaseWake();
        updateNotif();
    }

    private void cancelAll() {
        for (Runnable r : pending) h.removeCallbacks(r);
        pending.clear();
        endAt = 0;
    }

    private void tickNotif() {
        if (!fg) return;
        updateNotif();
        h.postDelayed(this::tickNotif, 15000);
    }

    private void updateNotif() {
        if (!fg) return;
        String txt = "已暂停或休息中";
        if (endAt > 0) {
            long s = Math.max(0, (endAt - SystemClock.uptimeMillis()) / 1000);
            txt = String.format("本轮剩余 %d:%02d", s / 60, s % 60);
        } else if (!pending.isEmpty()) {
            txt = "进行中";
        }
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(NID, buildNotif("随机提示音 · 专注中", txt));
        } catch (Exception ignored) {
        }
    }

    private Notification buildNotif(String title, String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stop = new Intent(this, TimerService.class).setAction(ACTION_STOP);
        PendingIntent ps = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(this, CH)
                : new Notification.Builder(this);
        b.setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_notify)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(pi)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_close_clear_cancel, "结束", ps).build());
        return b.build();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel c = new NotificationChannel(CH, "专注计时", NotificationManager.IMPORTANCE_LOW);
        c.setDescription("计时进行中的常驻通知");
        c.setShowBadge(false);
        c.enableVibration(false);
        nm.createNotificationChannel(c);
    }

    @SuppressWarnings("deprecation")
    private void createSession() {
        try {
            session = new MediaSession(this, "Cue90");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS);
            session.setPlaybackState(new PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                    .build());
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "随机提示音 · 专注中")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "90-10-20 专注法")
                    .build());
            session.setActive(false);
        } catch (Exception e) {
            Log.w(TAG, "mediaSession", e);
        }
    }

    private void requestFocus() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build();
                afr = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(attrs)
                        .build();
                am.requestAudioFocus(afr);
            } else {
                am.requestAudioFocus(null, AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        fg = false;
        try {
            cancelAll();
        } catch (Exception ignored) {
        }
        try {
            if (wl != null && wl.isHeld()) wl.release();
        } catch (Exception ignored) {
        }
        try {
            if (session != null) {
                session.setActive(false);
                session.release();
            }
        } catch (Exception ignored) {
        }
        try {
            if (Build.VERSION.SDK_INT >= 26 && afr != null) am.abandonAudioFocusRequest(afr);
            else am.abandonAudioFocus(null);
        } catch (Exception ignored) {
        }
        h.removeCallbacksAndMessages(null);
        stopForeground(true);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
