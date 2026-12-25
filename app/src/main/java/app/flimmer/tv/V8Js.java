package app.flimmer.tv;

import android.annotation.SuppressLint;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.schabi.newpipe.extractor.utils.JavaScriptInterpreter;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Entschlüsselt die Video-Links mit der schnellen JavaScript-Maschine des eingebauten
 * Browsers (V8, wie in Chrome) statt mit dem langsamen Rhino. Auf dem Fernseher ist das
 * hundertfach schneller: Millisekunden statt Minuten.
 * Klappt es aus irgendeinem Grund nicht, übernimmt {@link FastJs} (Rhino).
 */
final class V8Js implements JavaScriptInterpreter {

    private final FastJs fallback = new FastJs();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, String> loaded = new HashMap<>();
    private WebView web;
    private final CountDownLatch pageReady = new CountDownLatch(1);
    private volatile boolean broken;
    private int counter;

    @Override
    public String run(String code, String functionName, String... parameters) {
        if (broken || Looper.myLooper() == Looper.getMainLooper()) {
            long t0 = System.currentTimeMillis();
            String r = fallback.run(code, functionName, parameters);
            Diag.log("Rhino " + functionName + " " + (System.currentTimeMillis() - t0) + "ms");
            return r;
        }
        try {
            String id;
            synchronized (this) {
                id = loaded.get(code);
                if (id == null) {
                    id = "mt" + (++counter);
                    // In eine eigene Funktion packen, damit sich Signatur- und n-Skript nicht stören
                    String js = "(function(){\n" + code + "\n;window." + id + "=" + functionName
                            + ";})();'ok'";
                    long t0 = System.currentTimeMillis();
                    String r = eval(js, 15);
                    if (r == null || !r.contains("ok")) throw new IllegalStateException("Laden: " + r);
                    loaded.put(code, id);
                    Diag.log("V8 " + functionName + " geladen " + (System.currentTimeMillis() - t0) + "ms");
                }
            }
            StringBuilder call = new StringBuilder("String(window.").append(id).append("(");
            for (int i = 0; i < parameters.length; i++) {
                if (i > 0) call.append(',');
                call.append(JSONObject.quote(parameters[i]));
            }
            call.append("))");
            String r = eval(call.toString(), 5);
            if (r == null || r.equals("null")) throw new IllegalStateException("leeres Ergebnis");
            return new JSONArray("[" + r + "]").getString(0);
        } catch (Exception e) {
            android.util.Log.w("MyTube", "V8 nicht nutzbar, nehme Rhino", e);
            Diag.log("V8 Fehler: " + e.getMessage());
            broken = true;
            return fallback.run(code, functionName, parameters);
        }
    }

    /** Führt JavaScript im unsichtbaren Browser aus und wartet auf das Ergebnis (als JSON). */
    @SuppressLint("SetJavaScriptEnabled")
    private String eval(String js, int timeoutSec) throws Exception {
        final String[] out = {null};
        final CountDownLatch done = new CountDownLatch(1);
        main.post(() -> {
            if (web != null) return;
            web = new WebView(App.get());
            web.getSettings().setJavaScriptEnabled(true);
            web.getSettings().setBlockNetworkLoads(true);
            web.setWebViewClient(new android.webkit.WebViewClient() {
                @Override
                public void onPageFinished(WebView view, String url) {
                    pageReady.countDown();
                }
            });
            web.loadDataWithBaseURL("https://localhost/", "<html><body></body></html>", "text/html", "utf-8", null);
        });
        if (!pageReady.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Browser startet nicht");
        main.post(() -> {
            try {
                web.evaluateJavascript(js, v -> {
                    out[0] = v;
                    done.countDown();
                });
            } catch (Throwable t) {
                done.countDown();
            }
        });
        if (!done.await(timeoutSec, TimeUnit.SECONDS)) throw new IllegalStateException("Zeitüberschreitung");
        return out[0];
    }
}
