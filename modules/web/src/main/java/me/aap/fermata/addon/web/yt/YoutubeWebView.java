package me.aap.fermata.addon.web.yt;

import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_EVENT;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_ENDED;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_FOUND;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_PAUSED;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_PLAYING;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_QUALITIES;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebSettings;

import java.util.List;

import me.aap.fermata.BuildConfig;
import me.aap.fermata.addon.web.FermataJsInterface;
import me.aap.fermata.addon.web.FermataWebView;
import me.aap.fermata.media.service.MediaSessionCallback;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.async.Promise;
import me.aap.utils.log.Log;
import me.aap.utils.pref.PreferenceStore;

public class YoutubeWebView extends FermataWebView {

    private static final String CLEAR_HIGHEST_VIDEO_QUALITY_JS =
            "function clearFermataQ() {\n" +
                    "  if (!window.__fermataQ) return;\n" +
                    "  if (window.__fermataQ.timeout) clearTimeout(window.__fermataQ.timeout);\n" +
                    "  if (window.__fermataQ.player && window.__fermataQ.handler) {\n" +
                    "    try { window.__fermataQ.player.removeEventListener('onStateChange', window.__fermataQ.handler); } catch(e) {}\n" +
                    "  }\n" +
                    "  window.__fermataQ = null;\n" +
                    "}\n";

    public static YoutubeWebView activeInstance;
    private YoutubeJsInterface js;
    private YoutubeMediaEngine engine;
    private static final String PLAYER_ID = "movie_player";
    private final Handler fullScreenHandler = new Handler(Looper.getMainLooper());
    private boolean isProcessingFullScreen = false; // Biến chặn Loop
    private Runnable fullScreenRunnable;

    // --- CẤU HÌNH WIDGET ĐO SÓNG (Độc lập trong YoutubeSignalOverlayView) ---
    private YoutubeSignalOverlayView overlayView;

    private static final long FULL_SCREEN_DELAY_MS = 6000;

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
        if (overlayView != null) {
            overlayView.detachFromParent();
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
    // LOGIC FULLSCREEN (HYBRID: Block Native API + Click Button)
    // =========================================================================

    private boolean isFullScreenRequested = false;

    private void cancelFullScreenRequest() {
        if (fullScreenRunnable != null) {
            fullScreenHandler.removeCallbacks(fullScreenRunnable);
            fullScreenRunnable = null;
        }
        isFullScreenRequested = false;
    }

    @Override
    protected boolean requestFullScreen() {
        // Nếu đang xử lý hoặc đang trong delay thì không chạy lại nữa
        if (isProcessingFullScreen || isFullScreenRequested)
            return true;

        cancelFullScreenRequest();
        isFullScreenRequested = true;

        fullScreenRunnable = new Runnable() {
            @Override
            public void run() {
                isFullScreenRequested = false;
                if (isShown() && hasWindowFocus()) {
                    isProcessingFullScreen = true; // Đánh dấu bắt đầu thực thi JS
                    executeRequestFullScreenJs();

                    // Sau khi thực thi xong, cho phép nhận lệnh tiếp theo sau 3 giây
                    // (để tránh các sự kiện thừa từ YouTube gọi lại)
                    fullScreenHandler.postDelayed(() -> isProcessingFullScreen = false, 3000);
                }
                fullScreenRunnable = null;
            }
        };

        fullScreenHandler.postDelayed(fullScreenRunnable, FULL_SCREEN_DELAY_MS);
        return true;
    }

    private void executeRequestFullScreenJs() {
        final String JS_SMART_RESUME = "javascript:(function() {" +
                "  var path = window.location.pathname;" +
                "  if (!path.includes('/watch') && !path.includes('/shorts')) return;" +

                "  function tryFullscreen() {" +
                // Kiểm tra xem có đang chạy quảng cáo không (Ad-aware check)
                "    var adContainer = document.querySelector('.ad-showing, .video-ads, ytd-player-legacy-desktop-watch-ads-renderer');" +
                "    if (adContainer && adContainer.offsetParent !== null) return false;" +

                "    var v = document.querySelector('video');" +
                "    var isFull = !!(document.fullscreenElement || document.webkitFullscreenElement);" +
                "    if (!v || isFull) return false;" +

                // Kiểm tra video chính đã sẵn sàng chưa
                "    if (v.readyState >= 2) {" +
                "      if (v.webkitRequestFullscreen) v.webkitRequestFullscreen();" +
                "      else if (v.requestFullscreen) v.requestFullscreen();" +
                "      return true;" +
                "    }" +
                "    return false;" +
                "  }" +

                // 1. Thử ngay lập tức
                "  if (!tryFullscreen()) {" +
                // 2. Nếu không được (do ad đang chạy hoặc resume chưa kịp load), thử lại liên tục qua interval thông minh
                "    var count = 0;" +
                "    var retry = setInterval(function() {" +
                "      count++;" +
                "      if (tryFullscreen() || count > 10) clearInterval(retry);" +
                "    }, 1000);" +
                "  }" +

                // 3. ÉP PLAY (Luôn thực hiện để kích hoạt âm thanh/hình ảnh sau ad)
                "  setTimeout(function() {" +
                "    var adContainer = document.querySelector('.ad-showing, .video-ads');" +
                "    var v = document.querySelector('video');" +
                "    if (v && v.paused && (!adContainer || adContainer.offsetParent === null)) v.play();" +
                "  }, 1000);" +
                "})();";

        exec(JS_SMART_RESUME);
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
        super.onResume();
        resumeTimers();
        cancelFullScreenRequest();
    }

    @Override
    public void onResume() {
        super.onResume();
        resumeTimers();

        // [FIX] Chỉ Sync Engine khi thực sự đang hiển thị (để tránh cướp session của
        // TV)
        if (isShown()) {
            syncEngine();
        }

        exec("javascript:(function(){ if(window.__fermataAudioCtx) window.__fermataAudioCtx.resume(); })()");
        requestFullScreen();
    }

    @Override
    protected void pageLoaded(String uri) {
        attachListeners();
        injectSponsorBlock();
        CookieManager.getInstance().flush();
        resumeTimers();
        if (engine != null && MainActivityDelegate.get(getContext()) != null) {
            MediaSessionCallback cb = MainActivityDelegate.get(getContext()).getMediaSessionCallback();
            if (cb != null)
                cb.setEngine(engine);
        }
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
                "  var state = window.__fermataQ = { player: null, handler: null, timeout: null, attempts: 0 };\n" +
                "  function getPlayer() {\n" +
                "    return document.querySelector('#movie_player') || document.querySelector('.html5-video-player');\n" +
                "  }\n" +
                "  function applyHighest(p) {\n" +
                "    if (!p || typeof p.getAvailableQualityLevels !== 'function') return false;\n" +
                "    var levels = p.getAvailableQualityLevels();\n" +
                "    if (!levels || levels.length === 0) return false;\n" +
                "    var best = null;\n" +
                "    for (var i = 0; i < levels.length; i++) {\n" +
                "      if (levels[i] !== 'auto') { best = levels[i]; break; }\n" +
                "    }\n" +
                "    if (!best) return false;\n" +
                "    if (p.getPlaybackQuality && p.getPlaybackQuality() === best) return true;\n" +
                "    if (typeof p.setPlaybackQualityRange === 'function') p.setPlaybackQualityRange(best, best);\n" +
                "    else if (typeof p.setPlaybackQuality === 'function') p.setPlaybackQuality(best);\n" +
                "    else return false;\n" +
                "    return true;\n" +
                "  }\n" +
                "  function install() {\n" +
                "    var p = getPlayer();\n" +
                "    if (!p || typeof p.addEventListener !== 'function') {\n" +
                "      if (++state.attempts < 50) state.timeout = setTimeout(install, 200);\n" +
                "      return;\n" +
                "    }\n" +
                "    state.player = p;\n" +
                "    state.handler = function(s) {\n" +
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
                "})();");
    }

    private void exec(String js) {
        resumeTimers();
        mainHandler.post(() -> loadUrl(js));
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
        exec("javascript:var v=document.querySelector('video'); if(v) v.pause();");
        cancelFullScreenRequest();
    }

    void prev() {
        prevNext(false);
    }

    void next() {
        prevNext(true);
    }

    private void prevNext(boolean next) {
        String js = "javascript:(function(){ var p=document.getElementById('movie_player'); if(p&&p.nextVideo&&p.previousVideo){ if("
                + next + ") p.nextVideo(); else p.previousVideo(); }else{ var btn=document.querySelector('"
                + (next ? ".ytp-next-button" : ".ytp-prev-button") + "'); if(btn) btn.click(); } })()";
        exec(js);
        requestFullScreen();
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
                MainActivityDelegate a = MainActivityDelegate.get(getContext());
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
        MainActivityDelegate a = MainActivityDelegate.get(getContext());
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
        exec("javascript:\nfunction attachVideoListeners(v){ if(v.getAttribute('FermataAttached')==='true')return; v.setAttribute('FermataAttached','true'); v.setAttribute('playsinline','true'); v.setAttribute('style','object-fit:"
                + scale + "');\n" + debug + " if((v.currentTime>0)&&!v.paused&&!v.ended) " + JS_EVENT + "("
                + JS_VIDEO_PLAYING + ",v.currentSrc);\n v.addEventListener('playing',function(e){" + JS_EVENT + "("
                + JS_VIDEO_PLAYING + ",v.currentSrc);});\n v.addEventListener('pause',function(e){" + JS_EVENT + "("
                + JS_VIDEO_PAUSED
                + ",v.currentSrc);});\n }\nfunction findVideo(){ var video=document.querySelectorAll('video'); video.forEach(attachVideoListeners);\n setTimeout(findVideo,1000);\n}\nfindVideo();");
    }

    FutureSupplier<String> getVideoQualities() {
        Promise<String> p = js.getResultPromise();
        exec("javascript:(function(){\n" +
                "  try {\n" +
                "    var p = document.getElementById('movie_player');\n" +
                "    var levels = p.getAvailableQualityLevels();\n" +
                "    var res = '';\n" +
                "    var current = p.getPlaybackQuality();\n" +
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
        final String jsCode = "javascript:(function(){" +
                "  try {" +
                "    var p = document.getElementById('movie_player');" +
                "    if (!p) return;" +
                "    var currentPos = p.getCurrentTime();" +
                "    var levels = p.getAvailableQualityLevels();" +
                "    var qualityChanged = false;" +
                "    var playerState = p.getPlayerState();" +
                "    if (levels && levels[" + idx + "]) {" +
                "      var q = levels[" + idx + "];" +
                "      if (p.getPlaybackQuality() !== q) {" +
                "        p.setPlaybackQualityRange(q);" +
                "        p.setPlaybackQuality(q);" +
                "        qualityChanged = true;" +
                "      }" +
                "    }" +
                "    if (qualityChanged) {" +
                "      if (playerState !== 1) {" +
                "        setTimeout(function() { p.playVideo(); }, 300);" +
                "      }" +
                "    } else if (playerState === 2) {" +
                "      p.playVideo();" +
                "    }" +
                "  } catch(e) {" +
                "    console.error('Fermata Quality Switch Error:', e);" +
                "  }" +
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
        exec("javascript:var v=document.querySelector('video'); if(v) v.currentTime=" + (position / 1000f) + ";");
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
        evaluateJavascript("document.title", p::complete);
        return p;
    }

    void setScale(YoutubeAddon.VideoScale scale) {
        getAddon().setScale(scale);
        String p = scale.prefName();
        exec("javascript:document.querySelectorAll('video').forEach(v=> v.setAttribute('style', 'object-fit:" + p
                + "'));");
    }

    private void cleanupEngine() {
        if (engine != null) {
            try {
                MainActivityDelegate a = MainActivityDelegate.get(getContext());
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