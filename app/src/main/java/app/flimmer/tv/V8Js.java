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
    /** Nach zwei Fehlern in Folge kurz Rhino nehmen, dann V8 wieder versuchen (nicht für immer langsam bleiben). */
    private volatile int failures;
    private volatile long brokenUntil;
    private int counter;

    @Override
    public String run(String code, String functionName, String... parameters) {
        if (System.currentTimeMillis() < brokenUntil || Looper.myLooper() == Looper.getMainLooper()) {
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
                    // Abgeschirmt ausführen: Das Skript setzt z. B. „location“ – im echten Browser
                    // würde das die Seite wechseln und alles Geladene löschen („leeres Ergebnis“).
                    // Mit with(fg) landen solche Zuweisungen in einem eigenen Objekt statt im Browser.
                    long t0 = System.currentTimeMillis();
                    String fixed = PlayerJs.patch(code, functionName);
                    // Weg A: im echten Browser-Umfeld (wie auf youtube.com), nur der Seitenwechsel
                    // durch „location = …“ wird entfernt.
                    String a = "(function(){try{(function(){\n"
                            + fixed.replace("globalThis.location = new URL(\"https://www.youtube.com\");", "")
                            + "\n;window." + id + "=" + functionName + ";})();"
                            + "return typeof window." + id + "==='function'?'ok':'fehlt'}catch(e){return 'FEHLER:'+e}})()";
                    String r = eval(a, 15);
                    if (r == null || !r.contains("ok")) {
                        Diag.log("V8 Weg A: " + shortErr(r));
                        // Weg B: abgeschirmt, eingebaute Funktionen an das echte Fenster gebunden
                        String b = "(function(){try{var __mtW=window;var __mtS={};"
                                + "Object.getOwnPropertyNames(window).forEach(function(k){"
                                + "if(/^(location|window|self|globalThis|document|navigator|top|parent|frames|opener|frameElement|__mt.*)$/.test(k))return;"
                                + "try{var v=window[k];__mtS[k]=(typeof v==='function'&&/^[a-z]/.test(k))?v.bind(window):v}catch(e){}});"
                                + "__mtS.globalThis=__mtS;"
                                + "(function(){with(__mtS){\n" + fixed + "\n;__mtS.__mt=" + functionName + ";}}).call(__mtS);"
                                + "__mtW." + id + "=__mtS.__mt;"
                                + "return typeof window." + id + "==='function'?'ok':'fehlt'}catch(e){return 'FEHLER:'+e}})()";
                        r = eval(b, 15);
                        if (r == null || !r.contains("ok")) throw new IllegalStateException("Laden B: " + shortErr(r));
                    }
                    loaded.put(code, id);
                    Diag.log("V8 " + functionName + " geladen " + (System.currentTimeMillis() - t0) + "ms");
                }
            }
            StringBuilder call = new StringBuilder("(function(){try{return String(window.").append(id).append("(");
            for (int i = 0; i < parameters.length; i++) {
                if (i > 0) call.append(',');
                call.append(JSONObject.quote(parameters[i]));
            }
            call.append("))}catch(e){return 'FEHLER:'+e}})()");
            String r = eval(call.toString(), 5);
            if (r == null || r.equals("null")) throw new IllegalStateException("leeres Ergebnis");
            String v = new JSONArray("[" + r + "]").getString(0);
            if (v.startsWith("FEHLER:")) throw new IllegalStateException(v);
            failures = 0;
            return v;
        } catch (Exception e) {
            android.util.Log.w("MyTube", "V8 nicht nutzbar, nehme Rhino", e);
            String m = String.valueOf(e.getMessage());
            Diag.log("V8 Fehler: " + (m.length() > 90 ? m.substring(0, 90) : m));
            if (++failures >= 2) {
                failures = 0;
                brokenUntil = System.currentTimeMillis() + 5 * 60_000L;
            }
            return fallback.run(code, functionName, parameters);
        }
    }

    private static String shortErr(String r) {
        if (r == null) return "null";
        return r.length() > 80 ? r.substring(0, 80) : r;
    }

    /** Führt JavaScript im unsichtbaren Browser aus und wartet auf das Ergebnis (als JSON). */
    @SuppressLint("SetJavaScriptEnabled")
    private String eval(String js, int timeoutSec) throws Exception {
        final String[] out = {null};
        final CountDownLatch done = new CountDownLatch(1);
        main.post(() -> {
            if (web != null) return;
            try {
                web = new WebView(App.get());
            } catch (Throwable t) { // kein Browser-Baustein auf dem Gerät
                android.util.Log.w("MyTube", "WebView fehlt", t);
                return;
            }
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
