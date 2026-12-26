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
        // Nur die eigentliche Video-Anfrage umleiten, nicht die Zusatzanfrage für Beschreibung/Bilder
        String cn = original.optJSONObject("context") == null ? "" : original.getJSONObject("context")
                .optJSONObject("client") == null ? "" : original.getJSONObject("context").getJSONObject("client")
                .optString("clientName", "");
        if (!"VISIONOS".equals(cn)) return dl.raw(req.httpMethod(), url, req.headers(), req.dataToSend());
        final Map<String, List<String>> baseHeaders = new HashMap<>();
        if (req.headers() != null) baseHeaders.putAll(req.headers());

        final StringBuilder rep = new StringBuilder();
        // Mit YouTube-Konto angemeldet? Dann zuerst als angemeldeter Fernseher fragen – das
        // ist der zuverlässigste Weg, YouTube verlangt dann kein „Bist du ein Bot?“.
        long t0 = System.currentTimeMillis();
        String bearer = TvLogin.accessToken();
        Diag.log("Zugang " + (bearer != null ? "ok" : "fehlt") + " " + (System.currentTimeMillis() - t0) + "ms");
        lastWasKonto = false;
        if (bearer != null && System.currentTimeMillis() > badKontoUntil) {
            status = "Frage YouTube mit deinem Konto …";
            try {
                long t1 = System.currentTimeMillis();
                Response r = clientWay(dl, url, original, TV_SAMSUNG, true, bearer);
                String why = blockReason(r);
                Diag.log("Konto-Antwort " + (why == null ? "OK" : shorten(why)) + " "
                        + (System.currentTimeMillis() - t1) + "ms, " + countFormats(r));
                rep.append("\nKonto: ").append(why == null ? "OK" : shorten(why));
                if (why == null) {
                    r = decipher(prune(r), original.optString("videoId", ""));
                    lastReport = rep.toString();
                    lastWasKonto = true;
                    status = "Video gefunden (Konto)";
                    return r;
                }
            } catch (org.schabi.newpipe.extractor.exceptions.ReCaptchaException e) {
                throw e;
            } catch (Exception e) {
                android.util.Log.w("MyTube", "Konto-Weg fehlgeschlagen", e);
                rep.append("\nKonto: ").append(e.getClass().getSimpleName());
            }
        }
        int first = System.currentTimeMillis() - lastGoodAt < 60 * 60_000L ? lastGood : 0;
        Response last = null;
        for (int step = first; step < STEPS; step++) {
            if (System.currentTimeMillis() < badUntil[step]) continue;
            status = "Frage YouTube: " + NAMES[step] + " …";
            Response r;
            try {
                if (step == 0) r = dl.raw(req.httpMethod(), url, req.headers(), req.dataToSend()); // unverändert
                else if (step == 1) r = appWay(dl, url, original, baseHeaders, false);
                else if (step == 2) r = appWay(dl, url, original, baseHeaders, true);
                else if (step == 3) {
                    r = clientWay(dl, url, original, TV_SAMSUNG, true, null);
                    if (blockReason(r) == null) r = decipher(prune(r), original.optString("videoId", ""));
                }
                else if (step == 4) r = clientWay(dl, url, original, IOS_PRODUCER, false, null);
                else r = clientWay(dl, url, original, ANDROID_VR, false, null);
            } catch (org.schabi.newpipe.extractor.exceptions.ReCaptchaException e) {
                throw e;
            } catch (Exception e) {
                android.util.Log.w("MyTube", "Player-Weg " + step + " fehlgeschlagen", e);
                rep.append("\n").append(NAMES[step]).append(": ").append(e.getClass().getSimpleName());
                continue;
            }
            last = r;
            String why = blockReason(r);
            rep.append("\n").append(NAMES[step]).append(": ").append(why == null ? "OK" : shorten(why));
            if (why == null) {
                lastReport = rep.toString();
                status = "Video gefunden (" + NAMES[step] + ")";
                lastGood = step;
                lastGoodAt = System.currentTimeMillis();
                return r;
            }
            android.util.Log.w("MyTube", "Player-Weg " + step + ": " + why);
        }
        // Auch mit allen Umwegen gesperrt (oder Weg 0 nie versucht): Antwort durchreichen,
        // die App wechselt dann auf die Ersatz-Wiedergabe.
        lastReport = rep.toString();
        if (last != null) return last;
        return dl.raw(req.httpMethod(), url, req.headers(), req.dataToSend());
    }

    private static final int STEPS = 6;
    private static final String[] NAMES = {"Normal", "Kennung", "Neue Kennung", "Samsung-TV", "iOS", "VR"};
    private static volatile String lastReport = "";

    /** Kurzer Bericht der letzten Anfrage, für die Fehlermeldung (zum Abfotografieren). */
    static String report() {
        String r = lastReport;
        String tip = TvLogin.signedIn() ? ""
                : "\n\nTipp: Einstellungen → „Mit YouTube-Konto anmelden“ – damit ist die Sperre meist weg.";
        String d = Diag.text();
        return (r.isEmpty() ? "" : "\n\nVersuche:" + r) + (d.isEmpty() ? "" : "\n\nProtokoll:\n" + d) + tip;
    }

    private static String shorten(String s) {
        return s.length() > 70 ? s.substring(0, 70) + "…" : s;
    }
    private static final long[] badUntil = new long[STEPS];

    /**
     * Die Video-Links des zuletzt erfolgreichen Umwegs liessen sich nicht abspielen:
     * diesen Weg für eine Stunde auslassen. True = es gibt einen anderen Weg, neu laden lohnt sich.
     */
    static volatile String status = "";
    private static volatile boolean lastWasKonto;
    private static volatile long badKontoUntil;

    static synchronized boolean streamsFailed() {
        new Thread(FastJs::forget, "js-forget").start();
        if (lastWasKonto) {
            lastWasKonto = false;
            badKontoUntil = System.currentTimeMillis() + 60 * 60_000L;
            return true;
        }
        int step = System.currentTimeMillis() - lastGoodAt < 60 * 60_000L ? lastGood : 0;
        if (step == 0) return false;
        badUntil[step] = System.currentTimeMillis() + 60 * 60_000L;
        lastGood = 0;
        lastGoodAt = 0;
        return true;
    }

    /**
     * TV-Links müssen einzeln entschlüsselt werden. Formate, die MyTube nie nimmt (über der
     * eingestellten Höchstqualität, AV1), vorher entfernen – spart viel Rechenzeit auf dem Fernseher.
     */
    private static Response prune(Response r) {
        try {
            JSONObject o = new JSONObject(r.responseBody());
            JSONObject sd = o.optJSONObject("streamingData");
            if (sd == null) return r;
            org.json.JSONArray af = sd.optJSONArray("adaptiveFormats");
            if (af == null) return r;
            int max = Prefs.maxHeight();
            org.json.JSONArray keep = new org.json.JSONArray();
            for (int i = 0; i < af.length(); i++) {
                JSONObject f = af.getJSONObject(i);
                String mime = f.optString("mimeType", "");
                if (mime.startsWith("video/")) {
                    if (f.optInt("height", 0) > max) continue;
                    if (mime.contains("av01") && !"any".equals(Prefs.codec())) continue;
                }
                keep.put(f);
            }
            if (keep.length() == 0) return r;
            sd.put("adaptiveFormats", keep);
            return new Response(r.responseCode(), r.responseMessage(), r.responseHeaders(),
                    o.toString(), r.latestUrl());
        } catch (Exception e) {
            return r;
        }
    }

    /**
     * Musikvideos und offizielle Videos: verschlüsselte Links ({@code signatureCipher}) in normale
     * Links umwandeln, bevor die Bibliothek sie sieht – die kann das aktuelle Skript nicht lesen.
     */
    private static Response decipher(Response r, String videoId) throws Exception {
        JSONObject o = new JSONObject(r.responseBody());
        JSONObject sd = o.optJSONObject("streamingData");
        if (sd == null) return r;
        int done = 0, failed = 0;
        String why = "";
        for (String key : new String[]{"formats", "adaptiveFormats"}) {
            org.json.JSONArray list = sd.optJSONArray(key);
            if (list == null) continue;
            for (int i = 0; i < list.length(); i++) {
                JSONObject f = list.getJSONObject(i);
                String cipher = f.optString("signatureCipher", f.optString("cipher", ""));
                if (cipher.isEmpty() || f.has("url")) continue;
                try {
                    Map<String, String> q = new HashMap<>();
                    for (String part : cipher.split("&")) {
                        int eq = part.indexOf('=');
                        if (eq > 0) q.put(part.substring(0, eq), java.net.URLDecoder.decode(part.substring(eq + 1), "UTF-8"));
                    }
                    String sp = q.get("sp") == null ? "signature" : q.get("sp");
                    String sig = FastJs.signature(videoId, q.get("s"));
                    f.put("url", q.get("url") + "&" + sp + "=" + java.net.URLEncoder.encode(sig, "UTF-8"));
                    f.remove("signatureCipher");
                    f.remove("cipher");
                    done++;
                } catch (Exception e) {
                    failed++;
                    why = String.valueOf(e.getCause() == null ? e.getMessage() : e.getCause().getMessage());
                    if (done == 0 && failed >= 2) break; // klappt grundsätzlich nicht – nicht 30-mal versuchen
                }
            }
        }
        if (done + failed == 0) return r;
        Diag.log("Signaturen " + done + " ok, " + failed + " Fehler " + shorten(why));
        // Nichts entschlüsselt: den nächsten Weg versuchen
        if (done == 0) throw new IllegalStateException("Signatur");
        return new Response(r.responseCode(), r.responseMessage(), r.responseHeaders(),
                o.toString(), r.latestUrl());
    }

    private static String countFormats(Response r) {
        try {
            JSONObject sd = new JSONObject(r.responseBody()).optJSONObject("streamingData");
            if (sd == null) return "keine Streams";
            org.json.JSONArray af = sd.optJSONArray("adaptiveFormats");
            int n = af == null ? 0 : af.length(), cipher = 0;
            for (int i = 0; i < n; i++) if (af.getJSONObject(i).has("signatureCipher")) cipher++;
            return n + " Formate (" + cipher + " verschl.)" + (sd.has("serverAbrStreamingUrl") ? " SABR" : "");
        } catch (Exception e) {
            return "?";
        }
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
                        || reason.contains("reload") || reason.contains("neu geladen")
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

    // ------------------------------------------------------------------ Weg 3–5: andere offizielle Apps
    // Werte wie im Programm yt-dlp (Stand Dezember 2026): Standard dort ist „tv_samsung“ + „visionos“.

    static final String TV_UA = "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 "
            + "(KHTML, like Gecko) Version/2.4.0 TV Safari/538.1";
    static final String IOS_PRODUCER_UA = "com.google.ios.youtubeproducer/0.147.945 "
            + "(iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)";

    /** {clientName, clientVersion, headerId, userAgent, deviceMake, deviceModel, osName, osVersion, androidSdk} */
    private static final String[] TV_SAMSUNG = {"TVHTML5", "5.20260707", "7", TV_UA,
            "Samsung", "UKS9800", "Tizen", "2.4.0", null};
    private static final String[] IOS_PRODUCER = {"IOS_PRODUCER", "0.147.945", "92", IOS_PRODUCER_UA,
            "Apple", "iPhone16,2", "iPhone", "18.3.2.22D82", null};
    private static final String[] TV_SIGNED_IN = {"TVHTML5", "7.20260707.07.00", "7", TvLogin.COBALT_UA,
            null, null, null, null, null};
    private static final String[] ANDROID_VR = {"ANDROID_VR", VR_VERSION, "28", VR_UA,
            "Oculus", "Quest 3", "Android", "12L", "32"};

    private static Response clientWay(DownloaderImpl dl, String url, JSONObject original, String[] def,
                                      boolean needsSignature, String bearer) throws Exception {
        JSONObject body = new JSONObject(original.toString());
        JSONObject ctx = body.getJSONObject("context");
        JSONObject old = ctx.getJSONObject("client");
        JSONObject c = new JSONObject();
        c.put("clientName", def[0]);
        c.put("clientVersion", def[1]);
        c.put("userAgent", def[3]);
        if (def[4] != null) c.put("deviceMake", def[4]);
        if (def[5] != null) c.put("deviceModel", def[5]);
        if (def[6] != null) c.put("osName", def[6]);
        if (def[7] != null) c.put("osVersion", def[7]);
        if (def[8] != null) c.put("androidSdkVersion", Integer.parseInt(def[8]));
        c.put("hl", old.optString("hl", "de"));
        c.put("gl", old.optString("gl", "CH"));
        if (old.has("utcOffsetMinutes")) c.put("utcOffsetMinutes", old.optInt("utcOffsetMinutes"));
        ctx.put("client", c);

        if (needsSignature) {
            // TV-Links sind verschlüsselt: die Bibliothek entschlüsselt sie mit dem Player-Skript,
            // dafür muss die passende Skript-Version mitgeschickt werden.
            FastJs.ensureReady();
            String videoId = body.optString("videoId", "");
            int sts = org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
                    .getSignatureTimestamp(videoId);
            JSONObject cpc = new JSONObject();
            cpc.put("signatureTimestamp", sts);
            cpc.put("html5Preference", "HTML5_PREF_WANTS");
            JSONObject pc = new JSONObject();
            pc.put("contentPlaybackContext", cpc);
            body.put("playbackContext", pc);
        }
        body.put("contentCheckOk", true);
        body.put("racyCheckOk", true);

        Map<String, List<String>> h = new HashMap<>();
        h.put("User-Agent", one(def[3]));
        h.put("X-YouTube-Client-Name", one(def[2]));
        h.put("X-YouTube-Client-Version", one(def[1]));
        h.put("X-Goog-Api-Format-Version", one("2"));
        h.put("Content-Type", one("application/json"));
        if (needsSignature) {
            h.put("Origin", one("https://www.youtube.com"));
            h.put("Referer", one("https://www.youtube.com/tv"));
        }
        if (bearer != null) h.put("Authorization", one("Bearer " + bearer));
        // Angemeldet braucht es keine Besucher-Kennung – spart eine Anfrage (schnellerer Start)
        String visitor = bearer != null ? null : visitorId(dl, body, h);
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
