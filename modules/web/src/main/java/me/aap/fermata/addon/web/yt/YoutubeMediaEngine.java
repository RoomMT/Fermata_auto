package me.aap.fermata.addon.web.yt;

import static me.aap.fermata.media.pref.MediaPrefs.MEDIA_ENG_YT;
import static me.aap.fermata.util.Utils.dynCtx;
import static me.aap.utils.async.Completed.completed;

import android.content.Context;
import android.content.res.Resources;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.support.v4.media.MediaMetadataCompat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.res.ResourcesCompat;
import androidx.media.AudioFocusRequestCompat;

import com.google.android.play.core.splitcompat.SplitCompat;

import me.aap.fermata.BuildConfig;
import me.aap.fermata.addon.web.R;
import me.aap.fermata.addon.web.yt.YoutubeAddon.VideoScale;
import me.aap.fermata.media.engine.MediaEngine;
import me.aap.fermata.media.lib.ExtPlayable;
import me.aap.fermata.media.lib.ExtRoot;
import me.aap.fermata.media.lib.MediaLib;
import me.aap.fermata.media.lib.MediaLib.BrowsableItem;
import me.aap.fermata.media.lib.MediaLib.PlayableItem;
import me.aap.fermata.media.service.MediaSessionCallback;

import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.view.VideoView;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.log.Log;
import me.aap.utils.text.SharedTextBuilder;
import me.aap.utils.ui.UiUtils;
import me.aap.utils.ui.menu.OverlayMenu;
import me.aap.utils.ui.menu.OverlayMenuItem;
import me.aap.utils.vfs.VirtualResource;
import me.aap.utils.vfs.generic.GenericFileSystem;

/**
 * @author Andrey Pavlenko
 *         Optimized for Service Integration & Background Playback
 */
class YoutubeMediaEngine implements MediaEngine, OverlayMenu.SelectionHandler {
    private static final int VIDEO_QUALITY_MASK = 1 << 31;
    private static final String ID = "youtube";
    private static final String NEXT_ID = ID + ":next";
    private static final String PREV_ID = ID + ":prev";
    private static final String END_ID = ID + ":end";

    private final YoutubeWebView web;
    private final MediaSessionCallback cb;

    private final ExtRoot mediaRoot;
    private final YoutubeItem next;
    private final YoutubeItem prev;
    private final YoutubeItem end;
    private YoutubeItem current;
    private String currentUrl;
    private String currentPageUrl;
    private String qualityUrl;
    private boolean manualQualitySelected;
    private boolean ignorePause;
    private boolean fromWeb;

    public YoutubeMediaEngine(YoutubeWebView web, MainActivityDelegate a) {
        this.web = web;
        this.cb = a.getMediaSessionCallback();

        mediaRoot = new ExtRoot("youtube", a.getLib());
        next = new YoutubeItem(NEXT_ID, mediaRoot, GenericFileSystem.getInstance().create("http://youtube.com/next"));
        prev = new YoutubeItem(PREV_ID, mediaRoot, GenericFileSystem.getInstance().create("http://youtube.com/prev"));
        end = new YoutubeItem(END_ID, mediaRoot, GenericFileSystem.getInstance().create("http://youtube.com/end")) {
            @NonNull
            @Override
            public FutureSupplier<PlayableItem> getNextPlayable() {
                return completed(next);
            }
        };
    }

    void playing(String url) {
        // A video reopened paused while something else is playing (e.g. music in Fermata): leave that
        // playback alone and only pause the video, which then plays when it's started from the page
        if (web.isReopeningPaused() && (cb != null) && cb.isPlaying() && (cb.getEngine() != this)) {
            web.videoPlaying();
            return;
        }
		fromWeb = true;
        if (BuildConfig.AUTO && web.getAddon().skipAd()) {
            web.loadUrl("javascript:(function() {\n" +
                    "    if (window.fermataAdBlockerActive) return;\n" +
                    "    window.fermataAdBlockerActive = true;\n" +
                    "\n" +
                    "    function checkAndSkip() {\n" +
                    "        var video = document.querySelector('video');\n" +
                    "        if (!video) return;\n" +
                    "\n" +
                    "        /* 1. Remove Banners */\n" +
                    "        var banners = ['.ytp-ad-overlay-container', '.ytp-ad-image-overlay', '.ytp-ad-action-interstitial', '.ytp-ad-message-container'];\n" +
                    "        banners.forEach(function(sel) {\n" +
                    "            document.querySelectorAll(sel).forEach(function(el) { if (el.style.display !== 'none') el.style.display = 'none'; });\n" +
                    "        });\n" +
                    "\n" +
                    "        /* 2. Detect Video Ad */\n" +
                    "        var isAd = (document.querySelector('.ad-showing') || document.querySelector('.ad-interrupting') || document.querySelector('.ytp-ad-module video'));\n" +
                    "\n" +
                    "        if (isAd) {\n" +
                    "            /* Jump to end of ad */\n" +
                    "            if (!isNaN(video.duration) && video.duration > 0 && video.currentTime < video.duration - 0.5) {\n" +
                    "                video.currentTime = video.duration;\n" +
                    "            }\n" +
                    "\n" +
                    "            /* Try clicking Skip Button */\n" +
                    "            var btn = document.querySelector('.ytp-ad-skip-button') || \n" +
                    "                      document.querySelector('.ytp-ad-skip-button-modern') || \n" +
                    "                      document.querySelector('.ytp-skip-ad-button');\n" +
                    "            if (btn) {\n" +
                    "                btn.click();\n" +
                    "            }\n" +
                    "        }\n" +
                    "    }\n" +
                    "\n" +
                    "    /* 3. Continuous Monitoring with setInterval (lighter than MutationObserver) */\n" +
                    "    setInterval(checkAndSkip, 500);\n" +
                    "    checkAndSkip();\n" +
                    "})();");
        }

        String pageUrl = (web != null) ? web.getUrl() : null;
        if (pageUrl != null && !pageUrl.isEmpty() && !pageUrl.equals("about:blank") && !pageUrl.equals(currentPageUrl)) {
            currentPageUrl = pageUrl;
            manualQualitySelected = false;
        }

        if (url.startsWith("blob:"))
            url = url.substring(5);
        currentUrl = url;
        current = new Current(url);

        if (!web.getAddon().autoHighestQuality() || manualQualitySelected) {
            qualityUrl = null;
        } else if (!url.isEmpty() && !url.equals(qualityUrl)) {
            qualityUrl = url;
            web.setHighestVideoQuality();
        }

        if (cb != null) {
            cb.setEngine(this);
            cb.onEngineStarted(this);
            cb.forceVideoFocus(); // Trigger AA Focus explicitly
            cb.onPlay();
        }
        web.videoPlaying();
		fromWeb = false;
    }

    void ended() {
        current = end;
        currentUrl = null;
        currentPageUrl = null;
        qualityUrl = null;
        manualQualitySelected = false;
        if (cb != null)
            cb.onEngineEnded(this);
        //web.next();
    }

    YoutubeWebView getWebView() {
        return web;
    }

    void pageRemoved() {
        if ((cb != null) && (cb.getEngine() == this)) cb.onStop();
    }

    void onHome() {
        current = null;
        currentUrl = null;
        currentPageUrl = null;
        qualityUrl = null;
        manualQualitySelected = false;
        fromWeb = false;
        if (cb != null) {
            cb.onStop();
        }
    }

    void paused() {
        if (web != null && web.isHomePage()) {
            onHome();
            return;
        }
        // Only this page's playback: the video may be paused while another engine is playing
        if ((cb != null) && (cb.getEngine() != this)) return;
		fromWeb = true;
        // [FIX] Force Resume Logic
        // We set ignorePause = true when we request focus.
        // If WebView pauses (due to focus loss or otherwise) during this window,
        // we Force Resume it to keep the audio flowing.
        if (ignorePause) {
            if (web != null)
                web.play();
				fromWeb = false;
            return;
        }

        if (cb != null)
            cb.onPause();
        if (web != null)
            web.cancelFullScreenRequest();
        fromWeb = false;
    }

    @Override
    public int getId() {
        return MEDIA_ENG_YT;
    }

    @Override
    public void prepare(PlayableItem source) {
        if (source == next) {
            web.next();
        } else if (source == prev) {
            web.prev();
        } else {
            if (cb != null)
                cb.onEnginePrepared(this);
        }
    }

    @Override
    public void start() {
		if (fromWeb)
            return;
        if (web != null)
            web.play();
    }

    @Override
    public void stop() {
        // [FIX] Always stop webview if service requests stop
        // if ((current == null) || (current == end)) return;
        currentUrl = null;
        currentPageUrl = null;
        qualityUrl = null;
        manualQualitySelected = false;
        if (web != null)
            web.stop();
    }

    @Override
    public void pause() {
	    if (fromWeb)
            return;	
        ignorePause = true;
        if (web != null)
            web.pause();
        ignorePause = false;
    }

    @Override
    public void setVolume(float volume) {
        if (web != null) {
            web.setVolume(volume);
        }
    }

    @Override
    public PlayableItem getSource() {
        return current;
    }

    @Override
    public FutureSupplier<Long> getDuration() {
        return (web != null) ? web.getDuration() : completed(0L);
    }

    @Override
    public FutureSupplier<Long> getPosition() {
        return (web != null) ? web.getPosition() : completed(0L);
    }

    @Override
    public void setPosition(long position) {
        if (fromWeb)
            return;		
        if (web != null)
            web.setPosition(position);
    }

    @Override
    public FutureSupplier<Float> getSpeed() {
        return (web != null) ? web.getSpeed() : completed(1f);
    }

    @Override
    public void setSpeed(float speed) {
        if (web != null)
            web.setSpeed(speed);
    }

    // ... (Phần còn lại giữ nguyên y hệt bản gốc) ...
    @Override
    public void setVideoView(VideoView view) {
    }

    @Override
    public float getVideoWidth() {
        return 0;
    }

    @Override
    public float getVideoHeight() {
        return 0;
    }

    @Override
    public void close() {
    }

    @Override
    public boolean requestAudioFocus(@Nullable AudioManager audioManager,
            @Nullable AudioFocusRequestCompat audioFocusReq) {
        // Real Audio Focus Request for Android Auto
        // We MUST request system focus for Android Auto to recognize us.
        // This process might cause a transient focus loss in the WebView, which we
        // ignore via MediaSessionCallback.

        ignorePause = true;

        boolean granted = false;
        if (audioManager != null && audioFocusReq != null) {
            granted = (androidx.media.AudioManagerCompat.requestAudioFocus(audioManager,
                    audioFocusReq) == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        }

        // Reset ignorePause after a safety delay to allow the focus state to settle.
        if (web != null) {
            web.postDelayed(() -> ignorePause = false, 2000);
        } else {
            ignorePause = false;
        }

        return granted;
    }

    @Override
    public void releaseAudioFocus(@Nullable AudioManager audioManager,
            @Nullable AudioFocusRequestCompat audioFocusReq) {
        if (audioManager != null && audioFocusReq != null) {
            androidx.media.AudioManagerCompat.abandonAudioFocusRequest(audioManager, audioFocusReq);
        }
    }

    @Override
    public boolean hasVideoMenu() {
        return true;
    }

    @Override
    public void contributeToMenu(OverlayMenu.Builder b) {
        Context ctx = dynCtx(web.getContext());
        Resources r = ctx.getResources();
        SplitCompat.install(ctx);
        b.addItem(R.id.video_quality,
                ResourcesCompat.getDrawable(r, R.drawable.video_quality, ctx.getTheme()),
                r.getString(R.string.video_quality)).setFutureSubmenu(this::videoQualityMenu);
        b.addItem(me.aap.fermata.R.id.video_scaling,
                ResourcesCompat.getDrawable(r, R.drawable.video_scaling, ctx.getTheme()),
                r.getString(me.aap.fermata.R.string.video_scaling)).setSubmenu(this::videoScalingMenu);
    }

    private FutureSupplier<Void> videoQualityMenu(OverlayMenu.Builder b) {
        b.setSelectionHandler(this);
        return web.getVideoQualities().timeout(2500).main()
                .onFailure(err -> Log.e(err, "Failed to load video qualities"))
                .map(qualities -> {
                    if ((qualities == null) || (qualities.isEmpty())) {
                        b.addItem(me.aap.fermata.R.id.auto, null, me.aap.fermata.R.string.auto)
                                .setChecked(true, true);
                        return null;
                    }

                    String[] all = qualities.split(";");
                    for (int i = 0; i < all.length; i++) {
                        String q = all[i];
                        boolean isChecked = q.startsWith("*");
                        if (isChecked)
                            q = q.substring(1);
                        b.addItem(UiUtils.getArrayItemId(i), null, q).setChecked(isChecked, true)
                                .setData(i | VIDEO_QUALITY_MASK);
                    }
                    return null;
                });
    }

    private void videoScalingMenu(OverlayMenu.Builder b) {
        VideoScale scale = web.getAddon().getScale();
        b.addItem(me.aap.fermata.R.id.video_scaling_best, null, me.aap.fermata.R.string.video_scaling_best)
                .setChecked(scale == VideoScale.CONTAIN, true);
        b.addItem(me.aap.fermata.R.id.video_scaling_fill, null, me.aap.fermata.R.string.video_scaling_fill)
                .setChecked(scale == VideoScale.FILL, true);
        b.addItem(R.id.video_scaling_fill_proportional, null, R.string.video_scaling_fill_proportional)
                .setChecked(scale == VideoScale.COVER, true);
        b.addItem(me.aap.fermata.R.id.video_scaling_orig, null, me.aap.fermata.R.string.video_scaling_orig)
                .setChecked(scale == VideoScale.NONE, true);
        b.setSelectionHandler(this);
    }

    @Override
    public boolean menuItemSelected(OverlayMenuItem item) {
        int itemId = item.getItemId();
        boolean handled = false;

        if (itemId == me.aap.fermata.R.id.video_scaling_best) {
            web.setScale(VideoScale.CONTAIN);
            handled = true;
        } else if (itemId == me.aap.fermata.R.id.video_scaling_fill) {
            web.setScale(VideoScale.FILL);
            handled = true;
        } else if (itemId == R.id.video_scaling_fill_proportional) {
            web.setScale(VideoScale.COVER);
            handled = true;
        } else if (itemId == me.aap.fermata.R.id.video_scaling_orig) {
            web.setScale(VideoScale.NONE);
            handled = true;
        } else if (item.getData() instanceof Integer) {
            int d = item.getData();
            if ((d & VIDEO_QUALITY_MASK) != 0) {
                manualQualitySelected = true;
                web.setVideoQuality(d & ~VIDEO_QUALITY_MASK);
            }
            handled = true;
        }

        return handled;
    }

    @Override
    public boolean isSplitModeSupported() {
        return false;
    }

    static boolean isYoutubeItem(MediaLib.Item i) {
        return (i instanceof YoutubeItem);
    }

    private static class YoutubeItem extends ExtPlayable {
        public YoutubeItem(String id, @NonNull BrowsableItem parent, @NonNull VirtualResource resource) {
            super(id, parent, resource);
        }

        @Override
        public boolean isSeekable() {
            return true;
        }

        @Override
        public boolean isVideo() {
            return true;
        }

        @Override
        public int getVideoEnginePref() {
            return MEDIA_ENG_YT;
        }

        @Nullable
        @Override
        public MediaEngine getMediaEngine(@Nullable MediaEngine current, MediaEngine.Listener listener) {
            if (current instanceof YoutubeMediaEngine)
                return current;
            MainActivityDelegate a = MainActivityDelegate.get(getLib().getContext());
            if (a != null) {
                MediaSessionCallback cb = a.getMediaSessionCallback();
                if (cb != null) {
                    MediaEngine eng = cb.getEngine();
                    if (eng instanceof YoutubeMediaEngine)
                        return eng;
                }
            }
            return null;
        }

        @Override
        public boolean equals(@Nullable Object obj) {
            return obj == this;
        }

        @Override
        protected String buildSubtitle(MediaMetadataCompat md, SharedTextBuilder tb) {
            return null;
        }
    }

    private final class Current extends YoutubeItem {

        public Current(String url) {
            super(url, mediaRoot, GenericFileSystem.getInstance().create(url));
        }

        @NonNull
        @Override
        protected FutureSupplier<MediaMetadataCompat> loadMeta() {
            FutureSupplier<String> getTitle = web.getVideoTitle();
            return web.getDuration().then(dur -> getTitle.map(title -> {
                MediaMetadataCompat.Builder b = new MediaMetadataCompat.Builder();
                b.putString(MediaMetadataCompat.METADATA_KEY_TITLE, title);
                b.putLong(MediaMetadata.METADATA_KEY_DURATION, dur);
                return b.build();
            }));
        }

        @NonNull
        @Override
        public FutureSupplier<PlayableItem> getPrevPlayable() {
            return completed(prev);
        }

        @NonNull
        @Override
        public FutureSupplier<PlayableItem> getNextPlayable() {
            return completed(next);
        }
    }
}