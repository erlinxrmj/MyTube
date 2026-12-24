package app.flimmer.tv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Ersatz-Wiedergabe: spielt das Video über den offiziellen eingebetteten YouTube-Player
 * in einem unsichtbaren Browser ab. YouTube sieht dann einen ganz normalen Browser –
 * das klappt auch, wenn der normale Weg wegen „Bist du ein Bot?“ gesperrt ist.
 * Werbung wird blockiert (Werbe-Server gesperrt) bzw. sofort übersprungen, SponsorBlock läuft mit.
 */
public class EmbedPlayerActivity extends Activity {

    public static void open(Context c, String url) {
        Intent i = new Intent(c, EmbedPlayerActivity.class);
        i.putExtra("url", url);
        if (!(c instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    /** Adressen, die nur Werbung oder Werbe-Tracking liefern – werden leer beantwortet. */
    private static final String[] AD_PATTERNS = {
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "imasdk.googleapis.com",
            "google-analytics.com", "/pagead/", "/api/stats/ads", "/ptracking", "/get_midroll_info",
            "/youtubei/v1/log_event", "/generate_204", "adservice.google", "/ad_data_204",
    };

    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WebView web;
    private LinearLayout overlay;
    private TextView titleView, metaView, timeView, toast, errorText;
    private ProgressBar bar, loading;
    private LinearLayout errorBox;

    private String url, id;
    private Vid vid;
    private volatile double pos, dur;
    private volatile boolean paused, ad;
    private boolean destroyed;
    private boolean historyAdded;

    // ------------------------------------------------------------------ Aufbau

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Ui.fixScale(base));
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        url = getIntent().getStringExtra("url");
        id = Vid.idFromUrl(url);
        if (id == null) {
            finish();
            return;
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        web.setFocusable(false);
        web.setFocusableInTouchMode(false);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString(UA);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        web.addJavascriptInterface(new Bridge(), "MyTube");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                String u = req.getUrl().toString();
                for (String p : AD_PATTERNS) {
                    if (u.contains(p)) {
                        return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                    }
                }
                return null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                // Nicht von der Player-Seite wegnavigieren (z. B. Klick auf „Auf YouTube ansehen“)
                return req.isForMainFrame();
            }
        });
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));

        // Unten: Titel, Kanal, Fortschritt (wie im normalen Player)
        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xF2000000, 0x99000000, 0x00000000}));
        overlay.setPadding(Ui.dp(this, 56), Ui.dp(this, 120), Ui.dp(this, 56), Ui.dp(this, 30));
        titleView = Ui.lines(Ui.text(this, 24, Color.WHITE, Ui.medium(this)), 2);
        overlay.addView(titleView);
        metaView = Ui.lines(Ui.text(this, 15, 0xFFCCCCCC, Ui.regular(this)), 1);
        metaView.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 18));
        overlay.addView(metaView);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x55FFFFFF));
        overlay.addView(bar, new LinearLayout.LayoutParams(-1, Ui.dp(this, 6)));
        timeView = Ui.text(this, 15, Color.WHITE, Ui.regular(this));
        timeView.setPadding(0, Ui.dp(this, 10), 0, 0);
        overlay.addView(timeView);
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        toast = Ui.text(this, 15, Color.WHITE, Ui.medium(this));
        toast.setBackground(Ui.round(0xE6202020, Ui.dp(this, 22)));
        toast.setPadding(Ui.dp(this, 18), Ui.dp(this, 11), Ui.dp(this, 18), Ui.dp(this, 11));
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        tlp.setMargins(0, Ui.dp(this, 30), Ui.dp(this, 40), 0);
        root.addView(toast, tlp);
        toast.setVisibility(View.GONE);

        loading = new ProgressBar(this);
        loading.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        root.addView(loading, new FrameLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 56), Gravity.CENTER));

        errorBox = new LinearLayout(this);
        errorBox.setOrientation(LinearLayout.VERTICAL);
        errorBox.setGravity(Gravity.CENTER_HORIZONTAL);
        errorBox.setBackground(Ui.round(0xF0181818, Ui.dp(this, 20)));
        errorBox.setPadding(Ui.dp(this, 36), Ui.dp(this, 28), Ui.dp(this, 36), Ui.dp(this, 28));
        errorText = Ui.text(this, 17, Color.WHITE, Ui.medium(this));
        errorText.setGravity(Gravity.CENTER);
        errorText.setLineSpacing(Ui.dp(this, 4), 1f);
        errorBox.addView(errorText);
        root.addView(errorBox, new FrameLayout.LayoutParams(Ui.dp(this, 600), -2, Gravity.CENTER));
        errorBox.setVisibility(View.GONE);

        setContentView(root);

        Preview.stop();
        long startMs = App.db().position(id);
        int startSec = startMs > 15_000 ? (int) (startMs / 1000) : 0;
        // Eingebettet wie auf einer normalen Webseite (mit Herkunft/Referer) – direkt geöffnet
        // meldet YouTube sonst „Fehlercode 152“.
        web.loadDataWithBaseURL(ORIGIN + "/", hostPage(id, startSec), "text/html", "utf-8", null);
        if (startSec > 0) showToast("Fortgesetzt bei " + Fmt.time(startMs));

        loadInfo();
        loadSegments();
        showOverlay();
    }

    /** Titel und Kanal über die schlanke oEmbed-Schnittstelle (kein Player-Aufruf). */
    private void loadInfo() {
        Bg.run(() -> {
            Request req = new Request.Builder()
                    .url("https://www.youtube.com/oembed?format=json&url="
                            + URLEncoder.encode("https://www.youtube.com/watch?v=" + id, "UTF-8"))
                    .header("User-Agent", UA).build();
            try (Response r = DownloaderImpl.get().client().newCall(req).execute()) {
                ResponseBody body = r.body();
                if (!r.isSuccessful() || body == null) return null;
                JSONObject o = new JSONObject(body.string());
                Vid v = new Vid();
                v.id = id;
                v.url = "https://www.youtube.com/watch?v=" + id;
                v.title = o.optString("title", "");
                v.uploader = o.optString("author_name", null);
                v.uploaderUrl = o.optString("author_url", null);
                v.thumb = "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg";
                return v;
            }
        }, new Bg.Done<Vid>() {
            @Override
            public void ok(Vid v) {
                if (destroyed || v == null) return;
                vid = v;
                titleView.setText(v.title);
                metaView.setText((v.uploader == null ? "" : v.uploader + "  •  ") + "Ersatz-Wiedergabe, werbefrei");
                if (!historyAdded) {
                    historyAdded = true;
                    App.db().addHistory(v);
                }
            }
        });
    }

    private void loadSegments() {
        Bg.run(() -> SponsorBlock.fetch(id), new Bg.Done<List<SponsorBlock.Segment>>() {
            @Override
            public void ok(List<SponsorBlock.Segment> segs) {
                if (destroyed || segs.isEmpty()) return;
                try {
                    JSONArray arr = new JSONArray();
                    for (SponsorBlock.Segment sg : segs) {
                        JSONArray a = new JSONArray();
                        a.put(sg.startMs / 1000.0);
                        a.put(sg.endMs / 1000.0);
                        a.put(sg.label());
                        arr.put(a);
                    }
                    web.evaluateJavascript("window.__seg=" + arr + ";", null);
                } catch (Exception ignored) {
                }
            }
        });
    }

    private static final String ORIGIN = "https://app.mytube.tv";

    /**
     * Kleine Webseite mit dem offiziellen YouTube-Player (IFrame-API). Steuert Wiedergabe,
     * SponsorBlock und meldet den Zustand an die App. Werbe-Anfragen blockiert der WebViewClient.
     */
    private static String hostPage(String id, int startSec) {
        return "<!DOCTYPE html><html><head><meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<meta name=referrer content=strict-origin-when-cross-origin>"
                + "<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}"
                + "#p,iframe{position:fixed;inset:0;width:100%;height:100%;border:0}</style></head><body>"
                + "<div id=p></div><script>"
                + "window.__seg=window.__seg||[];var P=null,ready=false,err=false;"
                + "function onYouTubeIframeAPIReady(){P=new YT.Player('p',{width:'100%',height:'100%',videoId:'" + id + "',"
                + "playerVars:{autoplay:1,controls:0,rel:0,playsinline:1,iv_load_policy:3,fs:0,disablekb:1,"
                + "cc_load_policy:0,start:" + startSec + ",origin:'" + ORIGIN + "',widget_referrer:'" + ORIGIN + "/'},"
                + "events:{onReady:function(e){ready=true;e.target.unMute();e.target.setVolume(100);e.target.playVideo();},"
                + "onError:function(e){err=true;MyTube.error('Fehlercode '+e.data);}}});}"
                + "window.v={get paused(){var s=P.getPlayerState();return s!==1&&s!==3;},"
                + "play:function(){P.playVideo();},pause:function(){P.pauseVideo();},"
                + "get currentTime(){return P.getCurrentTime()||0;},set currentTime(x){P.seekTo(x,true);},"
                + "get duration(){return P.getDuration()||0;}};"
                + "setInterval(function(){if(!ready||err||!P.getPlayerState)return;"
                + "var t=v.currentTime,d=v.duration;"
                + "if(P.getPlayerState()===1){for(var i=0;i<window.__seg.length;i++){var s=window.__seg[i];"
                + "if(t>=s[0]&&t<s[1]-0.4){P.seekTo(s[1],true);MyTube.skipped(s[2]);}}}"
                + "MyTube.state(t,d,v.paused,false);},400);"
                + "</script><script src='https://www.youtube.com/iframe_api'></script></body></html>";
    }

    private void js(String code) {
        if (web != null) web.evaluateJavascript("(function(){if(!window.P||!P.getPlayerState)return;" + code + "})();", null);
    }

    // ------------------------------------------------------------------ Rückmeldungen aus dem Player

    private class Bridge {
        @JavascriptInterface
        public void state(double p, double d, boolean pa, boolean a) {
            pos = p;
            dur = d;
            paused = pa;
            ad = a;
            handler.post(EmbedPlayerActivity.this::updateUi);
        }

        @JavascriptInterface
        public void skipped(String label) {
            handler.post(() -> showToast("Übersprungen: " + label));
        }

        @JavascriptInterface
        public void error(String text) {
            handler.post(() -> showError(text));
        }
    }

    private boolean ended;

    private void updateUi() {
        if (destroyed) return;
        if (dur > 0 && pos > 0) loading.setVisibility(View.GONE);
        if (dur > 0) {
            bar.setProgress((int) (1000 * pos / dur));
            timeView.setText(Fmt.time((long) (pos * 1000)) + "  /  " + Fmt.time((long) (dur * 1000))
                    + (ad ? "   •   Werbung wird übersprungen …" : ""));
        }
        if (paused && !ad) showOverlay();
        if (!ended && dur > 0 && pos >= dur - 0.6 && !ad) {
            ended = true;
            if (id != null) App.db().savePosition(id, (long) (dur * 1000));
            finish();
        }
    }

    private final Runnable hideOverlay = () -> {
        if (!paused) overlay.animate().alpha(0f).setDuration(250).start();
    };

    private void showOverlay() {
        overlay.animate().cancel();
        overlay.setAlpha(1f);
        handler.removeCallbacks(hideOverlay);
        handler.postDelayed(hideOverlay, 4000);
    }

    private final Runnable hideToast = () -> toast.setVisibility(View.GONE);

    private void showToast(String t) {
        toast.setText(t);
        toast.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideToast);
        handler.postDelayed(hideToast, 2600);
    }

    private void showError(String text) {
        if (errorBox.getVisibility() == View.VISIBLE) return;
        loading.setVisibility(View.GONE);
        String t = text == null ? "" : text.trim();
        errorText.setText("Dieses Video lässt sich hier leider nicht abspielen.\n"
                + (t.isEmpty() ? "" : "(" + t + ")\n") + "Zurück-Taste drücken.");
        errorBox.setVisibility(View.VISIBLE);
    }

    // ------------------------------------------------------------------ Fernbedienung

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (code == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP) finish();
            return true;
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) {
            return isOwnKey(code) || super.dispatchKeyEvent(e);
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (e.getRepeatCount() == 0) js("if(v.paused)v.play();else v.pause();");
                showOverlay();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                js("v.play();");
                showOverlay();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                js("v.pause();");
                showOverlay();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                js("v.currentTime=Math.max(0,v.currentTime-10);");
                showOverlay();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                js("v.currentTime=Math.min(v.duration-1,v.currentTime+10);");
                showOverlay();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_MENU:
                showOverlay();
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    private static boolean isOwnKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_MENU:
                return true;
            default:
                return false;
        }
    }

    // ------------------------------------------------------------------ Lebenszyklus

    private void savePosition() {
        if (id != null && pos > 5 && !ended) App.db().savePosition(id, (long) (pos * 1000));
    }

    @Override
    protected void onPause() {
        super.onPause();
        savePosition();
        js("v.pause();");
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        handler.removeCallbacksAndMessages(null);
        if (web != null) {
            web.loadUrl("about:blank");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
