package me.aap.fermata.addon.web.yt;

import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_ERR;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_EVENT;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_FULL_SCREEN;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_PAGE_HOME;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_ENDED;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_FOUND;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_PAUSED;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_PLAYING;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_PROGRESS;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_QUALITIES;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebSettings;

import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONTokener;

import java.util.List;

import me.aap.fermata.BuildConfig;
import me.aap.fermata.addon.web.FermataChromeClient;
import me.aap.fermata.addon.web.FermataJsInterface;
import me.aap.fermata.addon.web.FermataWebView;
import me.aap.fermata.media.service.MediaSessionCallback;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.view.ControlPanelView;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.async.Promise;
import me.aap.utils.log.Log;
import me.aap.utils.pref.PreferenceStore;

public class YoutubeWebView extends FermataWebView {

    private static final String CLEAR_HIGHEST_VIDEO_QUALITY_JS =
            "function clearFermataQ() {\n" +
                    "  if (!window.__fermataQ) return;\n" +
                    "  window.__fermataQ.cancelled = true;\n" +
                    "  if (window.__fermataQ.timeout) clearTimeout(window.__fermataQ.timeout);\n" +
                    "  if (window.__fermataQ.player && window.__fermataQ.handler) {\n" +
                    "    try { window.__fermataQ.player.removeEventListener('onStateChange', window.__fermataQ.handler); } catch(e) {}\n" +
                    "  }\n" +
                    "  window.__fermataQ = null;\n" +
                    "}\n";

    public static YoutubeWebView activeInstance;
    private YoutubeJsInterface js;
    private YoutubeMediaEngine engine;
    // Reported by the page: the bare video, which has no YouTube controls, is what's in full screen
    boolean videoFullScreen;
    // The video this page is reopening, set as it was once it starts playing
    @Nullable
    private Video reopening;

    // left: when it stopped playing, as SystemClock.elapsedRealtime(), or now if it's playing
    record Video(String url, long position, boolean playing, long left) {
        Video(String url, long position, boolean playing) {
            this(url, position, playing, SystemClock.elapsedRealtime());
        }
    }

    private static final String PLAYER_ID = "movie_player";
    private final Handler fullScreenHandler = new Handler(Looper.getMainLooper());
    private boolean isProcessingFullScreen = false; // Biến chặn Loop
    private Runnable fullScreenRunnable;

    // --- CẤU HÌNH WIDGET ĐO SÓNG (Độc lập trong YoutubeSignalOverlayView) ---
    private YoutubeSignalOverlayView overlayView;

    private static final long FULL_SCREEN_DELAY_MS = 8000;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public YoutubeWebView(Context context) {
        super(context);
        init();
    }

    public YoutubeWebView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public YoutubeWebView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        init();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void init() {
        if (activeInstance != null) {
            if (activeInstance != this) {
                try {
                    Log.w("FERMATA_YT", "Found stale instance. Cleaning up...");
                    activeInstance.cleanupEngine();
                    if (activeInstance.getParent() != null) {
                        ((ViewGroup) activeInstance.getParent()).removeView(activeInstance);
                    }
                    activeInstance.destroy();
                } catch (Exception e) {
                }
            }
            activeInstance = null;
        }

        activeInstance = this;
        setBackgroundColor(Color.BLACK);

        WebSettings s = getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (activeInstance != null && activeInstance != this) {
            try {
                activeInstance.destroy();
            } catch (Exception e) {
            }
        }
        activeInstance = this;
        syncEngine();

        // Khởi tạo và gắn Overlay đo sóng (đã tách module)
        if (overlayView == null) {
            overlayView = new YoutubeSignalOverlayView(getContext());
            overlayView.setOnWidgetClickListener(() -> {
                onHomePage();
                stop();
                cancelFullScreenRequest();
                loadUrl("https://m.youtube.com");
            });
        }
        if (getParent() instanceof ViewGroup parentView) {
            overlayView.attachToParent(parentView);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        // Không gọi removeView(overlayView) đồng bộ trong onDetachedFromWindow()
        // vì ViewGroup cha đang duyệt mChildren để dispatchDetachedFromWindow() -> dễ gây NPE
        if (overlayView != null) {
            overlayView.stopMonitoring();
            final YoutubeSignalOverlayView ov = overlayView;
            mainHandler.post(() -> {
                if (!isAttachedToWindow()) {
                    ov.detachFromParent();
                }
            });
        }

        try {
            if (getParent() != null) {
                super.onDetachedFromWindow();
            }
        } catch (Exception e) {
            Log.e("FERMATA_YT", "Error in onDetachedFromWindow: " + e.getMessage());
        }

        if (activeInstance != null) {
            Log.d("FERMATA_YT", "Background Mode");
        }
    }

    // =========================================================================
    // LOGIC FULLSCREEN (DELAY 8S SAU KHI PLAY HOẶC RESUME MÀN HÌNH)
    // =========================================================================

    private boolean isFullScreenRequested = false;

    void cancelFullScreenRequest() {
        if (fullScreenRunnable != null) {
            fullScreenHandler.removeCallbacks(fullScreenRunnable);
            fullScreenRunnable = null;
        }
        isFullScreenRequested = false;
        isProcessingFullScreen = false;
        mainHandler.post(() -> {
            try {
                evaluateJavascript("if (window.__fermataFsRetry) { clearInterval(window.__fermataFsRetry); window.__fermataFsRetry = null; }", null);
            } catch (Throwable ignored) {
            }
        });
    }

    @Override
    protected boolean requestFullScreen() {
        scheduleAutoFullScreen(false);
        return true;
    }

    /**
     * Lên lịch tự động vào fullscreen sau đúng 8 giây (FULL_SCREEN_DELAY_MS).
     *
     * @param playIfPaused true khi quay lại màn hình YouTube (onResume): sau 8s nếu video đang dừng
     *                     thì tự động play + fullscreen.
     *                     false khi video chính bắt đầu play (thủ công hay tự động): sau 8s nếu video
     *                     vẫn đang play thì mới vào fullscreen (không ép play nếu người dùng đã pause).
     */
    void scheduleAutoFullScreen(boolean playIfPaused) {
        if (!YoutubeUrls.isVideoUrl(getUrl())) {
            cancelFullScreenRequest();
            return;
        }

        // Hủy timer cũ để luôn đếm lại đúng 8 giây từ thời điểm sự kiện mới nhất
        cancelFullScreenRequest();
        isFullScreenRequested = true;

        fullScreenRunnable = new Runnable() {
            @Override
            public void run() {
                isFullScreenRequested = false;
                fullScreenRunnable = null;

                // Không dùng hasWindowFocus() vì trên Android Auto (CarActivity) WebView thường không giữ window focus
                if (!isAttachedToWindow() || (getVisibility() != View.VISIBLE) || !YoutubeUrls.isVideoUrl(getUrl())) {
                    return;
                }
                FermataChromeClient chrome = getWebChromeClient();
                if ((chrome != null) && chrome.isFullScreen()) {
                    return;
                }
                // Không cắt ngang nhạc/TV đang phát nếu video đang được mở lại ở trạng thái tạm dừng trên xe
                if (isReopeningPaused()) {
                    return;
                }

                isProcessingFullScreen = true;
                executeRequestFullScreenJs(playIfPaused);
                fullScreenHandler.postDelayed(() -> isProcessingFullScreen = false, 2000);
            }
        };

        fullScreenHandler.postDelayed(fullScreenRunnable, FULL_SCREEN_DELAY_MS);
    }

    private void executeRequestFullScreenJs(boolean playIfPaused) {
        final boolean ytControls = (getAddon() != null) && getAddon().youtubePlayerControls();
        final String JS_SMART_RESUME = "(function() {" +
                "  var path = window.location.pathname;" +
                "  if (!/^\\/(watch|shorts|live|embed)/.test(path)) return;" +

                "  function isAdPlaying() {" +
                "    var mp = document.getElementById('movie_player') || document.querySelector('.html5-video-player');" +
                "    if (mp && (mp.classList.contains('ad-showing') || mp.classList.contains('ad-interrupting'))) return true;" +
                "    var adEl = document.querySelector('.ytp-ad-player-overlay, .ytp-ad-player-overlay-layout, .ytp-ad-text, .ytp-ad-preview-container, .ytp-skip-ad-button, .ytp-ad-skip-button, .ytp-ad-skip-button-modern');" +
                "    if (adEl && (adEl.offsetWidth > 0 || adEl.offsetHeight > 0)) return true;" +
                "    return false;" +
                "  }" +

                "  function fs(e) {" +
                "    if ('webkitRequestFullscreen' in e) {" +
                "      try { e.webkitRequestFullscreen(); return Promise.resolve(); } catch (err) {}" +
                "    }" +
                "    if ('requestFullscreen' in e) return e.requestFullscreen();" +
                "    return Promise.reject('Method requestFullscreen not found in ' + e);" +
                "  }" +

                "  var adEndedAt = 0;" +
                "  var sawAd = false;" +

                "  function tryFullscreen() {" +
                "    if (isAdPlaying()) { sawAd = true; adEndedAt = 0; return false; }" +
                // Nếu vừa hết quảng cáo, đợi đủ 8 giây của video chính rồi mới vào fullscreen
                "    if (sawAd) {" +
                "      var now = Date.now();" +
                "      if (!adEndedAt) { adEndedAt = now; return false; }" +
                "      if (now - adEndedAt < " + FULL_SCREEN_DELAY_MS + ") return false;" +
                "    }" +
                "    var v = document.querySelector('video');" +
                "    var isFull = !!(document.fullscreenElement || document.webkitFullscreenElement);" +
                "    if (!v || isFull || v.ended) return true;" +

                // Nếu là chế độ onResume: video đang dừng thì ép play (và unmute nếu cần) trước khi fullscreen
                "    if (v.paused) {" +
                "      if (!" + playIfPaused + ") return true;" +
                "      var mp = document.getElementById('movie_player');" +
                "      try { if (mp && mp.unMute) mp.unMute(); } catch (e) {}" +
                "      v.muted = false;" +
                "      if (mp && mp.playVideo) mp.playVideo(); else v.play();" +
                "    }" +

                "    if (v.readyState >= 2) {" +
                "      var p = " + ytControls + " && v.closest('#player-container-id');" +
                "      var b = p && p.querySelector('button.fullscreen-icon');" +
                "      function video() { fs(v).catch(function(err) { " + JS_EVENT + "(" + JS_ERR + ", '' + err); }); }" +
                "      function player() { fs(p).catch(video); }" +
                "      if (!p) video();" +
                "      else if (!b) player();" +
                "      else {" +
                "        b.click();" +
                "        setTimeout(function() { if (!document.fullscreenElement && !document.webkitFullscreenElement) player(); }, 1500);" +
                "      }" +
                "      return true;" +
                "    }" +
                "    return false;" +
                "  }" +

                "  if (window.__fermataFsRetry) { clearInterval(window.__fermataFsRetry); window.__fermataFsRetry = null; }" +
                "  if (!tryFullscreen()) {" +
                "    var count = 0;" +
                "    window.__fermataFsRetry = setInterval(function() {" +
                "      count++;" +
                // Cho phép chờ tối đa 60s nếu đang có quảng cáo dài, hoặc 15s nếu chỉ chờ readyState
                "      if (tryFullscreen() || (!sawAd && count >= 15) || count >= 60) {" +
                "        clearInterval(window.__fermataFsRetry);" +
                "        window.__fermataFsRetry = null;" +
                "      }" +
                "    }, 1000);" +
                "  }" +
                "})();";

        // BẮT BUỘC dùng loadUrl("javascript:...") thay vì evaluateJavascript() để Chromium WebView
        // cấp transient user activation cho requestFullscreen / webkitRequestFullscreen
        resumeTimers();
        mainHandler.post(() -> loadUrl("javascript:" + JS_SMART_RESUME));
    }


    // =========================================================================
    // CÁC HÀM CŨ (GIỮ NGUYÊN)
    // =========================================================================

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(View.VISIBLE);
        resumeTimers();
    }

    @Override
    public void onPause() {
        if ((getAddon() != null) && getAddon().pauseOnLeave()) {
            super.onPause();
        } else {
            super.onResume();
            resumeTimers();
        }
        cancelFullScreenRequest();
    }

    public static boolean isHomeUrl(String url) {
        if (url == null || url.isEmpty() || "about:blank".equals(url)) {
            return true;
        }
        try {
            android.net.Uri uri = android.net.Uri.parse(url);
            String host = uri.getHost();
            if (host == null || host.isEmpty()) {
                return true;
            }
            if (host.contains("youtube.com") || host.contains("youtu.be")) {
                String path = uri.getPath();
                return path == null || path.isEmpty() || "/".equals(path);
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public boolean isHomePage() {
        return isHomeUrl(getUrl());
    }

    public void onHomePage() {
        mainHandler.post(() -> {
            cancelFullScreenRequest();
            if (engine != null) {
                engine.onHome();
            }
            try {
                MainActivityDelegate a = MainActivityDelegate.getActivityDelegate(getContext()).peek();
                if (a != null) {
                    MediaSessionCallback cb = a.getMediaSessionCallback();
                    if (cb != null && cb.getEngine() instanceof YoutubeMediaEngine) {
                        cb.onStop();
                    }
                    ControlPanelView cp = a.getControlPanel();
                    if (cp != null) {
                        cp.setVisibility(View.GONE);
                    }
                }
            } catch (Throwable t) {
                Log.w(t, "YoutubeWebView: Error in onHomePage");
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        resumeTimers();

        // [FIX] Chỉ Sync Engine khi thực sự đang hiển thị (để tránh cướp session của TV)
        if (isShown()) {
            syncEngine();
        }

        exec("javascript:(function(){ if(window.__fermataAudioCtx) window.__fermataAudioCtx.resume(); })()");
        if (isHomePage()) {
            onHomePage();
        } else if (YoutubeUrls.isVideoUrl(getUrl())) {
            // Quay lại màn hình YouTube từ app khác: sau 8s nếu video đang dừng thì play + fullscreen
            scheduleAutoFullScreen(true);
        }
    }

    @Override
    protected void pageLoaded(String uri) {
        if (isHomeUrl(uri)) {
            onHomePage();
        }
        evaluateJavascript("window.__fermataManualQuality = null;", null);
        attachListeners();
        injectSponsorBlock();
        CookieManager.getInstance().flush();
        resumeTimers();
        if (engine != null) {
            try {
                MainActivityDelegate a = MainActivityDelegate.getActivityDelegate(getContext()).peek();
                if (a != null) {
                    MediaSessionCallback cb = a.getMediaSessionCallback();
                    if (cb != null)
                        cb.setEngine(engine);
                }
            } catch (Throwable t) {
                Log.w(t, "YoutubeWebView: Suppressed delegate lookup in pageLoaded");
            }
        }
    }

    @Override
    public void onActivityEvent(MainActivityDelegate a, long e) {
        // The page is gone with its activity (e.g. Fermata Auto exited from Android Auto), and nothing
        // can continue its playback. Switching to another section only detaches it until it's shown again.
        if ((e == ACTIVITY_DESTROY) && (js != null)) js.pageRemoved();
        super.onActivityEvent(a, e);
    }

    /**
     * A car screen has no saved state to restore its page from, as a phone screen does, and a car that's
     * switched off doesn't always close it. When a new one opens while the previous one's page is still
     * there with a video, take it over, as "Resume last video" would, within its time limit. The previous
     * page is stopped either way.
     */
    @Nullable
    static Video takeOverVideo(MediaSessionCallback cb, YoutubeWebView page) {
        if (!(cb.getEngine() instanceof YoutubeMediaEngine eng) || (eng.getWebView() == page)) return null;
        Video v = eng.getWebView().getVideo(cb);
        if (v == null) return null;
        cb.onStop();
        return page.getAddon().isRecentInCar(v.left()) ? v : null;
    }

    // The video playing or paused on this page
    @Nullable
    private Video getVideo(MediaSessionCallback cb) {
        if (!(cb.getEngine() instanceof YoutubeMediaEngine eng) || (eng.getWebView() != this)) return null;
        String url = getUrl();
        if (!YoutubeUrls.isVideoUrl(url)) return null;
        PlaybackStateCompat st = cb.getPlaybackState();
        int state = st.getState();
        boolean playing = (state == PlaybackStateCompat.STATE_PLAYING);
        if (!playing && (state != PlaybackStateCompat.STATE_PAUSED)) return null;
        long now = SystemClock.elapsedRealtime();
        long pos = st.getPosition();
        if (!playing) return new Video(url, pos, false, st.getLastPositionUpdateTime());
        pos += (long) ((now - st.getLastPositionUpdateTime()) * st.getPlaybackSpeed());
        return new Video(url, pos, true, now);
    }

    /**
     * Open a video at its position, playing or paused. It's set as it was when it starts playing rather
     * than after a delay, as the page may take a while to load, e.g. in a car that's just been started.
     */
    void reopen(Video v) {
        String url = v.url();
        if (YoutubeUrls.isVideoUrl(url)) {
            reopening = v;
            url = YoutubeUrls.withStartTime(url, v.position());
        }
        loadUrl(url);
    }

    // Called when this page's video starts playing
    boolean isReopeningPaused() {
        return (reopening != null) && !reopening.playing();
    }

    void videoPlaying() {
        Video v = reopening;
        if (v == null) {
            // Video chính đang play (thủ công hay tự động): đếm 8s rồi tự fullscreen
            scheduleAutoFullScreen(false);
            return;
        }
        reopening = null;
        // Pausing from the page, its pause event then updates the session as any other pause does.
        // YouTube may also start a video that the page opens by itself muted: unmute it, or it would
        // play muted, without taking the audio focus, as soon as it's resumed.
        exec("javascript:var v = document.querySelector('video');\n" +
                (v.playing() ? "" : "if (v != null) v.pause();\n") +
                "var p = document.getElementById('movie_player');\n" +
                "try { if ((p != null) && p.unMute) p.unMute(); } catch (e) {}\n" +
                "if (v != null) v.muted = false;");
        if (v.playing()) {
            scheduleAutoFullScreen(false);
        }
    }

    @Override
    protected void urlChanged(String url) {
        if (YoutubeUrls.isVideoUrl(url)) {
            // Another video opened before the reopened one started
            if ((reopening != null) &&
                    !YoutubeUrls.videoId(url).equals(YoutubeUrls.videoId(reopening.url()))) reopening = null;
        } else {
            // Leaving the video within the page (e.g. YouTube's own back button) leaves it like goBack(),
            // even though YouTube keeps playing it as a muted preview
            try {
                MainActivityDelegate a = MainActivityDelegate.getActivityDelegate(getContext()).peek();
                if (a != null) {
                    MediaSessionCallback cb = a.getMediaSessionCallback();
                    if ((cb != null) && (cb.getEngine() instanceof YoutubeMediaEngine eng) &&
                            (eng.getWebView() == this)) cb.onStop();
                }
            } catch (Throwable ignored) {
            }
        }
        onUrlChanged(url);
    }

    public void onUrlChanged(String url) {
        evaluateJavascript("window.__fermataManualQuality = null;", null);
        if (isHomeUrl(url)) {
            onHomePage();
        } else {
            // Hủy lịch cũ khi đổi video; timer 8s mới sẽ bắt đầu khi video chính thực sự play
            cancelFullScreenRequest();
        }
    }

    public void onNewVideoUrl() {
        onUrlChanged(getUrl());
    }

    @Override
    public void onPreferenceChanged(PreferenceStore store, List<PreferenceStore.Pref<?>> prefs) {
        super.onPreferenceChanged(store, prefs);
        if (YoutubeSponsorBlock.isPreferenceChanged(prefs)) configureSponsorBlock();
        if (getAddon().autoHighestQualityChanged(prefs)) {
            if (getAddon().autoHighestQuality()) setHighestVideoQuality();
            else clearHighestVideoQuality();
        }
    }

    private void injectSponsorBlock() {
        String script = YoutubeSponsorBlock.getScript(getContext(), getAddon().getPreferenceStore());
        if (!script.isEmpty()) evaluateJavascript(script, result -> configureSponsorBlock());
    }

    private void configureSponsorBlock() {
        evaluateJavascript("if (window.FermataSponsorBlock) window.FermataSponsorBlock.configure(" +
                YoutubeSponsorBlock.getConfigJson(getAddon().getPreferenceStore()) + ");", null);
    }

    void setHighestVideoQuality() {
        loadUrl("javascript:\n" +
                "(function() {\n" +
                CLEAR_HIGHEST_VIDEO_QUALITY_JS +
                "  clearFermataQ();\n" +
                "  var state = window.__fermataQ = { player: null, handler: null, timeout: null, attempts: 0, cancelled: false };\n" +
                "  function getPlayer() {\n" +
                "    return document.querySelector('#movie_player') || document.querySelector('.html5-video-player');\n" +
                "  }\n" +
                "  function applyHighest(p) {\n" +
                "    if (state.cancelled || window.__fermataManualQuality) return true;\n" +
                "    if (!p || typeof p.getAvailableQualityLevels !== 'function') return false;\n" +
                "    var levels = p.getAvailableQualityLevels();\n" +
                "    if (!levels || levels.length === 0) return false;\n" +
                "    var best = null;\n" +
                "    var order = ['large', 'medium', 'small', 'tiny', 'hd720', 'auto'];\n" +
                "    for (var j = 0; j < order.length; j++) {\n" +
                "      if (levels.indexOf(order[j]) !== -1) {\n" +
                "        best = order[j];\n" +
                "        break;\n" +
                "      }\n" +
                "    }\n" +
                "    if (!best) {\n" +
                "      for (var i = 0; i < levels.length; i++) {\n" +
                "        if (levels[i] !== 'auto') { best = levels[i]; break; }\n" +
                "      }\n" +
                "    }\n" +
                "    if (!best) return false;\n" +
                "    if (p.getPlaybackQuality && p.getPlaybackQuality() === best) return true;\n" +
                "    if (typeof p.setPlaybackQualityRange === 'function') p.setPlaybackQualityRange(best, best);\n" +
                "    else if (typeof p.setPlaybackQuality === 'function') p.setPlaybackQuality(best);\n" +
                "    else return false;\n" +
                "    return true;\n" +
                "  }\n" +
                "  function install() {\n" +
                "    if (state.cancelled || window.__fermataManualQuality) return;\n" +
                "    var p = getPlayer();\n" +
                "    if (!p || typeof p.addEventListener !== 'function') {\n" +
                "      if (++state.attempts < 50) state.timeout = setTimeout(install, 200);\n" +
                "      return;\n" +
                "    }\n" +
                "    state.player = p;\n" +
                "    state.handler = function(s) {\n" +
                "      if (state.cancelled || window.__fermataManualQuality) return;\n" +
                "      if ((s === 1) || (s === 3)) applyHighest(getPlayer() || p);\n" +
                "    };\n" +
                "    p.addEventListener('onStateChange', state.handler);\n" +
                "    applyHighest(p);\n" +
                "  }\n" +
                "  install();\n" +
                "})();");
    }

    void clearHighestVideoQuality() {
        loadUrl("javascript:\n" +
                "(function() {\n" +
                CLEAR_HIGHEST_VIDEO_QUALITY_JS +
                "  clearFermataQ();\n" +
                "  window.__fermataManualQuality = null;\n" +
                "})();");
    }

    private void exec(String js) {
        resumeTimers();
        final String script = js.startsWith("javascript:") ? js.substring("javascript:".length()) : js;
        mainHandler.post(() -> evaluateJavascript(script, null));
    }

    void play() {
        String js = "javascript:(function(){ if(window.__fermataAudioCtx) window.__fermataAudioCtx.resume(); var p=document.getElementById('movie_player'); var v=document.querySelector('video'); if(p&&p.playVideo) p.playVideo(); else if(v) v.play(); })()";
        exec(js);
        requestFullScreen();
    }

    void pause() {
        exec("javascript:(function(){ var p=document.getElementById('movie_player'); if(p&&p.pauseVideo) p.pauseVideo(); else { var v=document.querySelector('video'); if(v) v.pause(); } })()");
        cancelFullScreenRequest();
    }

    void stop() {
        // Not a position to save for "Resume last video": the listeners skip the progress of this reset
        exec("javascript:var v=document.querySelector('video'); if(v) { v.fermataStopped = true; v.currentTime = 0; v.pause(); }");
        cancelFullScreenRequest();
    }

    void prev() {
        prevNext(false);
    }

    void next() {
        prevNext(true);
    }

    private void prevNext(boolean next) {
        evaluateJavascript(String.format(java.util.Locale.US, """
                (function() {
                  const p = document.querySelector('#movie_player') || document.querySelector('.html5-video-player');
                  const fn = '%s';
                  if (!p || (typeof p[fn] !== 'function')) return false;
                  p[fn]();
                  return true;
                })();
                """, next ? "nextVideo" : "previousVideo"), r -> {
            if ("true".equals(r)) {
                requestFullScreen();
                return;
            }
            // Player API not available, fall back to the page's prev/next buttons
            FermataChromeClient chrome = getWebChromeClient();
            if (chrome == null) return;
            chrome.exitFullScreen().thenRun(() -> evaluateJavascript(String.format(java.util.Locale.US, """
                    setTimeout(() => {
                      const buttons = document.querySelectorAll('button.player-middle-controls-prev-next-button');
                      if (buttons.length > %1$d) buttons[%1$d].click();
                    }, 600);
                    """, next ? 1 : 0), null));
        });
    }

    public void setVolume(float volume) {
        String js = "javascript:(function(){ var v=document.querySelector('video'); if(v) v.volume="
                + Math.max(0f, Math.min(1f, volume))
                + "; var p=document.getElementById('movie_player'); if(p&&p.setVolume) p.setVolume(" + (volume * 100)
                + "); })()";
        exec(js);
    }

    public void syncEngine() {
        mainHandler.post(() -> {
            try {
                if (!isShown())
                    return; // [FIX] Đừng cướp Session nếu không hiển thị
                MainActivityDelegate a = MainActivityDelegate.getActivityDelegate(getContext()).peek();
                if (a != null) {
                    MediaSessionCallback cb = a.getMediaSessionCallback();
                    if (cb != null) {
                        if (engine == null || cb.getEngine() != engine) {
                            if (engine == null)
                                engine = new YoutubeMediaEngine(this, a);
                            cb.setEngine(engine);
                        }
                    }
                }
            } catch (Exception e) {
            }
        });
    }

    @Override
    protected FermataJsInterface createJsInterface() {
        MainActivityDelegate a = null;
        try {
            a = MainActivityDelegate.getActivityDelegate(getContext()).peek();
        } catch (Throwable ignored) {
        }
        if (engine == null)
            engine = new YoutubeMediaEngine(this, a);
        return js = new YoutubeJsInterface(this, engine);
    }

    @Override
    public YoutubeAddon getAddon() {
        return (YoutubeAddon) super.getAddon();
    }

	private void attachListeners() {
        String debug = BuildConfig.D ? JS_EVENT + "(" + JS_VIDEO_FOUND + ", null);\n" : "";
        String scale = getAddon().getScale().prefName();
        exec("javascript:\n"
                // Muted autoplay previews in the feeds reuse the player, they are not user playback.
                // The video pages are the same as in isVideoUrl(): keep the two in sync.
                + "function isPreview(v) {\n"
                + "  return v.muted && !/^\\/(watch|shorts|live|embed)/.test(location.pathname);\n"
                + "}\n"
                + "function videoEvent(v, e) {\n"
                + "  if (isPreview(v)) {\n"
                + "    if (!v.fermataPlaying) return;\n"
                + "    e = " + JS_VIDEO_PAUSED + ";\n"
                + "  }\n"
                + "  v.fermataPlaying = (e === " + JS_VIDEO_PLAYING + ");\n"
                + "  " + JS_EVENT + "(e, (e === " + JS_VIDEO_ENDED + ") ? fermataVideoUrl() : v.currentSrc);\n"
                + "}\n"
                + "function attachVideoListeners(v){\n"
                + "  if(v.getAttribute('FermataAttached')==='true') return;\n"
                + "  v.setAttribute('FermataAttached','true');\n"
                + "  v.setAttribute('playsinline','true');\n"
                + "  v.style.objectFit = '" + scale + "';\n"
                + debug
                + "  if((v.currentTime>0)&&!v.paused&&!v.ended) videoEvent(v, " + JS_VIDEO_PLAYING + ");\n"
                + "  v.addEventListener('playing',function(e){\n"
                + "    v.fermataStopped = false;\n"
                + "    videoEvent(v, " + JS_VIDEO_PLAYING + ");\n"
                + "  });\n"
                + "  v.addEventListener('pause',function(e){\n"
                + "    if (!isPreview(v) && !v.fermataStopped) " + JS_EVENT + "(" + JS_VIDEO_PROGRESS
                + ", Math.floor(v.currentTime) + '|' + fermataVideoUrl());\n"
                + "    videoEvent(v, " + JS_VIDEO_PAUSED + ");\n"
                + "  });\n"
                + "  v.addEventListener('timeupdate',function(e){\n"
                + "    if (isPreview(v) || v.fermataStopped) return;\n"
                + "    var t = Math.floor(v.currentTime);\n"
                + "    if ((t % 5 != 0) || (t === v.fermataProgress)) return;\n"
                + "    v.fermataProgress = t;\n"
                + "    " + JS_EVENT + "(" + JS_VIDEO_PROGRESS + ", t + '|' + fermataVideoUrl());\n"
                + "  });\n"
                + "  v.addEventListener('ended',function(e){ videoEvent(v, " + JS_VIDEO_ENDED + "); });\n"
                + "  v.addEventListener('volumechange',function(e){\n"
                + "    if (!v.paused && !v.fermataPlaying && !isPreview(v)) videoEvent(v, " + JS_VIDEO_PLAYING + ");\n"
                + "  });\n"
                + "}\n"
                + "function fermataVideoUrl() {\n"
                + "  var h = location.href;\n"
                + "  if ((h.indexOf('/watch?') >= 0) || (h.indexOf('/shorts/') >= 0)) return h;\n"
                + "  var p = document.getElementById('movie_player') || document.querySelector('.html5-video-player');\n"
                + "  try {\n"
                + "    var d = p && p.getVideoData && p.getVideoData();\n"
                + "    if (d && d.video_id) return location.origin + '/watch?v=' + d.video_id;\n"
                + "  } catch (e) {}\n"
                + "  try {\n"
                + "    var u = p && p.getVideoUrl && p.getVideoUrl();\n"
                + "    if (u) return u;\n"
                + "  } catch (e) {}\n"
                + "  return '';\n"
                + "}\n"
                + "var lastFermataPath = window.location.pathname;\n"
                + "function checkFermataNav(){\n"
                + "  var p = window.location.pathname;\n"
                + "  if(p !== lastFermataPath){\n"
                + "    lastFermataPath = p;\n"
                + "    if(!/^\\/(watch|shorts|live|embed)/.test(p)){\n"
                + "      " + JS_EVENT + "(" + JS_PAGE_HOME + ", window.location.href);\n"
                + "    }\n"
                + "  }\n"
                + "}\n"
                + "if (!window.__fermataFullScreen) {\n"
                + "  window.__fermataFullScreen = true;\n"
                + "  document.addEventListener('fullscreenchange', function() {\n"
                + "    var e = document.fullscreenElement;\n"
                + "    " + JS_EVENT + "(" + JS_FULL_SCREEN + ", e ? e.tagName : null);\n"
                + "  });\n"
                + "}\n"
                + "if (!window.__fermataListenersInstalled) {\n"
                + "  window.__fermataListenersInstalled = true;\n"
                + "  window.addEventListener('popstate', checkFermataNav);\n"
                + "  window.addEventListener('yt-navigate-finish', checkFermataNav);\n"
                + "  (function findVideo(){\n"
                + "    checkFermataNav();\n"
                + "    var video=document.querySelectorAll('video');\n"
                + "    video.forEach(attachVideoListeners);\n"
                + "    setTimeout(findVideo,1000);\n"
                + "  })();\n"
                + "} else {\n"
                + "  document.querySelectorAll('video').forEach(attachVideoListeners);\n"
                + "}");
    }

    FutureSupplier<String> getVideoQualities() {
        Promise<String> p = js.getResultPromise();
        exec("javascript:(function(){\n" +
                "  try {\n" +
                "    var p = document.getElementById('movie_player') || document.querySelector('.html5-video-player');\n" +
                "    if (!p || typeof p.getAvailableQualityLevels !== 'function') {\n" +
                "      " + JS_EVENT + "(" + JS_VIDEO_QUALITIES + ", null);\n" +
                "      return;\n" +
                "    }\n" +
                "    var levels = p.getAvailableQualityLevels();\n" +
                "    var res = '';\n" +
                "    var current = window.__fermataManualQuality || ((typeof p.getPlaybackQuality === 'function') ? p.getPlaybackQuality() : null);\n" +
                "    if (levels && levels.length > 0) {\n" +
                "      for (var i = 0; i < levels.length; i++) {\n" +
                "        if (i > 0) res += ';';\n" +
                "        if (levels[i] === current) res += '*';\n" +
                "        var name = levels[i];\n" +
                "        if (name === 'highres') name = 'High Res';\n" +
                "        else if (name === 'hd2160') name = '4K';\n" +
                "        else if (name === 'hd1440') name = '2K';\n" +
                "        else if (name === 'hd1080') name = '1080p';\n" +
                "        else if (name === 'hd720') name = '720p';\n" +
                "        else if (name === 'large') name = '480p';\n" +
                "        else if (name === 'medium') name = '360p';\n" +
                "        else if (name === 'small') name = '240p';\n" +
                "        else if (name === 'tiny') name = '144p';\n" +
                "        res += name;\n" +
                "      }\n" +
                "      " + JS_EVENT + "(" + JS_VIDEO_QUALITIES + ", res);\n" +
                "    } else { " + JS_EVENT + "(" + JS_VIDEO_QUALITIES + ", null); }\n" +
                "  } catch(e) { " + JS_EVENT + "(" + JS_VIDEO_QUALITIES + ", null); }\n" +
                "})()");
        return p;
    }

    void setVideoQuality(int idx) {
        final String jsCode = "javascript:(function(){\n" +
                CLEAR_HIGHEST_VIDEO_QUALITY_JS +
                "  clearFermataQ();\n" +
                "  try {\n" +
                "    var p = document.getElementById('movie_player') || document.querySelector('.html5-video-player');\n" +
                "    if (!p) return;\n" +
                "    var levels = (typeof p.getAvailableQualityLevels === 'function') ? p.getAvailableQualityLevels() : null;\n" +
                "    if (levels && levels[" + idx + "]) {\n" +
                "      var q = levels[" + idx + "];\n" +
                "      window.__fermataManualQuality = q;\n" +
                "      if (typeof p.setPlaybackQualityRange === 'function') p.setPlaybackQualityRange(q, q);\n" +
                "      if (typeof p.setPlaybackQuality === 'function') p.setPlaybackQuality(q);\n" +
                "      if (window.Fermata && window.Fermata.forwardLog) window.Fermata.forwardLog('Manual quality locked: ' + q);\n" +
                "    }\n" +
                "  } catch(e) {\n" +
                "    console.error('Fermata Quality Switch Error:', e);\n" +
                "  }\n" +
                "})()";
        loadUrl(jsCode);
    }

    FutureSupplier<Long> getDuration() {
        return getMilliseconds("duration");
    }

    FutureSupplier<Long> getPosition() {
        return getMilliseconds("currentTime");
    }

    private FutureSupplier<Long> getMilliseconds(String value) {
        Promise<Long> p = new Promise<>();
        evaluateJavascript(
                "(function(){var v = document.querySelector('video'); return (v != null) ? v." + value + " : 0})();",
                v -> {
                    try {
                        p.complete((long) (Double.parseDouble(v) * 1000));
                    } catch (Exception ex) {
                        p.complete(0L);
                    }
                });
        return p;
    }

    void setPosition(long position) {
        double pos = position / 1000d;
        // Seek through YouTube's player API when available: setting currentTime on the media
        // element directly may be ignored or reverted by the player.
        evaluateJavascript(String.format(java.util.Locale.US, """
                (function() {
                  const s = %s;
                  const p = document.querySelector('#movie_player') || document.querySelector('.html5-video-player');
                  if (p && (typeof p.seekTo === 'function')) { p.seekTo(s, true); return; }
                  const v = document.querySelector('video');
                  if (v != null) v.currentTime = s;
                })();
                """, Double.toString(pos)), null);
    }

    FutureSupplier<Float> getSpeed() {
        Promise<Float> p = new Promise<>();
        evaluateJavascript("(function(){var v=document.querySelector('video'); return v?v.playbackRate:0})()", v -> {
            try {
                p.complete(Float.parseFloat(v));
            } catch (Exception e) {
                p.complete(1f);
            }
        });
        return p;
    }

    void setSpeed(float speed) {
        exec("javascript:var v=document.querySelector('video'); if(v) v.playbackRate=" + speed + ";");
    }

    FutureSupplier<String> getVideoTitle() {
        Promise<String> p = new Promise<>();
        // The page title is updated only some time after a video is opened, the player knows it already
        evaluateJavascript("""
                (function() {
                  var v = document.querySelector('video');
                  var p = v && v.closest('#movie_player');
                  var d = p && p.getVideoData && p.getVideoData();
                  return (d && d.title) || document.title;
                })()""", json -> {
            // evaluateJavascript() returns its result as JSON, so a string comes quoted and escaped
            try {
                Object v = new JSONTokener(json).nextValue();
                p.complete((v instanceof String) ? (String) v : null);
            } catch (JSONException ex) {
                p.complete(json);
            }
        });
        return p;
    }

    void setScale(YoutubeAddon.VideoScale scale) {
        getAddon().setScale(scale);
        String p = scale.prefName();
        exec("javascript:document.querySelectorAll('video').forEach(v=> v.style.objectFit = '" + p + "');");
    }

    private void cleanupEngine() {
        if (engine != null) {
            try {
                MainActivityDelegate a = MainActivityDelegate.getActivityDelegate(getContext()).peek();
                if (a != null) {
                    MediaSessionCallback cb = a.getMediaSessionCallback();
                    // [FIX] Only set to null if we are the current engine
                    if (cb != null && cb.getEngine() == engine) {
                        cb.setEngine(null);
                    }
                }
            } catch (Exception e) {
            }
            engine = null;
        }
    }

    @Override
    public void destroy() {
        Log.d("FERMATA_YT", "YoutubeWebView: FULL CLEANUP - Destroying instance");

        // 1. Cancel all Handler Loops (heartbeat, fullScreen)
        if (mainHandler != null)
            mainHandler.removeCallbacksAndMessages(null);
        if (fullScreenHandler != null)
            fullScreenHandler.removeCallbacksAndMessages(null);

        // 2. Clear Runnable references
        cancelFullScreenRequest();

        // 3. Cleanup Engine & Overlay View
        cleanupEngine();
        if (overlayView != null) {
            overlayView.detachFromParent();
            overlayView = null;
        }

        // 4. Release WebView resources
        setLayerType(View.LAYER_TYPE_NONE, null);
        try {
            stopLoading();
            loadUrl("about:blank");
        } catch (Exception e) {
        }

        if (activeInstance == this) {
            activeInstance = null;
        }

        super.destroy();
    }
}