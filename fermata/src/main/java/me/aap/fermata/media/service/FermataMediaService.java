package me.aap.fermata.media.service;

import static android.Manifest.permission.POST_NOTIFICATIONS;
import static android.app.PendingIntent.FLAG_IMMUTABLE;
import static android.app.PendingIntent.FLAG_UPDATE_CURRENT;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.support.v4.media.session.PlaybackStateCompat.*;
import static java.util.Objects.requireNonNull;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.widget.Toast;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.support.v4.media.MediaBrowserCompat.MediaItem;
import android.support.v4.media.MediaDescriptionCompat;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaControllerCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationCompat.Action;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.media.MediaBrowserServiceCompat;
import androidx.media.app.NotificationCompat.MediaStyle;
import androidx.media.session.MediaButtonReceiver;

import java.util.List;
import java.util.concurrent.TimeUnit;

import me.aap.fermata.FermataApplication;
import me.aap.fermata.R;
import me.aap.fermata.addon.AddonManager;
import me.aap.fermata.addon.FermataAddon;
import me.aap.fermata.addon.FermataMediaServiceAddon;
import me.aap.fermata.media.engine.MediaEngine;
import me.aap.fermata.media.lib.DefaultMediaLib;
import me.aap.fermata.media.lib.MediaLib;
import me.aap.fermata.media.lib.MediaLib.PlayableItem;
import me.aap.fermata.media.pref.PlaybackControlPrefs;
import me.aap.fermata.util.Utils;
import me.aap.utils.app.App;
import me.aap.utils.log.Log;
import me.aap.utils.ui.UiUtils;

/**
 * @author Andrey Pavlenko
 */
public class FermataMediaService extends MediaBrowserServiceCompat {
    public static final String ACTION_MEDIA_SERVICE = "me.aap.fermata.action.MediaService";
    public static final String INTENT_ATTR_NOTIF_COLOR = "me.aap.fermata.notif.color";
    public static final String DEFAULT_NOTIF_COLOR = "#3D2562";
    // ... Constants giữ nguyên ...
    private static final String MEDIA_SESSION_HAS_VIDEO = "com.google.android.gms.car.media.MEDIA_SESSION_HAS_VIDEO";
    private static final String VIDEO_FOCUS_REQUEST = "com.google.android.projection.gearhead.VIDEO_FOCUS_REQUEST";
    private static final int NOTIF_ID = 1;
    private static final String NOTIF_CHANNEL_ID = "Fermata";

    // Intents
    private static final String INTENT_PREV = "me.aap.fermata.action.prev";
    private static final String INTENT_RW = "me.aap.fermata.action.rw";
    private static final String INTENT_STOP = "me.aap.fermata.action.stop";
    private static final String INTENT_PLAY = "me.aap.fermata.action.play";
    private static final String INTENT_PAUSE = "me.aap.fermata.action.pause";
    private static final String INTENT_FF = "me.aap.fermata.action.ff";
    private static final String INTENT_NEXT = "me.aap.fermata.action.next";
    private static final String INTENT_FAVORITE_ADD = "me.aap.fermata.action.favorite.add";
    private static final String INTENT_FAVORITE_REMOVE = "me.aap.fermata.action.favorite.remove";
    private static final String CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED";
    private static final String CONTENT_STYLE_PLAYABLE_HINT = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT";
    private static final String CONTENT_STYLE_BROWSABLE_HINT = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT";
    private static final int CONTENT_STYLE_LIST_ITEM_HINT_VALUE = 1;
    private static final String EXTRA_MEDIA_SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED";

    private DefaultMediaLib lib;
    private MediaSessionCompat session;
    MediaSessionCallback callback;

    private BroadcastReceiver intentReceiver;
    private int notifColor;
    private PendingIntent notifContentIntent;
    private MediaStyle notifStyle;
    private Action actionPrev, actionRw, actionPlay, actionPause, actionFf, actionNext, actionFavAdd, actionFavRm;
    private Bitmap defaultAudioIcon, defaultVideoIcon;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    // [FIX] Handler để trì hoãn việc nhả khóa (Keep-Alive)
    private final Handler delayedStopHandler = new Handler(Looper.getMainLooper());
    private final Runnable releaseLocksRunnable = this::releaseLocksNow;

    public MediaLib getLib() {
        return lib;
    }

    @Override
    public void onCreate() {
        super.onCreate();

        // [FIX] Smart Startup Cleanup
        try {
            NotificationManagerCompat.from(this).cancel(NOTIF_ID);
        } catch (Exception e) {
        }

        Context ctx = this;

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Fermata:MediaService");
        wakeLock.setReferenceCounted(false);
        // Ensure we start with a released lock
        if (wakeLock.isHeld())
            wakeLock.release();

        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Fermata:WifiLock");
            wifiLock.setReferenceCounted(false);
            // Ensure we start with a released lock
            if (wifiLock.isHeld())
                wifiLock.release();
        }

        lib = new DefaultMediaLib(FermataApplication.get());
        session = new MediaSessionCompat(this, "FermataMediaService");
        setSessionToken(session.getSessionToken());
        callback = new MediaSessionCallback(this, session, lib,
                PlaybackControlPrefs.create(FermataApplication.get().getDefaultSharedPreferences()),
                FermataApplication.get().getHandler());

        // Setup playback state
        session.setPlaybackState(new PlaybackStateCompat.Builder()
                .setState(STATE_PAUSED, 0, 1f)
                .setActions(ACTION_PLAY | ACTION_PAUSE | ACTION_PLAY_PAUSE
                        | ACTION_SKIP_TO_NEXT | ACTION_SKIP_TO_PREVIOUS
                        | ACTION_STOP | ACTION_SEEK_TO
                        | ACTION_FAST_FORWARD | ACTION_REWIND)
                .build());
        session.setActive(true);

        callback.onPrepare();
        session.setCallback(callback);

        Intent mediaButtonIntent = new Intent(Intent.ACTION_MEDIA_BUTTON, null, ctx, MediaButtonReceiver.class);
        session.setMediaButtonReceiver(PendingIntent.getBroadcast(ctx, 0, mediaButtonIntent, FLAG_IMMUTABLE));
        notifColor = Color.parseColor(DEFAULT_NOTIF_COLOR);
        App.get().getScheduler().schedule(lib::cleanUpPrefs, 1, TimeUnit.HOURS);

        for (FermataAddon a : AddonManager.get().getAddons()) {
            if (a instanceof FermataMediaServiceAddon)
                ((FermataMediaServiceAddon) a).onServiceCreate(callback);
        }
    }

    @Override
    public void onDestroy() {
        for (FermataAddon a : AddonManager.get().getAddons()) {
            if (a instanceof FermataMediaServiceAddon)
                ((FermataMediaServiceAddon) a).onServiceDestroy(callback);
        }

        releaseLocksNow(); // Đảm bảo nhả khóa khi destroy
        super.onDestroy();
        NotificationManagerCompat.from(this).cancel(NOTIF_ID);
        if (intentReceiver != null)
            unregisterReceiver(intentReceiver);
        intentReceiver = null;
        callback.close();
        session.release();
    }

    // ... [Các phương thức onStartCommand, onBind, onGetRoot... giữ nguyên] ...
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        MediaButtonReceiver.handleIntent(session, intent);
        return super.onStartCommand(intent, flags, startId);
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        Log.d("FermataMediaService.onTaskRemoved - App Swiped Away");
        // 1. Dọn dẹp Notification & Stop Playback
        if (callback != null) {
            callback.onStop();
        }
        NotificationManagerCompat.from(this).cancel(NOTIF_ID);

        // 2. Nhả khóa ngay lập tức
        releaseLocksNow();

        // 3. Trì hoãn Kill Process để OS kịp dọn dẹp binder
        delayedStopHandler.postDelayed(() -> {
            Log.d("FermataMediaService: Periodic Cleanup - Suicide");
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(0);
        }, 500);

        super.onTaskRemoved(rootIntent);
    }

    @Override
    public IBinder onBind(Intent intent) {
        if (ACTION_MEDIA_SERVICE.equals(intent.getAction())) {
            notifColor = intent.getIntExtra(INTENT_ATTR_NOTIF_COLOR, notifColor);
            return new ServiceBinder();
        }
        return super.onBind(intent);
    }

    @Override
    public BrowserRoot onGetRoot(@NonNull String clientPackageName, int clientUid, Bundle rootHints) {
        Bundle extras = new Bundle();
        extras.putBoolean(EXTRA_MEDIA_SEARCH_SUPPORTED, true);
        extras.putBoolean(CONTENT_STYLE_SUPPORTED, true);
        extras.putInt(CONTENT_STYLE_BROWSABLE_HINT, CONTENT_STYLE_LIST_ITEM_HINT_VALUE);
        extras.putInt(CONTENT_STYLE_PLAYABLE_HINT, CONTENT_STYLE_LIST_ITEM_HINT_VALUE);

        // Thêm cờ hỗ trợ Video cho AA
        extras.putBoolean(MEDIA_SESSION_HAS_VIDEO, true);
        extras.putInt(VIDEO_FOCUS_REQUEST, 1);

        return new BrowserRoot(getLib().getRootId(), extras);
    }

    @Override
    public void onLoadChildren(@NonNull String parentMediaId, @NonNull Result<List<MediaItem>> result) {
        getLib().getChildren(parentMediaId, result);
    }

    @Override
    public void onLoadItem(String itemId, @NonNull Result<MediaItem> result) {
        getLib().getItem(itemId, result);
    }

    @Override
    public void onSearch(@NonNull String query, Bundle extras, @NonNull Result<List<MediaItem>> result) {
        getLib().search(query, result);
    }

    @Override
    public void onLowMemory() {
        if (lib != null)
            lib.clearCache();
    }

    @SuppressLint("SwitchIntDef")
    void updateNotification(int st, PlayableItem currentItem) {
        // [FIX] Hủy bỏ lệnh nhả khóa đang chờ (nếu có)
        delayedStopHandler.removeCallbacks(releaseLocksRunnable);

        switch (st) {
            case STATE_NONE, STATE_STOPPED, STATE_ERROR -> {
                stopForeground(true);
                releaseLocksNow();
            }
            case STATE_PAUSED -> {
                if (ActivityCompat.checkSelfPermission(this, POST_NOTIFICATIONS) != PERMISSION_GRANTED)
                    return;

                NotificationManagerCompat.from(this).notify(NOTIF_ID, createNotification(st, currentItem));
                stopForeground(false);

                // [FIX] KHÔNG nhả khóa ngay lập tức. Giữ thêm 2 phút.
                // Việc này giữ cho socket kết nối của Youtube không bị đóng ngay khi bạn Pause
                // hoặc tắt màn hình.
                // Giúp resume mượt mà, đặc biệt là video độ phân giải thấp.
                delayedStopHandler.postDelayed(releaseLocksRunnable, 90000);
            }
            case STATE_PLAYING -> {
                cleanupConflictingApp();
                try {
                    startForeground(NOTIF_ID, createNotification(st, currentItem));
                } catch (Throwable t) {
                    android.util.Log.w("FermataMediaService", "startForeground ignored exception: " + t);
                }

                // Giữ khóa ngay lập tức
                if (wakeLock != null && !wakeLock.isHeld())
                    wakeLock.acquire();
                if (wifiLock != null && !wifiLock.isHeld())
                    wifiLock.acquire();

                // [FIX] Chỉ force focus nếu thực sự là video của Youtube/WebView.
                // Tránh làm gián đoạn TV stream.
                if (currentItem != null && currentItem.isVideo()) {
                    MediaEngine engine = callback.getEngine();
                    if (engine != null && engine.getId() == me.aap.fermata.media.pref.MediaPrefs.MEDIA_ENG_YT) {
                        forceVideoFocus();
                    }
                }
            }
            default -> {
            }
        }
    }

    private static volatile long lastCleanupTime;

    private static void cleanupConflictingApp() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastCleanupTime < 60000L) return;
        lastCleanupTime = now;
        new Thread(() -> {
            try {
                Runtime.getRuntime().exec(new String[]{"su", "-c", "am force-stop me.aap.ymusic.auto.hb; am force-stop me.aap.ymusic.auto.ymusic.hb"});
            } catch (Throwable ignored) {
            }
        }).start();
    }

    // Helper nhả khóa
    private void releaseLocksNow() {
        if (wakeLock != null && wakeLock.isHeld())
            wakeLock.release();
        if (wifiLock != null && wifiLock.isHeld())
            wifiLock.release();
    }

    // ... [Phần forceVideoFocus, createNotification và notificationInit giữ nguyên
    // như cũ] ...

    private Notification createNotification(int st, PlayableItem i) {
        if (notifContentIntent == null)
            notificationInit();

        Context ctx = this;
        MediaControllerCompat controller = session.getController();
        MediaMetadataCompat mediaMetadata = controller.getMetadata();
        NotificationCompat.Builder builder = new NotificationCompat.Builder(ctx, NOTIF_CHANNEL_ID)
                .setContentIntent(notifContentIntent)
                .setDeleteIntent(pi(INTENT_STOP)).setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setStyle(notifStyle).setSmallIcon(R.drawable.notification).setColor(notifColor)
                .setPriority(NotificationCompat.PRIORITY_HIGH).setShowWhen(false)
                .setOnlyAlertOnce(true);

        if (mediaMetadata != null) {
            MediaDescriptionCompat description = mediaMetadata.getDescription();
            Bitmap largeIcon = description.getIconBitmap();
            builder.setContentTitle(description.getTitle()).setContentText(description.getSubtitle())
                    .setSubText(description.getDescription());

            if (callback.isDefaultImage(largeIcon)) {
                if (i != null && i.isVideo()) {
                    if (defaultVideoIcon == null)
                        defaultVideoIcon = createLargeIcon(R.drawable.video);
                    largeIcon = defaultVideoIcon;
                } else {
                    if (defaultAudioIcon == null)
                        defaultAudioIcon = createLargeIcon(R.drawable.audiotrack);
                    largeIcon = defaultAudioIcon;
                }
            }
            builder.setLargeIcon(largeIcon);
        }

        builder.addAction(actionPrev).addAction(actionRw)
                .addAction((st == STATE_PLAYING) ? actionPause : actionPlay).addAction(actionFf)
                .addAction(actionNext)
                .addAction(((i != null) && i.isFavoriteItem()) ? actionFavRm : actionFavAdd);

        return builder.build();
    }

    private Bitmap createLargeIcon(@DrawableRes int icon) {
        Resources res = getResources();
        int w = res.getDimensionPixelSize(android.R.dimen.notification_large_icon_width);
        int h = res.getDimensionPixelSize(android.R.dimen.notification_large_icon_height);
        int s = Math.max(w, h);
        int min = UiUtils.toIntPx(this, 16);
        int max = UiUtils.toIntPx(this, 128);
        if (s < min)
            s = min;
        else if (s > max)
            s = max;
        return UiUtils.drawBitmap(requireNonNull(AppCompatResources.getDrawable(this, icon)),
                notifColor, Utils.getLauncherColor(), s, s);
    }

    public void notificationInit() {
        if (notifContentIntent != null)
            return;

        try {
            Intent i = new Intent(this, Class.forName("me.aap.fermata.ui.activity.MainActivity"));
            notifContentIntent = PendingIntent.getActivity(this, 0, i, FLAG_IMMUTABLE | FLAG_UPDATE_CURRENT);
        } catch (ClassNotFoundException ex) {
            Log.e(ex);
            notifContentIntent = session.getController().getSessionActivity();
        }

        actionPrev = new Action(R.drawable.prev, getString(R.string.prev), pi(INTENT_PREV));
        actionRw = new Action(R.drawable.rw, getString(R.string.rewind), pi(INTENT_RW));
        actionPause = new Action(R.drawable.pause, getString(R.string.pause), pi(INTENT_PAUSE));
        actionPlay = new Action(R.drawable.play, getString(R.string.play), pi(INTENT_PLAY));
        actionFf = new Action(R.drawable.ff, getString(R.string.fast_forward), pi(INTENT_FF));
        actionNext = new Action(R.drawable.next, getString(R.string.next), pi(INTENT_NEXT));
        actionFavAdd = new Action(R.drawable.favorite, getString(R.string.favorites_add), pi(INTENT_FAVORITE_ADD));
        actionFavRm = new Action(R.drawable.favorite_filled, getString(R.string.favorites_remove),
                pi(INTENT_FAVORITE_REMOVE));

        notifStyle = new MediaStyle().setShowActionsInCompactView(0, 2, 4).setShowCancelButton(true)
                .setCancelButtonIntent(
                        MediaButtonReceiver.buildMediaButtonPendingIntent(this, PlaybackStateCompat.ACTION_STOP))
                .setMediaSession(session.getSessionToken());

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel nc = new NotificationChannel(NOTIF_CHANNEL_ID, getString(R.string.media_service_name),
                    NotificationManager.IMPORTANCE_LOW);
            NotificationManager nmgr = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nmgr != null)
                nmgr.createNotificationChannel(nc);
        }

        intentReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (action == null)
                    return;
                switch (action) {
                    case INTENT_PREV -> callback.onSkipToPrevious();
                    case INTENT_RW -> callback.onRewind();
                    case INTENT_STOP -> callback.onStop();
                    case INTENT_PLAY -> callback.onPlay();
                    case INTENT_PAUSE -> callback.onPause();
                    case INTENT_FF -> callback.onFastForward();
                    case INTENT_NEXT -> callback.onSkipToNext();
                    case INTENT_FAVORITE_ADD -> callback.favoriteAddRemove(true);
                    case INTENT_FAVORITE_REMOVE -> callback.favoriteAddRemove(false);
                }
            }
        };

        IntentFilter filter = new IntentFilter();
        filter.addAction(INTENT_PREV);
        filter.addAction(INTENT_RW);
        filter.addAction(INTENT_STOP);
        filter.addAction(INTENT_PLAY);
        filter.addAction(INTENT_PAUSE);
        filter.addAction(INTENT_FF);
        filter.addAction(INTENT_NEXT);
        filter.addAction(INTENT_FAVORITE_ADD);
        filter.addAction(INTENT_FAVORITE_REMOVE);

        ContextCompat.registerReceiver(this, intentReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    private PendingIntent pi(String action) {
        Intent intent = new Intent(action);
        return PendingIntent.getBroadcast(this, 1, intent, FLAG_IMMUTABLE);
    }

    public void forceVideoFocus() {
        // 1. Force Active
        session.setActive(true);

        // 2. Update Extras to hint AA about Video Focus
        Bundle extras = session.getController().getExtras();
        if (extras == null)
            extras = new Bundle();
        extras.putInt("me.aap.fermata.video_focus_request", 1);
        session.setExtras(extras);

        // 3. Refresh PlaybackState to ensure AA picks up the change
        PlaybackStateCompat state = session.getController().getPlaybackState();
        if (state != null)
            session.setPlaybackState(state);
    }

    public Handler getHandler() {
        return FermataApplication.get().getHandler();
    }

    public void setPlayerVolume(float volume) {
        MediaEngine engine = callback.getEngine();
        if (engine != null)
            engine.setVolume(volume);
    }

    public void stopService() {
        stopSelf();
    }

    public final class ServiceBinder extends Binder {
        public MediaSessionCallback getMediaSessionCallback() {
            return callback;
        }
    }
}