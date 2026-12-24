package app.flimmer.tv;

import org.json.JSONObject;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Umgeht die Meldung „Bist du ein Bot?“ beim Laden eines Videos.
 *
 * YouTube verlangt bei den App-Schnittstellen, dass die Besucher-Kennung zusätzlich als
 * Kopfzeile mitgeschickt wird und dass die App ihre eigene Kennung (User-Agent) im
 * Anfrage-Inhalt wiederholt – sonst kommt „Sign in to confirm you're not a bot“.
 * Klappt es trotzdem nicht, wird mit frischer Kennung und danach als VR-App erneut gefragt.
 * Werbung kommt hier nie mit: es werden nur die reinen Video-Links abgeholt.
 */
final class BotGuard {

    private BotGuard() {
    }

    private static final String VR_VERSION = "1.65.10";
    static final String VR_UA = "com.google.android.apps.youtube.vr.oculus/" + VR_VERSION
            + " (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";

    /** Welcher Weg zuletzt geklappt hat – damit beim nächsten Video gleich der richtige kommt. */
    private static volatile int lastGood = 0;
    private static volatile long lastGoodAt = 0;

    static Response player(DownloaderImpl dl, Request req) throws Exception {
        final String url = req.url();
        final JSONObject original = new JSONObject(new String(req.dataToSend(), StandardCharsets.UTF_8));
        final Map<String, List<String>> baseHeaders = new HashMap<>();
        if (req.headers() != null) baseHeaders.putAll(req.headers());

        int first = System.currentTimeMillis() - lastGoodAt < 60 * 60_000L ? lastGood : 0;
        Response last = null;
        for (int step = first; step < 4; step++) {
            if (System.currentTimeMillis() < badUntil[step]) continue;
            Response r;
            try {
                if (step == 0) r = dl.raw(req.httpMethod(), url, req.headers(), req.dataToSend()); // unverändert
                else if (step == 1) r = appWay(dl, url, original, baseHeaders, false);
                else if (step == 2) r = appWay(dl, url, original, baseHeaders, true);
                else r = vrWay(dl, url, original);
            } catch (org.schabi.newpipe.extractor.exceptions.ReCaptchaException e) {
                throw e;
            } catch (Exception e) {
                android.util.Log.w("MyTube", "Player-Weg " + step + " fehlgeschlagen", e);
                continue;
            }
            last = r;
            String why = blockReason(r);
            if (why == null) {
                lastGood = step;
                lastGoodAt = System.currentTimeMillis();
                return r;
            }
            android.util.Log.w("MyTube", "Player-Weg " + step + ": " + why);
        }
        // Auch mit allen Umwegen gesperrt (oder Weg 0 nie versucht): Antwort durchreichen,
        // die App wechselt dann auf die Ersatz-Wiedergabe.
        if (last != null) return last;
        return dl.raw(req.httpMethod(), url, req.headers(), req.dataToSend());
    }

    private static final long[] badUntil = new long[4];

    /**
     * Die Video-Links des zuletzt erfolgreichen Umwegs liessen sich nicht abspielen:
     * diesen Weg für eine Stunde auslassen. True = es gibt einen anderen Weg, neu laden lohnt sich.
     */
    static synchronized boolean streamsFailed() {
        int step = System.currentTimeMillis() - lastGoodAt < 60 * 60_000L ? lastGood : 0;
        if (step == 0) return false;
        badUntil[step] = System.currentTimeMillis() + 60 * 60_000L;
        lastGood = 0;
        lastGoodAt = 0;
        return true;
    }

    /** Null = in Ordnung; sonst der Grund, warum es nochmal versucht werden soll. */
    private static String blockReason(Response r) {
        if (r.responseCode() != 200) return "HTTP " + r.responseCode();
        try {
            JSONObject o = new JSONObject(r.responseBody());
            JSONObject ps = o.optJSONObject("playabilityStatus");
            String status = ps == null ? "" : ps.optString("status");
            if ("LOGIN_REQUIRED".equals(status)) return "LOGIN_REQUIRED " + ps.optString("reason");
            if ("UNPLAYABLE".equals(status)) {
                String reason = ps.optString("reason", "").toLowerCase();
                if (reason.contains("bot") || reason.contains("sign in") || reason.contains("anmelden")
                        || reason.contains("latest version") || reason.contains("neueste version"))
                    return "UNPLAYABLE " + reason;
            }
            if ("OK".equals(status) && o.optJSONObject("streamingData") == null) return "keine Streams";
            return null; // OK oder echter Fehler (privat, gelöscht …) – nicht wiederholen
        } catch (Exception e) {
            return "Antwort unlesbar";
        }
    }

    // ------------------------------------------------------------------ Weg 1 + 2: visionOS-App

    private static Response appWay(DownloaderImpl dl, String url, JSONObject original,
                                   Map<String, List<String>> baseHeaders, boolean freshVisitor) throws Exception {
        JSONObject body = new JSONObject(original.toString());
        JSONObject client = body.getJSONObject("context").getJSONObject("client");
        Map<String, List<String>> h = new HashMap<>(baseHeaders);
        String ua = first(h, "User-Agent");
        if (ua == null) ua = DownloaderImpl.USER_AGENT;
        client.put("userAgent", ua);

        String visitor = client.optString("visitorData", null);
        if (freshVisitor || visitor == null || visitor.isEmpty()) {
            visitor = visitorId(dl, body, h);
            if (visitor != null) client.put("visitorData", visitor);
        }
        if (visitor != null && !visitor.isEmpty()) h.put("X-Goog-Visitor-Id", one(visitor));
        h.put("Content-Type", one("application/json"));
        return dl.raw("POST", url, h, body.toString().getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ Weg 3: VR-App

    private static Response vrWay(DownloaderImpl dl, String url, JSONObject original) throws Exception {
        JSONObject body = new JSONObject(original.toString());
        JSONObject ctx = body.getJSONObject("context");
        JSONObject old = ctx.getJSONObject("client");
        JSONObject c = new JSONObject();
        c.put("clientName", "ANDROID_VR");
        c.put("clientVersion", VR_VERSION);
        c.put("deviceMake", "Oculus");
        c.put("deviceModel", "Quest 3");
        c.put("androidSdkVersion", 32);
        c.put("osName", "Android");
        c.put("osVersion", "12L");
        c.put("userAgent", VR_UA);
        c.put("hl", old.optString("hl", "de"));
        c.put("gl", old.optString("gl", "CH"));
        if (old.has("utcOffsetMinutes")) c.put("utcOffsetMinutes", old.optInt("utcOffsetMinutes"));
        ctx.put("client", c);

        Map<String, List<String>> h = new HashMap<>();
        h.put("User-Agent", one(VR_UA));
        h.put("X-YouTube-Client-Name", one("28"));
        h.put("X-YouTube-Client-Version", one(VR_VERSION));
        h.put("X-Goog-Api-Format-Version", one("2"));
        h.put("Content-Type", one("application/json"));
        String visitor = visitorId(dl, body, h);
        if (visitor != null) {
            c.put("visitorData", visitor);
            h.put("X-Goog-Visitor-Id", one(visitor));
        }
        return dl.raw("POST", url, h, body.toString().getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ Hilfen

    /** Holt eine frische Besucher-Kennung für denselben App-Typ. */
    private static String visitorId(DownloaderImpl dl, JSONObject playerBody, Map<String, List<String>> headers) {
        try {
            JSONObject ctx = new JSONObject(playerBody.getJSONObject("context").toString());
            ctx.getJSONObject("client").remove("visitorData");
            JSONObject b = new JSONObject();
            b.put("context", ctx);
            Map<String, List<String>> h = new HashMap<>(headers);
            h.remove("X-Goog-Visitor-Id");
            h.put("Content-Type", one("application/json"));
            Response r = dl.raw("POST", "https://youtubei.googleapis.com/youtubei/v1/visitor_id?prettyPrint=false",
                    h, b.toString().getBytes(StandardCharsets.UTF_8));
            if (r.responseCode() != 200) return null;
            String v = new JSONObject(r.responseBody()).optJSONObject("responseContext").optString("visitorData", null);
            return v == null || v.isEmpty() ? null : v;
        } catch (Exception e) {
            return null;
        }
    }

    private static List<String> one(String v) {
        List<String> l = new ArrayList<>(1);
        l.add(v);
        return l;
    }

    private static String first(Map<String, List<String>> h, String key) {
        for (Map.Entry<String, List<String>> e : h.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key) && e.getValue() != null && !e.getValue().isEmpty())
                return e.getValue().get(0);
        }
        return null;
    }
}
