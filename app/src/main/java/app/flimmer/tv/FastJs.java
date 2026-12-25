package app.flimmer.tv;

import org.mozilla.javascript.Context;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.Scriptable;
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
                cx.evaluateString(scope, V8Js.fix(code, functionName), functionName, 1, null);
                scopes.put(code, scope);
            }
            Function f = (Function) scope.get(functionName, scope);
            Object[] args = new Object[parameters.length];
            System.arraycopy(parameters, 0, args, 0, parameters.length);
            return Context.toString(f.call(cx, scope, scope, args));
        }
    }

    /** Beim Start im Hintergrund: Skript laden und übersetzen, damit das erste Video schnell startet. */
    static void warmUp() {
        new Thread(() -> {
            String id = "aqz-KE-bpKQ";
            try {
                org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
                        .getSignatureTimestamp(id);
            } catch (Exception ignored) {
            }
            try {
                org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
                        .deobfuscateSignature(id, "AOq0QJ8wRAIgXmPlOPSBkkUs1bYFYlJCfe29xx8j7v1pDL0QwbdV96sCIEzpWqMGkFR20CFOg51Tp-7vj_EMu-m37KtXJ2OySqa0q");
            } catch (Exception ignored) {
            }
            try {
                org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
                        .getUrlWithThrottlingParameterDeobfuscated(id,
                                "https://rr1---sn-aigl6ned.googlevideo.com/videoplayback?expire=1&n=Qn9XwTGmcQlRm7S&itag=18");
            } catch (Exception ignored) {
            }
        }, "js-warmup").start();
    }
}
