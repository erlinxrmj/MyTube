package app.flimmer.tv;

import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;

/** Lädt Seiten für die Video-Bibliothek. Kein Konto, keine Cookies, kein Tracking. */
public final class DownloaderImpl extends Downloader {

    public static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0";

    private static DownloaderImpl instance;
    private final OkHttpClient client;

    private DownloaderImpl() {
        client = new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build();
    }

    public static synchronized DownloaderImpl get() {
        if (instance == null) instance = new DownloaderImpl();
        return instance;
    }

    public OkHttpClient client() {
        return client;
    }

    @Override
    public Response execute(Request request) throws IOException, ReCaptchaException {
        final String url = request.url();
        if (url.contains("/youtubei/v1/player") && request.dataToSend() != null) {
            try {
                return BotGuard.player(this, request);
            } catch (ReCaptchaException | IOException e) {
                throw e;
            } catch (Exception e) {
                android.util.Log.w("MyTube", "Player-Umweg fehlgeschlagen, normaler Weg", e);
            }
        }
        return raw(request.httpMethod(), url, request.headers(), request.dataToSend());
    }

    /** Führt eine Anfrage genau so aus, wie sie übergeben wird. */
    Response raw(String method, String url, Map<String, List<String>> headers, byte[] data)
            throws IOException, ReCaptchaException {
        String tag = null;
        for (String k : new String[]{"base.js", "/player", "/next", "iframe_api", "visitor_id"}) {
            if (url.contains(k)) {
                tag = k.replace("/", "");
                break;
            }
        }
        if (tag == null) return rawInner(method, url, headers, data);
        // Das Player-Skript (3 MB) steckt unter einer festen Versionsadresse: nur einmal laden
        java.io.File cache = "base.js".equals(tag) && "GET".equals(method)
                ? new java.io.File(app().getCacheDir(), "player-" + Integer.toHexString(url.hashCode()) + ".js") : null;
        if (cache != null && cache.length() > 500_000) {
            try {
                String js = new String(java.nio.file.Files.readAllBytes(cache.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8);
                return new Response(200, "OK", new java.util.HashMap<>(), js, url);
            } catch (IOException ignored) {
            }
        }
        long t0 = System.currentTimeMillis();
        try {
            Response r = rawInner(method, url, headers, data);
            if (cache != null && r.responseCode() == 200) store(cache, r.responseBody());
            Diag.log(tag + " HTTP " + r.responseCode() + " " + (System.currentTimeMillis() - t0) + "ms");
            return r;
        } catch (IOException | ReCaptchaException e) {
            Diag.log(tag + " Fehler " + e.getClass().getSimpleName() + " " + (System.currentTimeMillis() - t0) + "ms");
            throw e;
        }
    }

    private static android.content.Context app() {
        return App.get();
    }

    /** Skript speichern (erst vollständig schreiben, dann umbenennen) und alte Versionen löschen. */
    private static void store(java.io.File target, String js) {
        if (js == null || js.length() < 500_000) return;
        try {
            java.io.File[] old = target.getParentFile().listFiles((d, n) -> n.startsWith("player-"));
            if (old != null) for (java.io.File f : old) f.delete();
            java.io.File tmp = new java.io.File(target.getPath() + ".tmp");
            java.nio.file.Files.write(tmp.toPath(), js.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            tmp.renameTo(target);
        } catch (IOException ignored) {
        }
    }

    private Response rawInner(String method, String url, Map<String, List<String>> headers, byte[] data)
            throws IOException, ReCaptchaException {

        RequestBody body = null;
        if (data != null) {
            body = RequestBody.create(data);
        } else if ("POST".equals(method) || "PUT".equals(method)) {
            body = RequestBody.create(new byte[0]);
        }

        okhttp3.Request.Builder b = new okhttp3.Request.Builder()
                .method(method, body)
                .url(url)
                .header("User-Agent", USER_AGENT);

        if (headers != null) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                List<String> values = e.getValue();
                if (values == null || values.isEmpty()) continue;
                if (values.size() > 1) {
                    b.removeHeader(e.getKey());
                    for (String v : values) b.addHeader(e.getKey(), v);
                } else {
                    b.header(e.getKey(), values.get(0));
                }
            }
        }

        try (okhttp3.Response r = client.newCall(b.build()).execute()) {
            if (r.code() == 429) {
                throw new ReCaptchaException("Zu viele Anfragen", url);
            }
            ResponseBody rb = r.body();
            String text = rb != null ? rb.string() : null;
            return new Response(r.code(), r.message(), r.headers().toMultimap(), text,
                    r.request().url().toString());
        }
    }
}
