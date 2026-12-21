package com.hector.musicalibre;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.IBinder;

/** Notificación de reproducción (pantalla de bloqueo + controles) y servicio en primer plano. */
public class MusicService extends Service {
    static MusicService inst;
    static final String CH = "musica";
    static final String A_PREV = "prev", A_PP = "pp", A_NEXT = "next", A_STOP = "stop";

    MediaSession ms;
    String title = "PlayMusic", artist = "Listo para reproducir";
    boolean playing = false;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        inst = this;
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CH, "Reproducción", NotificationManager.IMPORTANCE_LOW));
        ms = new MediaSession(this, "MusicaLibre");
        ms.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { ctl("play"); }
            @Override public void onPause() { ctl("pause"); }
            @Override public void onSkipToNext() { ctl("next"); }
            @Override public void onSkipToPrevious() { ctl("prev"); }
            @Override public void onStop() { quit(); }
        });
        ms.setActive(true);
        sync();
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        String a = i == null ? null : i.getAction();
        if (a == null) {
            if (android.os.Build.VERSION.SDK_INT >= 29) startForeground(1, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK); else startForeground(1, build());
        } else if (A_PP.equals(a)) ctl(playing ? "pause" : "play");
        else if (A_PREV.equals(a)) ctl("prev");
        else if (A_NEXT.equals(a)) ctl("next");
        else if (A_STOP.equals(a)) quit();
        if (MainActivity.inst != null) MainActivity.inst.syncService();
        return START_NOT_STICKY;
    }

    void ctl(String c) {
        MainActivity a = MainActivity.inst;
        if (a != null) a.control(c);
    }

    void quit() {
        MainActivity a = MainActivity.inst;
        if (a != null) { a.control("pause"); a.finishAndRemoveTask(); }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    void update(String t, String a, boolean p) {
        if (t == null || t.isEmpty()) t = "PlayMusic";
        if (a == null) a = "";
        if (t.equals(title) && a.equals(artist) && p == playing) return;
        title = t; artist = a; playing = p;
        sync();
        getSystemService(NotificationManager.class).notify(1, build());
    }

    void sync() {
        ms.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist).build());
        ms.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_STOP)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build());
    }

    Notification.Action act(int icon, String label, String action, int code) {
        PendingIntent pi = PendingIntent.getService(this, code,
                new Intent(this, MusicService.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), label, pi).build();
    }

    Notification build() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(title).setContentText(artist)
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .setColor(0xFF1ED760)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(act(R.drawable.ic_prev, "Anterior", A_PREV, 1))
                .addAction(act(playing ? R.drawable.ic_pause : R.drawable.ic_play, playing ? "Pausa" : "Reproducir", A_PP, 2))
                .addAction(act(R.drawable.ic_next, "Siguiente", A_NEXT, 3))
                .addAction(act(R.drawable.ic_close, "Cerrar", A_STOP, 4))
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(ms.getSessionToken()).setShowActionsInCompactView(0, 1, 2))
                .build();
    }

    @Override public void onDestroy() {
        inst = null;
        ms.release();
        super.onDestroy();
    }
}

