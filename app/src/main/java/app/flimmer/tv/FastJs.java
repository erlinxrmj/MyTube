package app.flimmer.tv;

import org.mozilla.javascript.Context;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.Scriptable;
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager;
import org.schabi.newpipe.extractor.utils.JavaScriptInterpreter;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Schnellere Entschlüsselung der Video-Links.
 *
 * Die Bibliothek übersetzt das (riesige) Entschlüsselungs-Skript von YouTube bei JEDEM
 * Video-Link neu – auf einem Fernseher dauert das bei 20–30 Links ewig („lädt nur“).
 * Hier wird das Skript nur einmal übersetzt und danach wiederverwendet.
 */
final class FastJs implements JavaScriptInterpreter {

    /** Übersetzte Skripte, die letzten paar (Signatur + n-Parameter). */
    private final Map<String, Scriptable> scopes = new LinkedHashMap<String, Scriptable>(4, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Scriptable> e) {
            return size() > 4;
        }
    };

    @Override
    public synchronized String run(String code, String functionName, String... parameters) {
        try (Context cx = Context.enter()) {
            cx.setInterpretedMode(true);
            Scriptable scope = scopes.get(code);
            if (scope == null) {
                scope = cx.initSafeStandardObjects();
                cx.evaluateString(scope, PlayerJs.patch(code, functionName), functionName, 1, null);
                scopes.put(code, scope);
            }
            Function f = (Function) scope.get(functionName, scope);
            Object[] args = new Object[parameters.length];
            System.arraycopy(parameters, 0, args, 0, parameters.length);
            return Context.toString(f.call(cx, scope, scope, args));
        }
    }

    private static final String WARM_ID = "aqz-KE-bpKQ";
    private static final long MAX_AGE_MS = 12 * 60 * 60_000L;
    private static long readyAt;

    /**
     * Player-Skript laden und übersetzen, falls noch nicht geschehen. Läuft das schon im
     * Hintergrund, wird darauf gewartet statt alles doppelt zu laden. Nach 12 Stunden frisch holen.
     */
    static synchronized void ensureReady() {
        long now = System.currentTimeMillis();
        if (readyAt > 0 && now - readyAt < MAX_AGE_MS) return;
        if (readyAt > 0) YoutubeJavaScriptPlayerManager.clearAllCaches();
        try {
            YoutubeJavaScriptPlayerManager.getSignatureTimestamp(WARM_ID);
            YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(WARM_ID,
                    "https://www.youtube.com/videoplayback?n=Qn9XwTGmcQlRm7S");
            readyAt = now;
        } catch (Exception e) {
            readyAt = 0;
            // Fehler merkt sich die Bibliothek sonst für immer
            YoutubeJavaScriptPlayerManager.clearAllCaches();
            Diag.log("Skript: " + e.getClass().getSimpleName());
        }
    }

    /** Beim nächsten Video das Skript frisch holen (Links liessen sich nicht abspielen). */
    static synchronized void forget() {
        if (readyAt > 0 && System.currentTimeMillis() - readyAt > 30 * 60_000L) {
            readyAt = 0;
            YoutubeJavaScriptPlayerManager.clearAllCaches();
        }
    }

    /** Signatur eines verschlüsselten Links (Musikvideos, offizielle Videos), siehe {@link PlayerJs}. */
    static String signature(String videoId, String s) throws Exception {
        String prefix = "https://www.youtube.com/videoplayback?n=";
        String r = YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(
                videoId, prefix + PlayerJs.SIG + s).substring(prefix.length());
        if (r.isEmpty() || r.startsWith(PlayerJs.SIG)) throw new IllegalStateException("Signatur fehlt");
        return r;
    }

    /** Beim Start im Hintergrund vorbereiten, damit das erste Video schnell startet. */
    static void warmUp() {
        Thread t = new Thread(FastJs::ensureReady, "js-warmup");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }
}
