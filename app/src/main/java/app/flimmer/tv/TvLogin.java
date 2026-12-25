package app.flimmer.tv;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Echte Anmeldung mit dem eigenen YouTube-Konto über den Fernseher-Code (youtube.com/activate),
 * genau wie die offizielle YouTube-App für Fernseher und SmartTube es machen.
 * Mit Anmeldung verlangt YouTube kein „Bist du ein Bot?“ mehr.
 * Gespeichert wird nur der Zugangsschlüssel – nie das Passwort.
 */
final class TvLogin {

    private TvLogin() {
    }

    static final String COBALT_UA = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold "
            + "(unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)";

    // Kennung der YouTube-Fernseher-App: wird bei jeder Anmeldung frisch von youtube.com/tv gelesen
    private static final String SCOPE = "http://gdata.youtube.com https://www.googleapis.com/auth/youtube-paid-content";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private static SharedPreferences sp;

    static void init(Context c) {
        sp = c.getSharedPreferences("konto", Context.MODE_PRIVATE);
    }

    static boolean signedIn() {
        return sp != null && sp.getString("refresh", null) != null;
    }

    static void signOut() {
        sp.edit().clear().apply();
    }

    // ------------------------------------------------------------------ Anmeldung

    static final class Code {
        String deviceCode, userCode, url;
        int interval;
        long expiresAt;
    }

    /** Schritt 1: Code holen, den man auf youtube.com/activate eingibt. */
    static Code start() throws Exception {
        String[] cred = credentials();
        JSONObject b = new JSONObject();
        b.put("client_id", cred[0]);
        b.put("scope", SCOPE);
        b.put("device_id", UUID.randomUUID().toString());
        b.put("device_model", "ytlr::");
        JSONObject o = post("https://www.youtube.com/o/oauth2/device/code", b);
        Code c = new Code();
        c.deviceCode = o.getString("device_code");
        c.userCode = o.getString("user_code");
        c.url = o.optString("verification_url", "https://www.youtube.com/activate");
        c.interval = Math.max(3, o.optInt("interval", 5));
        c.expiresAt = System.currentTimeMillis() + o.optInt("expires_in", 1800) * 1000L;
        return c;
    }

    /**
     * Schritt 2: nachfragen, ob der Code bestätigt wurde.
     * @return true = angemeldet; false = noch warten
     * @throws Exception wenn abgelehnt oder abgelaufen
     */
    static boolean poll(Code code) throws Exception {
        if (System.currentTimeMillis() > code.expiresAt) throw new Exception("Der Code ist abgelaufen.");
        String[] cred = credentials();
        JSONObject b = new JSONObject();
        b.put("client_id", cred[0]);
        b.put("client_secret", cred[1]);
        b.put("code", code.deviceCode);
        b.put("grant_type", "http://oauth.net/grant_type/device/1.0");
        JSONObject o = post("https://www.youtube.com/o/oauth2/token", b);
        String err = o.optString("error", "");
        if (err.equals("authorization_pending") || err.equals("slow_down")) return false;
        if (err.equals("access_denied")) throw new Exception("Anmeldung abgelehnt.");
        if (err.equals("expired_token")) throw new Exception("Der Code ist abgelaufen.");
        if (!err.isEmpty()) throw new Exception(err);
        save(o, cred);
        return true;
    }

    // ------------------------------------------------------------------ Zugangsschlüssel

    /** Gültiger Zugangsschlüssel (wird bei Bedarf erneuert) oder null, wenn nicht angemeldet. */
    static synchronized String accessToken() {
        if (!signedIn()) return null;
        String token = sp.getString("access", null);
        if (token != null && System.currentTimeMillis() < sp.getLong("expires", 0) - 60_000) return token;
        try {
            JSONObject b = new JSONObject();
            b.put("client_id", sp.getString("cid", ""));
            b.put("client_secret", sp.getString("csec", ""));
            b.put("refresh_token", sp.getString("refresh", ""));
            b.put("grant_type", "refresh_token");
            JSONObject o = post("https://www.youtube.com/o/oauth2/token", b);
            String err = o.optString("error", "");
            if (err.equals("invalid_grant")) {
                signOut(); // Zugriff wurde im Google-Konto entzogen
                return null;
            }
            if (!o.has("access_token")) return token;
            sp.edit().putString("access", o.getString("access_token"))
                    .putLong("expires", System.currentTimeMillis() + o.optInt("expires_in", 3600) * 1000L)
                    .apply();
            return o.getString("access_token");
        } catch (Exception e) {
            return token;
        }
    }

    private static void save(JSONObject o, String[] cred) throws Exception {
        sp.edit()
                .putString("access", o.getString("access_token"))
                .putString("refresh", o.getString("refresh_token"))
                .putLong("expires", System.currentTimeMillis() + o.optInt("expires_in", 3600) * 1000L)
                .putString("cid", cred[0])
                .putString("csec", cred[1])
                .apply();
    }

    // ------------------------------------------------------------------ Hilfen

    private static String[] cached;

    /** Kennung der Fernseher-App frisch aus youtube.com/tv lesen (wie SmartTube und YouTube.js). */
    private static synchronized String[] credentials() throws Exception {
        if (cached != null) return cached;
        String problem = "keine Antwort";
        // Verschiedene Fernseher-Kennungen probieren; YouTube liefert je nach Kennung andere Seiten
        String[] uas = {"Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version", COBALT_UA,
                "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.0) AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Version/6.0 TV Safari/537.36"};
        for (String ua : uas) {
            try {
                String page = get("https://www.youtube.com/tv", ua);
                Matcher m = Pattern.compile("<script[^>]*id=\"base-js\"[^>]*src=\"([^\"]+)\"").matcher(page);
                if (!m.find()) {
                    m = Pattern.compile("src=\"([^\"]*?/kabuki/[^\"]*?base\\.js)\"").matcher(page);
                    if (!m.find()) {
                        problem = page.contains("consent") ? "Cookie-Abfrage statt TV-Seite"
                                : "kein TV-Skript auf der Seite (" + page.length() + " Zeichen)";
                        continue;
                    }
                }
                String src = m.group(1).replace("\\/", "/");
                if (src.startsWith("//")) src = "https:" + src;
                else if (src.startsWith("/")) src = "https://www.youtube.com" + src;
                String js = get(src, ua);
                Matcher c = Pattern.compile("clientId:\"([^\"]+)\",[^\"]*?:\"([^\"]+)\"").matcher(js);
                while (c.find()) {
                    if (c.group(1).endsWith(".apps.googleusercontent.com")) {
                        cached = new String[]{c.group(1), c.group(2)};
                        return cached;
                    }
                }
                problem = "Kennung nicht im TV-Skript gefunden";
            } catch (Exception e) {
                problem = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
            }
        }
        throw new Exception("Anmelde-Daten von youtube.com/tv konnten nicht gelesen werden (" + problem + ").");
    }

    private static String get(String url, String ua) throws Exception {
        Request r = new Request.Builder().url(url)
                .header("User-Agent", ua)
                .header("Referer", "https://www.youtube.com/tv")
                .header("Accept-Language", "en-US")
                // Ohne diese Cookies leitet YouTube in Europa auf die Cookie-Abfrage um
                .header("Cookie", "SOCS=CAI; CONSENT=YES+cb")
                .build();
        try (Response res = DownloaderImpl.get().client().newCall(r).execute()) {
            ResponseBody body = res.body();
            if (!res.isSuccessful()) throw new Exception("HTTP " + res.code());
            return body == null ? "" : body.string();
        }
    }

    private static JSONObject post(String url, JSONObject body) throws Exception {
        Request r = new Request.Builder().url(url)
                .header("User-Agent", COBALT_UA)
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/tv")
                .header("Cookie", "SOCS=CAI; CONSENT=YES+cb")
                .post(RequestBody.create(body.toString(), JSON)).build();
        try (Response res = DownloaderImpl.get().client().newCall(r).execute()) {
            ResponseBody b = res.body();
            String s = b == null ? "{}" : b.string();
            return new JSONObject(s.isEmpty() ? "{}" : s);
        }
    }
}
