package me.aap.fermata.addon.web.yt;

import me.aap.fermata.addon.web.FermataJsInterface;
import me.aap.fermata.addon.web.FermataWebView;
import me.aap.utils.async.Completable;
import me.aap.utils.async.Promise;
import me.aap.utils.log.Log;
import android.webkit.JavascriptInterface;
import android.os.Handler;
import android.os.Looper;

/**
 * @author Andrey Pavlenko
 */
public class YoutubeJsInterface extends FermataJsInterface {
    public static final int JS_VIDEO_FOUND = JS_LAST + 1;
    public static final int JS_VIDEO_PLAYING = JS_LAST + 2;
    public static final int JS_VIDEO_PAUSED = JS_LAST + 3;
    public static final int JS_VIDEO_ENDED = JS_LAST + 4;
    public static final int JS_VIDEO_QUALITIES = JS_LAST + 5;
    public static final int JS_PAGE_HOME = JS_LAST + 6;
    public static final int JS_FULL_SCREEN = JS_LAST + 7;
    public static final int JS_VIDEO_PROGRESS = JS_LAST + 8;
    
    private final YoutubeMediaEngine engine;
    
    // [FIX] Giữ tham chiếu trực tiếp đến YoutubeWebView để gọi hàm bật/tắt GPU
    private final YoutubeWebView ytWebView; 
    
    private Promise<String> result;

    public YoutubeJsInterface(FermataWebView webView, YoutubeMediaEngine engine) {
        super(webView);
        this.engine = engine;
        // [FIX] Ép kiểu và lưu lại
        if (webView instanceof YoutubeWebView) {
            this.ytWebView = (YoutubeWebView) webView;
        } else {
            this.ytWebView = null;
        }
    }
        
    Promise<String> getResultPromise() {
        if (result != null) result.cancel();
        return result = new Promise<>();
    }

    void pageRemoved() {
        engine.pageRemoved();
    }

    @JavascriptInterface  
    public void forwardLog(String message) {
        Log.d("FERMATA_JS", message);
    }

    @Override
    protected void handleEvent(int event, String data) {
        switch (event) {
            case JS_VIDEO_FOUND:
                Log.d("Video found");
                break;
                
            case JS_VIDEO_PLAYING:
                Log.d("Video playing");
                engine.playing(data);
                break;
                
            case JS_VIDEO_PAUSED:
                Log.d("Video paused");
                engine.paused();
                break;
                
            case JS_VIDEO_ENDED:
                Log.d("Video ended");
                if (ytWebView != null) ytWebView.getAddon().clearLastVideo(data);
                engine.ended();
                break;

            case JS_VIDEO_PROGRESS:
                saveProgress(data);
                break;

            case JS_PAGE_HOME:
                Log.d("FERMATA_JS", "JS reported Home page: " + data);
                if (ytWebView != null) {
                    ytWebView.onHomePage();
                }
                break;

            case JS_VIDEO_QUALITIES:
                Log.d("Video qualities: ", data);
                setResult(data);
                break;

            case JS_FULL_SCREEN:
                if (ytWebView != null) ytWebView.videoFullScreen = "VIDEO".equals(data);
                break;

            default:
                super.handleEvent(event, data);
        }
    }

    // data: "<position in seconds>|<video url>"
    private void saveProgress(String data) {
        if (ytWebView == null) return;
        YoutubeUrls.Progress p = YoutubeUrls.parseProgress(data);
        if (p == null) {
            Log.e("Invalid video progress: ", data);
            return;
        }
        ytWebView.getAddon().saveLastVideo(p.url(), p.sec());
    }

    private void setResult(String data) {
        Completable<String> r = result;
        result = null;
        if (r != null) r.complete(data);
        else Log.e("Unknown result recipient: ", data);
    }
}