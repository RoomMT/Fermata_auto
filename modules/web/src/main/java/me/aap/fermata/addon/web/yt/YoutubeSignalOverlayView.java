package me.aap.fermata.addon.web.yt;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

import me.aap.utils.log.Log;

/**
 * Overlay widget displaying real-time WiFi link speed and internet latency.
 * Decoupled from YoutubeWebView to ensure clean codebase and easy upstream updates.
 */
public class YoutubeSignalOverlayView extends View {

    public interface OnWidgetClickListener {
        void onWidgetClicked();
    }

    private static final float WIDGET_X = 3f;
    private static final float WIDGET_Y = 2f;
    private static final float WIDGET_WIDTH = 85f;
    private static final float WIDGET_HEIGHT = 45f;

    private int linkLevel = 0;
    private int internetLevel = 0;

    private Paint pBg, pInactive, pRed, pOrange, pGreen, pX, pSmallX;
    private final RectF bgRect = new RectF(0, 0, WIDGET_WIDTH, WIDGET_HEIGHT);

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Handler signalHandler = new Handler(Looper.getMainLooper());
    private static final java.util.concurrent.ExecutorService internetCheckExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "YtSignalChecker");
                t.setDaemon(true);
                return t;
            });
    private boolean isMonitoring = false;

    private OnWidgetClickListener clickListener;

    private final Runnable signalUpdater = new Runnable() {
        @Override
        public void run() {
            if (!isMonitoring) return;
            updateLinkSpeed();
            checkRealInternet();
            if (getVisibility() == View.VISIBLE) {
                invalidate();
            }
            signalHandler.postDelayed(this, 15000);
        }
    };

    public YoutubeSignalOverlayView(Context context) {
        super(context);
        init();
    }

    public YoutubeSignalOverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public void setOnWidgetClickListener(OnWidgetClickListener listener) {
        this.clickListener = listener;
    }

    private void init() {
        pBg = new Paint();
        pBg.setColor(Color.parseColor("#B3000000"));
        pBg.setStyle(Paint.Style.FILL);
        pBg.setAntiAlias(true);

        pInactive = new Paint();
        pInactive.setColor(Color.parseColor("#555555"));
        pInactive.setStyle(Paint.Style.FILL);
        pInactive.setAntiAlias(true);

        pRed = new Paint();
        pRed.setColor(Color.parseColor("#F44336"));
        pRed.setStyle(Paint.Style.FILL);
        pRed.setAntiAlias(true);

        pOrange = new Paint();
        pOrange.setColor(Color.parseColor("#FF9800"));
        pOrange.setStyle(Paint.Style.FILL);
        pOrange.setAntiAlias(true);

        pGreen = new Paint();
        pGreen.setColor(Color.parseColor("#4CAF50"));
        pGreen.setStyle(Paint.Style.FILL);
        pGreen.setAntiAlias(true);

        pX = new Paint();
        pX.setColor(Color.RED);
        pX.setStrokeWidth(6f);
        pX.setAntiAlias(true);
        pX.setStrokeCap(Paint.Cap.ROUND);

        pSmallX = new Paint(pX);
        pSmallX.setStrokeWidth(2.5f);
    }

    public void startMonitoring() {
        if (isMonitoring) return;
        isMonitoring = true;
        signalHandler.removeCallbacks(signalUpdater);
        signalHandler.post(signalUpdater);
    }

    public void stopMonitoring() {
        isMonitoring = false;
        signalHandler.removeCallbacks(signalUpdater);
    }

    public void attachToParent(ViewGroup parentView) {
        if (parentView == null) return;
        try {
            if (getParent() != null) {
                ((ViewGroup) getParent()).removeView(this);
            }

            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    (int) WIDGET_WIDTH,
                    (int) WIDGET_HEIGHT);
            params.gravity = Gravity.TOP | Gravity.START;
            params.topMargin = (int) WIDGET_Y;
            params.leftMargin = (int) WIDGET_X;

            setX(WIDGET_X);
            setY(WIDGET_Y);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                setElevation(1000f);
            }

            parentView.addView(this, params);
            bringToFront();
            startMonitoring();
            Log.d("FERMATA_YT", "Signal overlay attached to parent");
        } catch (Exception e) {
            Log.e("FERMATA_YT", "Error attaching signal overlay: " + e.getMessage());
        }
    }

    public void detachFromParent() {
        stopMonitoring();
        try {
            if (getParent() instanceof ViewGroup vg) {
                vg.removeView(this);
            }
        } catch (Exception e) {
            Log.e("FERMATA_YT", "Error detaching signal overlay: " + e.getMessage());
        }
    }

    private Paint getPaintForLevel(int level) {
        if (level <= 2) return pRed;
        if (level <= 4) return pOrange;
        return pGreen;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawRoundRect(bgRect, 5, 5, pBg);

        float totalBars = 6f;
        float gap = 4f;
        float paddingSide = 8f;
        float contentWidth = WIDGET_WIDTH - (paddingSide * 2);
        float barWidth = (contentWidth - (gap * (totalBars - 1))) / totalBars;
        float barBottomY = WIDGET_HEIGHT - 12f;
        float maxBarH = barBottomY - 4f;

        Paint barPaint = getPaintForLevel(internetLevel);

        for (int i = 1; i <= 6; i++) {
            float left = paddingSide + (i - 1) * (barWidth + gap);
            float right = left + barWidth;
            float barHeight = maxBarH * (i / totalBars);
            float top = barBottomY - barHeight;

            if (i == 1) {
                // Draw T-shaped Antenna (always column 1)
                Paint p = (internetLevel == 0) ? pRed : barPaint;
                float antennaHeight = maxBarH;
                float strokeWidth = barWidth * 2f / 3f;
                float topWidth = strokeWidth * 2.5f;

                float centerX = left + (barWidth / 2f);
                float stemLeft = centerX - (strokeWidth / 2f);
                float stemRight = centerX + (strokeWidth / 2f);
                float topY = barBottomY - antennaHeight;

                // Draw Stem
                canvas.drawRect(stemLeft, topY, stemRight, barBottomY, p);

                // Draw Top Horizontal Bar
                float topBarLeft = centerX - (topWidth / 2f);
                float topBarRight = centerX + (topWidth / 2f);
                canvas.drawRect(topBarLeft, topY, topBarRight, topY + strokeWidth, p);
            } else if (internetLevel == 0 && i == 2) {
                // Draw small red 'X' on 2nd bar when internet is lost
                float cx = left + barWidth / 2f;
                float cy = barBottomY - barWidth / 2f;
                float halfSize = barWidth / 2f;
                canvas.drawLine(cx - halfSize, cy - halfSize, cx + halfSize, cy + halfSize, pSmallX);
                canvas.drawLine(cx + halfSize, cy - halfSize, cx - halfSize, cy + halfSize, pSmallX);
            } else {
                Paint p = (internetLevel == 0) ? pInactive : ((i <= internetLevel) ? barPaint : pInactive);
                canvas.drawRect(left, top, right, barBottomY, p);
            }
        }
        drawDots(canvas);
    }

    private void drawDots(Canvas canvas) {
        float totalBars = 6f;
        float gap = 4f;
        float paddingSide = 8f;
        float contentWidth = WIDGET_WIDTH - (paddingSide * 2);
        float barWidth = (contentWidth - (gap * (totalBars - 1))) / totalBars;
        float dotCenterY = WIDGET_HEIGHT - 5f;
        float dotRadius = barWidth / 2.5f;
        Paint dotActivePaint = getPaintForLevel(linkLevel);

        for (int i = 1; i <= 6; i++) {
            float centerX = paddingSide + (i - 1) * (barWidth + gap) + (barWidth / 2);
            Paint p = (i <= linkLevel) ? dotActivePaint : pInactive;
            if (linkLevel == 0 && i == 1)
                p = pRed;
            canvas.drawCircle(centerX, dotCenterY, dotRadius, p);
        }
    }

    private void updateLinkSpeed() {
        try {
            Context ctx = getContext();
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                linkLevel = 0;
                return;
            }
            NetworkCapabilities nc = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
                nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (nc != null) {
                int downSpeed = nc.getLinkDownstreamBandwidthKbps();
                if (downSpeed >= 100000) linkLevel = 6;
                else if (downSpeed >= 60000) linkLevel = 5;
                else if (downSpeed >= 30000) linkLevel = 4;
                else if (downSpeed >= 15000) linkLevel = 3;
                else if (downSpeed >= 5000) linkLevel = 2;
                else linkLevel = 1;
            } else {
                linkLevel = 0;
            }
        } catch (Exception e) {
            linkLevel = 1;
        }
    }

    private void checkRealInternet() {
        internetCheckExecutor.execute(() -> {
            int quality = 0;
            try {
                long startTime = System.currentTimeMillis();
                Socket socket = new Socket();
                socket.connect(new InetSocketAddress("8.8.8.8", 53), 2000);
                socket.close();
                long latency = System.currentTimeMillis() - startTime;
                if (latency < 25) quality = 6;
                else if (latency < 50) quality = 5;
                else if (latency < 150) quality = 4;
                else if (latency < 450) quality = 3;
                else if (latency < 1500) quality = 2;
                else quality = 1;
            } catch (IOException e) {
                quality = 0;
            }
            final int finalQuality = quality;
            mainHandler.post(() -> {
                if (!isMonitoring) return;
                internetLevel = finalQuality;
                if (getVisibility() == View.VISIBLE) {
                    invalidate();
                }
            });
        });
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_UP) {
            if (clickListener != null) {
                clickListener.onWidgetClicked();
            }
        }
        return true;
    }
}
