package app.flimmer.tv;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.channel.ChannelInfo;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs;
import org.schabi.newpipe.extractor.feed.FeedInfo;
import org.schabi.newpipe.extractor.kiosk.KioskExtractor;
import org.schabi.newpipe.extractor.kiosk.KioskInfo;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory;
import org.schabi.newpipe.extractor.stream.StreamInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Holt Inhalte über die NewPipe-Bibliothek. Alles läuft ohne Konto. */
public final class Repo {

    /** Eigener Pool für parallele Teilaufgaben, damit sich nichts gegenseitig blockiert. */
    private static final java.util.concurrent.ExecutorService INNER =
            java.util.concurrent.Executors.newFixedThreadPool(4); // wenige gleichzeitige Anfragen, sonst blockiert YouTube

    private Repo() {}

    public static StreamingService yt() {
        return ServiceList.YouTube;
    }

    // ---------------- Listen mit Weiterblättern ----------------

    /** Ergebnisliste, die sich beim Scrollen nachladen lässt. */
    public static class Paged {
        public List<Vid> items = new ArrayList<>();
        Page next;
        SearchQueryHandler query;
        ListLinkHandler tab;
        String kioskId;

        public boolean hasMore() {
            return Page.isValid(next);
        }

        /** Nächste Seite laden (im Hintergrund aufrufen). */
        public List<Vid> more(boolean allowChannels) throws Exception {
            if (!hasMore()) return Collections.emptyList();
            ListExtractor.InfoItemsPage<? extends InfoItem> page;
            if (query != null) {
                page = SearchInfo.getMoreItems(yt(), query, next);
            } else if (tab != null) {
                page = ChannelTabInfo.getMoreItems(yt(), tab, next);
            } else if (kioskId != null) {
                KioskExtractor ex = yt().getKioskList().getExtractorById(kioskId, next);
                page = ex.getPage(next);
            } else {
                return Collections.emptyList();
            }
            next = page.getNextPage();
            return prep(Vid.fromAll(page.getItems(), allowChannels));
        }
    }

    // ---------------- Suche ----------------

    public static Paged search(String q) throws Exception {
        SearchQueryHandler h = yt().getSearchQHFactory().fromQuery(q,
                Collections.singletonList(YoutubeSearchQueryHandlerFactory.ALL), "");
        SearchInfo info = SearchInfo.getInfo(yt(), h);
        Paged p = new Paged();
        p.query = h;
        p.next = info.getNextPage();
        p.items = prep(Vid.fromAll(info.getRelatedItems(), true));
        return p;
    }

    public static List<String> suggestions(String q) throws Exception {
        if (q == null || q.trim().isEmpty()) return Collections.emptyList();
        return yt().getSuggestionExtractor().suggestionList(q.trim());
    }

    // ---------------- Angesagt (Kioske) ----------------

    public static final String KIOSK_LIVE = "live";
    public static final String KIOSK_MUSIC = "trending_music";
    public static final String KIOSK_GAMING = "trending_gaming";
    public static final String KIOSK_MOVIES = "trending_movies_and_shows";
    public static final String KIOSK_PODCASTS = "trending_podcasts_episodes";

    public static Paged kiosk(String id) throws Exception {
        KioskExtractor ex = yt().getKioskList().getExtractorById(id, null);
        ex.fetchPage();
        KioskInfo info = KioskInfo.getInfo(ex);
        Paged p = new Paged();
        p.kioskId = id;
        p.next = info.getNextPage();
        p.items = prep(Vid.fromAll(info.getRelatedItems(), false));
        return p;
    }

    // ---------------- Kanäle ----------------

    public static class ChannelData {
        public String url;
        public String name;
        public String avatar;
        public String banner;
        public long subscribers = -1;
        public Paged videos = new Paged();
    }

    public static ChannelData channel(String url) throws Exception {
        ChannelInfo info = ChannelInfo.getInfo(yt(), url);
        ChannelData d = new ChannelData();
        d.url = info.getUrl();
        d.name = info.getName();
        d.avatar = Img.best(info.getAvatars(), 176);
        d.banner = Img.best(info.getBanners(), 360);
        d.subscribers = info.getSubscriberCount();
        ListLinkHandler videosTab = null;
        for (ListLinkHandler tab : info.getTabs()) {
            if (tab.getContentFilters().contains(ChannelTabs.VIDEOS)) {
                videosTab = tab;
                break;
            }
        }
        if (videosTab == null && !info.getTabs().isEmpty()) videosTab = info.getTabs().get(0);
        if (videosTab != null) {
            ChannelTabInfo tabInfo = ChannelTabInfo.getInfo(yt(), videosTab);
            d.videos.tab = videosTab;
            d.videos.next = tabInfo.getNextPage();
            d.videos.items = Vid.fromAll(tabInfo.getRelatedItems(), false);
            for (Vid v : d.videos.items) if (v.uploaderAvatar == null) v.uploaderAvatar = d.avatar;
        }
        rememberAvatar(d.url, d.avatar);
        // Abo-Eintrag aktuell halten (Name/Bild können sich ändern)
        if (App.db().isSubscribed(url)) App.db().updateChannel(url, d.name, d.avatar);
        return d;
    }

    /** Neueste Videos eines Kanals – möglichst mit nur einer Anfrage. */
    public static List<Vid> latestOf(String channelUrl) throws Exception {
        String u = Db.norm(channelUrl);
        int i = u.indexOf("/channel/");
        if (i >= 0) {
            String id = u.substring(i + 9);
            int slash = id.indexOf('/');
            if (slash > 0) id = id.substring(0, slash);
            try {
                ListLinkHandler lh = yt().getChannelTabLHFactory()
                        .fromQuery(id, Collections.singletonList(ChannelTabs.VIDEOS), "");
                ChannelTabInfo tab = ChannelTabInfo.getInfo(yt(), lh);
                List<Vid> out = Vid.fromAll(tab.getRelatedItems(), false);
                if (!out.isEmpty()) return out;
            } catch (Exception ignored) {
                // weiter mit dem langsameren Weg
            }
        }
        try {
            return channel(channelUrl).videos.items;
        } catch (Exception e) {
            FeedInfo feed = FeedInfo.getInfo(yt(), channelUrl);
            return Vid.fromAll(feed.getRelatedItems(), false);
        }
    }

    // ---------------- Abo-Feed ----------------

    private static List<Vid> feedCache;
    private static long feedCacheAt;

    public static synchronized void invalidateFeed() {
        feedCache = null;
        homeCache = null;
        shelvesCache = null;
    }

    /** Im Hintergrund vorladen (z. B. während der Start-Animation). */
    public static void preloadHome() {
        Bg.pool().submit(() -> {
            try {
                shelves(false);
            } catch (Exception ignored) {
            }
        });
    }

    /** Neueste Videos aller gefolgten Kanäle, neueste zuerst. */
    public static List<Vid> subsFeed(boolean force) throws Exception {
        synchronized (Repo.class) {
            if (!force && feedCache != null && System.currentTimeMillis() - feedCacheAt < 15 * 60_000) {
                return new ArrayList<>(feedCache);
            }
        }
        List<Db.Channel> subs = App.db().subs();
        List<Future<List<Vid>>> jobs = new ArrayList<>();
        for (Db.Channel c : subs) {
            jobs.add(INNER.submit(() -> {
                try {
                    List<Vid> l = latestOf(c.url);
                    if (l.size() > 12) return new ArrayList<Vid>(l.subList(0, 12));
                    return l;
                } catch (Exception e) {
                    return Collections.<Vid>emptyList();
                }
            }));
        }
        List<Vid> all = new ArrayList<>();
        // Reihenfolge innerhalb eines Kanals beibehalten, falls Daten fehlen
        Map<Vid, Integer> rank = new HashMap<>();
        for (Future<List<Vid>> f : jobs) {
            List<Vid> l;
            try {
                l = f.get(40, TimeUnit.SECONDS);
            } catch (Exception e) {
                continue;
            }
            for (int i = 0; i < l.size(); i++) {
                rank.put(l.get(i), i);
                all.add(l.get(i));
            }
        }
        Collections.sort(all, (a, b) -> {
            if (a.publishedMs > 0 && b.publishedMs > 0) return Long.compare(b.publishedMs, a.publishedMs);
            Integer ra = rank.get(a), rb = rank.get(b);
            return Integer.compare(ra == null ? 99 : ra, rb == null ? 99 : rb);
        });
        List<Vid> dedup = prep(dedupe(all));
        synchronized (Repo.class) {
            feedCache = dedup;
            feedCacheAt = System.currentTimeMillis();
        }
        return new ArrayList<>(dedup);
    }

    // ---------------- Startseite: Empfehlungs-Algorithmus ----------------

    /**
     * Die persönliche Startseite. Alles wird lokal aus deinem Verlauf und deinen Abos berechnet:
     * <ul>
     *   <li>Interessen-Profil: Kanäle, die du oft, lange und kürzlich schaust, und Stichwörter aus deinen Videos</li>
     *   <li>Kandidaten: neue Videos deiner Abos, „Ähnliche Videos“ zu deinem Verlauf, Angesagtes</li>
     *   <li>Bewertung nach Quelle, Kanal-Vorliebe, Stichwörtern, Aktualität und Beliebtheit</li>
     *   <li>Vielfalt: nur wenige Videos pro Kanal, Gesehenes und „Nicht interessiert“ fliegen raus</li>
     * </ul>
     * Beim Scrollen wird endlos weiter empfohlen – ausgehend von den bereits gezeigten Videos.
     */
    public static class Home {
        public List<Object> items = new ArrayList<>();

        final Profile profile;
        final Set<String> shown;
        final Map<String, Integer> perChannel = new HashMap<>();
        final java.util.ArrayDeque<String> seedQueue = new java.util.ArrayDeque<>();
        final Set<String> usedSeeds = new HashSet<>();
        Paged trending;

        Home(Profile p) {
            this(p, new HashSet<>());
        }

        /** Mehrere Reihen teilen sich „shown“, damit ein Video nicht doppelt erscheint. */
        Home(Profile p, Set<String> sharedShown) {
            profile = p;
            shown = java.util.Collections.synchronizedSet(sharedShown);
        }

        boolean accept(Vid v, int channelCap) {
            if (v == null || v.id == null || v.isShort) return false;
            if (shown.contains(v.id) || profile.watched.contains(v.id) || profile.hidden.contains(v.id)) return false;
            String ch = v.uploaderUrl == null ? "" : Db.norm(v.uploaderUrl);
            if (profile.hidden.contains(ch)) return false;
            int n = perChannel.containsKey(ch) ? perChannel.get(ch) : 0;
            if (n >= channelCap) return false;
            perChannel.put(ch, n + 1);
            shown.add(v.id);
            return true;
        }

        /** Nächste Ladung Empfehlungen beim Scrollen (im Hintergrund aufrufen). */
        public synchronized List<Vid> more() throws Exception {
            List<Vid> out = new ArrayList<>();
            int rounds = 0;
            while (out.size() < 16 && rounds < 5) {
                rounds++;
                String seed = seedQueue.poll();
                List<Vid> cand;
                if (seed != null) {
                    if (!usedSeeds.add(seed)) continue;
                    try {
                        cand = related(seed);
                    } catch (Exception e) {
                        continue;
                    }
                } else if (trending != null && trending.hasMore()) {
                    cand = trending.more(false);
                } else {
                    break;
                }
                List<Scored> scored = new ArrayList<>();
                for (int i = 0; i < cand.size(); i++) {
                    Vid v = cand.get(i);
                    scored.add(new Scored(v, profile.score(v, 1.2 * (1 - i / 30.0))));
                }
                Collections.sort(scored, (x, y) -> Double.compare(y.score, x.score));
                for (Scored s : scored) {
                    if (accept(s.v, 4)) {
                        out.add(s.v);
                        if (seedQueue.size() < 30) seedQueue.add(s.v.url);
                    }
                }
            }
            return prep(out);
        }
    }

    /** Was du magst, berechnet aus Verlauf und Abos. */
    static class Profile {
        final Map<String, Double> channel = new HashMap<>();
        final Map<String, Double> words = new HashMap<>();
        final Set<String> watched = new HashSet<>();
        final Set<String> hidden;
        final Set<String> subs;
        final Random rnd = new Random();

        Profile(List<Vid> history, Set<String> subs, Set<String> hidden) {
            this.subs = subs;
            this.hidden = hidden;
            long now = System.currentTimeMillis();
            for (Vid h : history) {
                watched.add(h.id);
                double ageDays = h.watchedAt > 0 ? (now - h.watchedAt) / 86_400_000.0 : 30;
                double recency = Math.exp(-ageDays / 21.0);
                double completion = h.durationSec > 0
                        ? Math.min(1.0, h.positionMs / (h.durationSec * 1000.0)) : 0.5;
                double w = recency * (0.3 + completion) * Math.min(3, Math.max(1, h.watchCount));
                if (h.uploaderUrl != null) add(channel, Db.norm(h.uploaderUrl), w);
                for (String t : tokens(h.title)) add(words, t, w);
            }
            for (String s : subs) add(channel, s, 1.5);
        }

        static void add(Map<String, Double> m, String k, double v) {
            Double old = m.get(k);
            m.put(k, (old == null ? 0 : old) + v);
        }

        private static final Set<String> STOP = new HashSet<>(java.util.Arrays.asList(
                "the", "and", "for", "with", "this", "that", "from", "your", "you", "what", "how", "why",
                "der", "die", "das", "und", "mit", "für", "ein", "eine", "einen", "ist", "nicht", "auf",
                "den", "dem", "des", "wie", "was", "ich", "wir", "sie", "official", "video", "videos",
                "full", "neue", "neuer", "neues", "2024", "2025", "2026", "part", "teil", "folge"));

        static List<String> tokens(String title) {
            List<String> out = new ArrayList<>();
            if (title == null) return out;
            for (String t : title.toLowerCase(java.util.Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
                if (t.length() >= 4 && !STOP.contains(t)) out.add(t);
            }
            return out;
        }

        double score(Vid v, double base) {
            double s = base;
            String ch = v.uploaderUrl == null ? "" : Db.norm(v.uploaderUrl);
            Double cw = channel.get(ch);
            if (cw != null) s += 0.9 * Math.log1p(cw);
            double kw = 0;
            for (String t : tokens(v.title)) {
                Double w = words.get(t);
                if (w != null) kw += Math.min(1.5, w);
            }
            s += 0.25 * Math.min(4, kw);
            if (v.views > 0) s += 0.08 * Math.log10(v.views + 1);
            if (v.publishedMs > 0) {
                double ageDays = (System.currentTimeMillis() - v.publishedMs) / 86_400_000.0;
                s += 0.6 * Math.exp(-ageDays / 10.0);
            }
            return s + rnd.nextDouble() * 0.35; // etwas Abwechslung bei jedem Laden
        }
    }

    static class Scored {
        final Vid v;
        double score;

        Scored(Vid v, double score) {
            this.v = v;
            this.score = score;
        }
    }

    private static Home homeCache;
    private static long homeCacheAt;

    public static synchronized void invalidateHome() {
        homeCache = null;
        shelvesCache = null;
    }

    public static Home home(boolean force) throws Exception {
        synchronized (Repo.class) {
            if (!force && homeCache != null && System.currentTimeMillis() - homeCacheAt < CACHE_MS) {
                return homeCache;
            }
        }
        Db db = App.db();
        List<Vid> history = db.history(250);
        Set<String> subUrls = db.subUrls();
        Profile profile = new Profile(history, subUrls, db.hiddenKeys());
        Home home = new Home(profile);

        Future<Paged> trendingJob = INNER.submit(() -> {
            try {
                return kiosk(KIOSK_GAMING);
            } catch (Exception e) {
                return null;
            }
        });
        Future<Paged> musicJob = INNER.submit(() -> {
            try {
                return kiosk(KIOSK_MUSIC);
            } catch (Exception e) {
                return null;
            }
        });

        // Kandidaten sammeln: id -> Bewertung (mehrfach gefundene Videos werden stärker)
        Map<String, Scored> cands = new java.util.LinkedHashMap<>();

        // 1. Neue Videos deiner Abos
        List<Vid> feed = Collections.emptyList();
        if (!subUrls.isEmpty()) {
            try {
                feed = subsFeed(force);
            } catch (Exception ignored) {
            }
            long now = System.currentTimeMillis();
            for (int i = 0; i < feed.size(); i++) {
                Vid v = feed.get(i);
                double base;
                if (v.publishedMs > 0) {
                    double ageDays = (now - v.publishedMs) / 86_400_000.0;
                    base = 2.6 * Math.exp(-ageDays / 4.0) + 0.4;
                } else {
                    base = Math.max(0.4, 2.2 - i * 0.08);
                }
                addCand(cands, v, profile.score(v, base));
            }
        }

        // 2. Ähnliche Videos zu dem, was du zuletzt geschaut hast (wichtigstes Signal)
        List<String> seeds = new ArrayList<>();
        for (Vid h : history) {
            if (seeds.size() >= 4) break;
            if (h.url != null && !seeds.contains(h.url)) seeds.add(h.url);
        }
        List<Vid> pool = new ArrayList<>(feed.size() > 15 ? feed.subList(0, 15) : feed);
        Collections.shuffle(pool, profile.rnd);
        for (Vid v : pool) {
            if (seeds.size() >= 6) break;
            if (!seeds.contains(v.url)) seeds.add(v.url);
        }
        List<Future<List<Vid>>> jobs = new ArrayList<>();
        for (String url : seeds) {
            jobs.add(INNER.submit(() -> {
                try {
                    return related(url);
                } catch (Exception e) {
                    return Collections.<Vid>emptyList();
                }
            }));
        }
        for (int j = 0; j < jobs.size(); j++) {
            List<Vid> l;
            try {
                l = jobs.get(j).get(45, TimeUnit.SECONDS);
            } catch (Exception e) {
                continue;
            }
            // jüngere Ausgangsvideos zählen mehr
            double seedWeight = 1.0 - j * 0.05;
            for (int i = 0; i < l.size(); i++) {
                Vid v = l.get(i);
                if (v.live) continue;
                addCand(cands, v, profile.score(v, seedWeight * 1.6 * (1 - i / 25.0)));
            }
            home.usedSeeds.add(seeds.get(j));
        }

        // 3. Angesagt als leichte Zugabe
        Paged trending = null, music = null;
        try {
            trending = trendingJob.get(30, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
        try {
            music = musicJob.get(30, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
        boolean personal = !history.isEmpty() || !subUrls.isEmpty();
        for (Paged p : new Paged[]{trending, music}) {
            if (p == null) continue;
            for (int i = 0; i < p.items.size(); i++) {
                Vid v = p.items.get(i);
                addCand(cands, v, profile.score(v, (personal ? 0.3 : 1.5) * (1 - i / 60.0)));
            }
        }
        home.trending = trending != null ? trending : music;

        // Sortieren und für Vielfalt sorgen
        List<Scored> sorted = new ArrayList<>(cands.values());
        Collections.sort(sorted, (x, y) -> Double.compare(y.score, x.score));
        List<Vid> out = new ArrayList<>();
        for (Scored s : sorted) {
            if (out.size() >= 24) break;
            if (home.accept(s.v, 2)) out.add(s.v);
        }
        for (Scored s : sorted) {
            if (out.size() >= 48) break;
            if (home.accept(s.v, 3)) out.add(s.v);
        }
        for (Vid v : out) home.seedQueue.add(v.url);
        home.items.addAll(prep(out));

        synchronized (Repo.class) {
            homeCache = home;
            homeCacheAt = System.currentTimeMillis();
        }
        return home;
    }

    private static void addCand(Map<String, Scored> cands, Vid v, double score) {
        if (v == null || v.id == null) return;
        Scored s = cands.get(v.id);
        if (s == null) {
            cands.put(v.id, new Scored(v, score));
        } else {
            // in mehreren Listen gefunden: starkes Signal
            s.score = Math.max(s.score, score) + 0.5;
            if (s.v.publishedMs == 0 && v.publishedMs > 0) s.v.publishedMs = v.publishedMs;
        }
    }

    // ---------------- Startseite in Reihen (wie YouTube auf dem Fernseher) ----------------

    /** Eine Reihe auf der Startseite: Überschrift + Videos, die sich nach rechts endlos nachladen. */
    public static class Shelf {
        public final String key;
        public final String title;
        public final List<Vid> items;
        /** Lädt weitere Videos für diese Reihe (null = keine weiteren). */
        public java.util.concurrent.Callable<List<Vid>> more;

        Shelf(String key, String title, List<Vid> items, java.util.concurrent.Callable<List<Vid>> more) {
            this.key = key;
            this.title = title;
            this.items = new ArrayList<>(items);
            this.more = more;
        }
    }

    private static List<Shelf> shelvesCache;
    private static long shelvesCacheAt;

    /** Deutsche Namen der YouTube-Kategorien. */
    public static String categoryName(String c) {
        if (c == null) return null;
        switch (c.trim()) {
            case "Music": case "Musik": return "Musik";
            case "Entertainment": case "Unterhaltung": return "Unterhaltung";
            case "Gaming": return "Gaming";
            case "Comedy": return "Comedy";
            case "People & Blogs": case "Menschen & Blogs": return "Vlogs & Menschen";
            case "News & Politics": case "Nachrichten & Politik": return "Nachrichten & Politik";
            case "Sports": case "Sport": return "Sport";
            case "Education": case "Bildung": return "Bildung";
            case "Science & Technology": case "Wissenschaft & Technik": return "Wissenschaft & Technik";
            case "Film & Animation": return "Filme & Animation";
            case "Howto & Style": case "Praktische Tipps & Styling": return "Tipps & Style";
            case "Autos & Vehicles": case "Autos & Fahrzeuge": return "Autos & Fahrzeuge";
            case "Pets & Animals": case "Tiere": return "Tiere";
            case "Travel & Events": case "Reisen & Events": return "Reisen & Events";
            case "Nonprofits & Activism": case "Soziales Engagement": return "Gesellschaft";
            default: return c;
        }
    }

    private static String shortTitle(String t) {
        if (t == null) return "";
        t = t.trim();
        return t.length() > 42 ? t.substring(0, 40).trim() + "…" : t;
    }

    /**
     * Baut die Reihen der Startseite:
     * Empfohlen · Weiterschauen · Neu von deinen Abos · „Weil du … angesehen hast“ ·
     * deine Lieblings-Kategorien (Musik, Unterhaltung …) · deine meistgeschauten Kanäle · Angesagtes.
     */
    public static List<Shelf> shelves(boolean force) throws Exception {
        synchronized (Repo.class) {
            if (!force && shelvesCache != null && System.currentTimeMillis() - shelvesCacheAt < CACHE_MS) {
                return shelvesCache;
            }
        }
        if (!force) {
            // Gespeicherte Startseite der letzten 3 Stunden verwenden – spart viele Anfragen
            List<Shelf> saved = loadSavedShelves(false);
            if (saved != null && !saved.isEmpty()) {
                synchronized (Repo.class) {
                    shelvesCache = saved;
                    shelvesCacheAt = savedAt;
                }
                return saved;
            }
        }
        final Home home = home(force);
        final Profile profile = home.profile;
        final Set<String> shown = home.shown;
        Db db = App.db();
        List<Vid> history = db.history(250);
        boolean personal = !history.isEmpty() || !profile.subs.isEmpty();

        // Aufgaben parallel starten; die Reihenfolge der Reihen bleibt fest
        List<Future<Shelf>> jobs = new ArrayList<>();

        // „Weil du … angesehen hast“: zum zuletzt angesehenen Video
        if (!history.isEmpty()) {
            final Vid last = history.get(0);
            jobs.add(INNER.submit(() -> feedShelf("because", "Weil du „" + shortTitle(last.title) + "“ angesehen hast",
                    profile, shown, Collections.singletonList(last.url))));
        }

        // Lieblings-Kategorien aus dem Verlauf (jüngere und öfter gesehene zählen mehr)
        Map<String, Double> catWeight = new HashMap<>();
        Map<String, List<String>> catSeeds = new HashMap<>();
        Map<String, Map<String, Integer>> channelCats = new HashMap<>();
        Map<String, String> channelNames = new HashMap<>();
        long now = System.currentTimeMillis();
        for (Vid h : history) {
            String ch = h.uploaderUrl == null ? null : Db.norm(h.uploaderUrl);
            if (ch != null && h.uploader != null && !channelNames.containsKey(ch)) channelNames.put(ch, h.uploader);
            String cat = categoryName(h.category);
            if (cat == null) continue;
            double age = h.watchedAt > 0 ? (now - h.watchedAt) / 86_400_000.0 : 30;
            Profile.add(catWeight, cat, Math.exp(-age / 21.0) * Math.max(1, h.watchCount));
            List<String> seeds = catSeeds.get(cat);
            if (seeds == null) catSeeds.put(cat, seeds = new ArrayList<>());
            if (seeds.size() < 6) seeds.add(h.url);
            if (ch != null) {
                Map<String, Integer> m = channelCats.get(ch);
                if (m == null) channelCats.put(ch, m = new HashMap<>());
                m.put(cat, (m.containsKey(cat) ? m.get(cat) : 0) + 1);
            }
        }
        List<String> cats = new ArrayList<>(catWeight.keySet());
        Collections.sort(cats, (x, y) -> Double.compare(catWeight.get(y), catWeight.get(x)));
        if (cats.size() > 3) cats = new ArrayList<>(cats.subList(0, 3));

        // Kanäle, die du am meisten schaust (auch ohne Abo) – ihre neuesten Videos laden
        List<String> topChannels = new ArrayList<>(channelNames.keySet());
        topChannels.removeAll(profile.hidden);
        Collections.sort(topChannels, (x, y) -> Double.compare(
                profile.channel.containsKey(y) ? profile.channel.get(y) : 0,
                profile.channel.containsKey(x) ? profile.channel.get(x) : 0));
        if (topChannels.size() > 6) topChannels = new ArrayList<>(topChannels.subList(0, 6));
        Map<String, Future<List<Vid>>> latest = new java.util.LinkedHashMap<>();
        for (final String url : topChannels) {
            latest.put(url, INNER.submit(() -> {
                try {
                    List<Vid> l = latestOf(url);
                    return l.size() > 15 ? new ArrayList<Vid>(l.subList(0, 15)) : l;
                } catch (Exception e) {
                    return Collections.<Vid>emptyList();
                }
            }));
        }

        // Pro Kategorie: „ähnliche Videos“-Reihe (endlos)
        Map<String, Future<Shelf>> catJobs = new HashMap<>();
        for (final String cat : cats) {
            final List<String> seeds = catSeeds.get(cat);
            catJobs.put(cat, INNER.submit(() -> feedShelf("cat_" + cat, cat, profile, shown, seeds)));
        }

        // Angesagtes nach Rubriken
        String[][] kiosks = {
                {KIOSK_MUSIC, "Angesagt in Musik"},
                {KIOSK_GAMING, "Angesagt in Gaming"},
                {KIOSK_LIVE, "Live"},
                {KIOSK_PODCASTS, "Podcasts"},
        };
        List<Future<Shelf>> kioskJobs = new ArrayList<>();
        for (String[] k : kiosks) {
            kioskJobs.add(INNER.submit(() -> {
                try {
                    final Paged p = kiosk(k[0]);
                    List<Vid> l = new ArrayList<>();
                    for (Vid v : p.items) if (!profile.watched.contains(v.id) && !profile.hidden.contains(v.id)) l.add(v);
                    if (l.isEmpty()) return null;
                    return new Shelf("k_" + k[0], k[1], l, () -> p.more(false));
                } catch (Exception e) {
                    return null;
                }
            }));
        }

        List<Shelf> out = new ArrayList<>();

        // 1. Empfohlen für dich (der persönliche Mix, endlos)
        List<Vid> recs = new ArrayList<>();
        for (Object o : home.items) if (o instanceof Vid) recs.add((Vid) o);
        if (!recs.isEmpty()) {
            out.add(new Shelf("recs", personal ? "Empfohlen für dich" : "Angesagt", recs, home::more));
        }

        // 2. Weiterschauen
        List<Vid> cont = new ArrayList<>();
        for (Vid h : history) {
            if (cont.size() >= 20) break;
            if (h.durationSec > 0 && h.positionMs > 30_000 && h.positionMs < h.durationSec * 1000 * 0.92) cont.add(h);
        }
        if (!cont.isEmpty()) out.add(new Shelf("continue", "Weiterschauen", prep(cont), null));

        // 3. Neu von deinen Abos
        if (!profile.subs.isEmpty()) {
            try {
                List<Vid> feed = subsFeed(false);
                List<Vid> fresh = new ArrayList<>();
                for (Vid v : feed) {
                    if (fresh.size() >= 40) break;
                    if (!v.isShort && !profile.hidden.contains(v.id)) fresh.add(v);
                }
                if (!fresh.isEmpty()) out.add(new Shelf("subs", "Neu von deinen Abos", fresh, null));
            } catch (Exception ignored) {
            }
        }

        // Neueste Videos aller Kanäle, die du schaust (gesammelt, neueste zuerst)
        Map<String, List<Vid>> latestByChannel = new HashMap<>();
        for (Map.Entry<String, Future<List<Vid>>> e : latest.entrySet()) {
            try {
                latestByChannel.put(e.getKey(), e.getValue().get(40, TimeUnit.SECONDS));
            } catch (Exception ignored) {
            }
        }
        List<Vid> freshWatched = freshFrom(latestByChannel, latestByChannel.keySet(), profile, 40);
        if (freshWatched.size() >= 4) {
            out.add(new Shelf("fresh", "Neu von YouTubern, die du schaust", prep(freshWatched), null));
        }

        // „Weil du … angesehen hast“
        for (Future<Shelf> f : jobs) {
            try {
                Shelf sh = f.get(45, TimeUnit.SECONDS);
                if (sh != null && !sh.items.isEmpty()) out.add(sh);
            } catch (Exception ignored) {
            }
        }
        jobs.clear();

        // Kategorien: jeweils „Musik“ (ähnliche Videos) und „Neu in Musik“ (neueste Videos deiner Kanäle dieser Art)
        for (String cat : cats) {
            try {
                Shelf sh = catJobs.get(cat).get(45, TimeUnit.SECONDS);
                if (sh != null && !sh.items.isEmpty()) out.add(sh);
            } catch (Exception ignored) {
            }
            List<String> chs = new ArrayList<>();
            for (String ch : latestByChannel.keySet()) {
                Map<String, Integer> m = channelCats.get(ch);
                if (m == null) continue;
                String best = null;
                int bestN = 0;
                for (Map.Entry<String, Integer> e : m.entrySet()) {
                    if (e.getValue() > bestN) {
                        best = e.getKey();
                        bestN = e.getValue();
                    }
                }
                if (cat.equals(best)) chs.add(ch);
            }
            List<Vid> fresh = freshFrom(latestByChannel, chs, profile, 30);
            if (fresh.size() >= 4) {
                String t = "Musik".equals(cat) ? "Neue Musikvideos für dich" : "Neu in " + cat;
                out.add(new Shelf("new_" + cat, t, prep(fresh), null));
            }
        }

        // „Mehr von …“ für deine drei meistgeschauten Kanäle
        int shown3 = 0;
        for (String ch : topChannels) {
            if (shown3 >= 3) break;
            List<Vid> l = latestByChannel.get(ch);
            if (l == null || l.isEmpty()) continue;
            List<Vid> items = new ArrayList<>();
            for (Vid v : l) if (!profile.watched.contains(v.id) && !v.isShort) items.add(v);
            if (items.size() < 3) continue;
            out.add(new Shelf("ch_" + ch, "Mehr von " + channelNames.get(ch), prep(items), null));
            shown3++;
        }

        // Angesagtes
        for (Future<Shelf> f : kioskJobs) {
            try {
                Shelf sh = f.get(45, TimeUnit.SECONDS);
                if (sh != null && !sh.items.isEmpty()) out.add(sh);
            } catch (Exception ignored) {
            }
        }

        synchronized (Repo.class) {
            shelvesCache = out;
            shelvesCacheAt = System.currentTimeMillis();
        }
        saveShelves(out);
        return out;
    }

    // ---------------- Schutzpause bei YouTube-Sperre ----------------

    /** Bis wann keine Hintergrund-Anfragen gemacht werden (YouTube hat „Bist du ein Bot?“ verlangt). */
    private static volatile long blockedUntil;
    private static final long BLOCK_PAUSE_MS = 30 * 60_000L;

    public static class BlockedException extends Exception {
        public BlockedException() {
            super("YouTube sperrt gerade Anfragen von diesem Internetanschluss. "
                    + "MyTube macht eine Pause und versucht es in 30 Minuten wieder.");
        }
    }

    public static boolean blocked() {
        return System.currentTimeMillis() < blockedUntil;
    }

    /** Prüft einen Fehler; bei einer Bot-Sperre beginnt die Schutzpause. */
    public static void noteError(Throwable e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
                    || t instanceof org.schabi.newpipe.extractor.exceptions.ReCaptchaException) {
                blockedUntil = System.currentTimeMillis() + BLOCK_PAUSE_MS;
                android.util.Log.w("MyTube", "YouTube-Sperre erkannt – Schutzpause 30 Minuten");
                return;
            }
            t = t.getCause();
        }
    }

    /** Nach einer erfolgreichen Wiedergabe ist die Sperre offenbar vorbei. */
    public static void clearBlock() {
        blockedUntil = 0;
    }

    // ---------------- Startseite auf dem Gerät speichern ----------------

    /** So lange gilt die Startseite (danach wird sie neu berechnet). */
    static final long CACHE_MS = 3 * 60 * 60_000L;
    private static long savedAt;

    private static java.io.File shelvesFile() {
        return new java.io.File(App.get().getFilesDir(), "startseite.json");
    }

    /** Gespeicherte Startseite verwerfen (Einstellungen → „Startseite neu berechnen“). */
    public static void clearSavedHome() {
        invalidateHome();
        //noinspection ResultOfMethodCallIgnored
        shelvesFile().delete();
    }

    private static void saveShelves(List<Shelf> list) {
        try {
            org.json.JSONObject root = new org.json.JSONObject();
            root.put("at", System.currentTimeMillis());
            org.json.JSONArray arr = new org.json.JSONArray();
            for (Shelf sh : list) {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("key", sh.key);
                o.put("title", sh.title);
                o.put("more", sh.more != null);
                org.json.JSONArray items = new org.json.JSONArray();
                for (Vid v : sh.items) items.put(toJson(v));
                o.put("items", items);
                arr.put(o);
            }
            root.put("shelves", arr);
            java.io.File tmp = new java.io.File(shelvesFile().getPath() + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                out.write(root.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(shelvesFile());
        } catch (Exception e) {
            android.util.Log.w("MyTube", "Startseite nicht gespeichert", e);
        }
    }

    private static List<Shelf> loadSavedShelves(boolean ignoreAge) {
        try {
            java.io.File f = shelvesFile();
            if (!f.exists()) return null;
            byte[] data = new byte[(int) f.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                int off = 0;
                while (off < data.length) {
                    int n = in.read(data, off, data.length - off);
                    if (n < 0) break;
                    off += n;
                }
            }
            org.json.JSONObject root = new org.json.JSONObject(new String(data, java.nio.charset.StandardCharsets.UTF_8));
            long at = root.optLong("at");
            if (!ignoreAge && System.currentTimeMillis() - at > CACHE_MS) return null;
            Db db = App.db();
            Set<String> watched = db.watchedIds();
            Set<String> hidden = db.hiddenKeys();
            Set<String> shared = Collections.synchronizedSet(new HashSet<>());
            List<Shelf> out = new ArrayList<>();
            org.json.JSONArray arr = root.getJSONArray("shelves");
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.getJSONObject(i);
                String key = o.getString("key");
                List<Vid> items = new ArrayList<>();
                org.json.JSONArray ja = o.getJSONArray("items");
                for (int k = 0; k < ja.length(); k++) {
                    Vid v = fromJson(ja.getJSONObject(k));
                    if (v.id == null || hidden.contains(v.id)) continue;
                    if (v.uploaderUrl != null && hidden.contains(Db.norm(v.uploaderUrl))) continue;
                    // Gesehenes rausfiltern (ausser in „Weiterschauen“)
                    if (!"continue".equals(key) && watched.contains(v.id)) continue;
                    items.add(v);
                    shared.add(v.id);
                }
                if ("continue".equals(key)) items = continueWatching();
                if (items.isEmpty()) continue;
                out.add(new Shelf(key, o.getString("title"), items,
                        o.optBoolean("more") ? lazyMore(key, items, shared) : null));
            }
            savedAt = at;
            return out;
        } catch (Exception e) {
            android.util.Log.w("MyTube", "Gespeicherte Startseite unlesbar", e);
            return null;
        }
    }

    /** Weiterladen für eine gespeicherte Reihe – erst wenn wirklich weitergescrollt wird. */
    private static java.util.concurrent.Callable<List<Vid>> lazyMore(String key, List<Vid> items, Set<String> shared) {
        if (key.startsWith("k_")) {
            final String kioskId = key.substring(2);
            final Paged[] holder = new Paged[1];
            return () -> {
                if (holder[0] == null) {
                    holder[0] = kiosk(kioskId);
                    List<Vid> fresh = new ArrayList<>();
                    for (Vid v : holder[0].items) if (shared.add(v.id)) fresh.add(v);
                    if (!fresh.isEmpty()) return fresh;
                }
                return holder[0].more(false);
            };
        }
        final Home[] holder = new Home[1];
        final List<String> seeds = new ArrayList<>();
        for (int i = Math.max(0, items.size() - 6); i < items.size(); i++) seeds.add(items.get(i).url);
        return () -> {
            if (holder[0] == null) {
                Db db = App.db();
                Home h = new Home(new Profile(db.history(250), db.subUrls(), db.hiddenKeys()), shared);
                for (String u : seeds) h.seedQueue.add(u);
                holder[0] = h;
            }
            return holder[0].more();
        };
    }

    private static org.json.JSONObject toJson(Vid v) throws org.json.JSONException {
        org.json.JSONObject o = new org.json.JSONObject();
        o.put("url", v.url);
        o.put("id", v.id);
        o.put("title", v.title);
        o.put("uploader", v.uploader);
        o.put("uploaderUrl", v.uploaderUrl);
        o.put("avatar", v.uploaderAvatar);
        o.put("thumb", v.thumb);
        o.put("dur", v.durationSec);
        o.put("views", v.views);
        o.put("date", v.dateText);
        o.put("pub", v.publishedMs);
        o.put("live", v.live);
        o.put("pos", v.positionMs);
        return o;
    }

    private static Vid fromJson(org.json.JSONObject o) {
        Vid v = new Vid();
        v.url = o.optString("url", null);
        v.id = o.optString("id", null);
        v.title = o.optString("title", "");
        v.uploader = o.optString("uploader", null);
        v.uploaderUrl = o.optString("uploaderUrl", null);
        v.uploaderAvatar = o.optString("avatar", null);
        v.thumb = o.optString("thumb", null);
        v.durationSec = o.optLong("dur", -1);
        v.views = o.optLong("views", -1);
        v.dateText = o.optString("date", null);
        v.publishedMs = o.optLong("pub", 0);
        v.live = o.optBoolean("live", false);
        v.positionMs = o.optLong("pos", 0);
        return v;
    }

    /** Neueste, noch nicht gesehene Videos der angegebenen Kanäle, neueste zuerst, max. 4 pro Kanal. */
    private static List<Vid> freshFrom(Map<String, List<Vid>> byChannel, java.util.Collection<String> channels,
                                       Profile profile, int max) {
        List<Vid> all = new ArrayList<>();
        Map<Vid, Integer> rank = new HashMap<>();
        for (String ch : channels) {
            List<Vid> l = byChannel.get(ch);
            if (l == null) continue;
            int n = 0;
            for (int i = 0; i < l.size() && n < 4; i++) {
                Vid v = l.get(i);
                if (v.id == null || v.isShort || profile.watched.contains(v.id) || profile.hidden.contains(v.id)) continue;
                rank.put(v, i);
                all.add(v);
                n++;
            }
        }
        Collections.sort(all, (x, y) -> {
            if (x.publishedMs > 0 && y.publishedMs > 0) return Long.compare(y.publishedMs, x.publishedMs);
            return Integer.compare(rank.get(x), rank.get(y));
        });
        List<Vid> out = dedupe(all);
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    /** Eine Reihe aus „Ähnliche Videos“ zu bestimmten Ausgangsvideos, die sich endlos fortsetzt. */
    private static Shelf feedShelf(String key, String title, Profile profile, Set<String> shown, List<String> seeds) {
        try {
            Home h = new Home(profile, shown);
            for (String s : seeds) h.seedQueue.add(s);
            List<Vid> first = h.more();
            if (first.size() < 8) first.addAll(h.more());
            return first.isEmpty() ? null : new Shelf(key, title, first, h::more);
        } catch (Exception e) {
            return null;
        }
    }

    /** Frische „Weiterschauen“-Liste (z. B. nach dem Zurückkehren aus dem Player). */
    public static List<Vid> continueWatching() {
        List<Vid> cont = new ArrayList<>();
        for (Vid h : App.db().history(80)) {
            if (cont.size() >= 20) break;
            if (h.durationSec > 0 && h.positionMs > 30_000 && h.positionMs < h.durationSec * 1000 * 0.92) cont.add(h);
        }
        return prep(cont);
    }

    // ---------------- Kanalbilder ----------------

    private static Map<String, String> avatarMap;

    private static synchronized Map<String, String> avatarMap() {
        if (avatarMap == null) avatarMap = new HashMap<>(App.db().avatars());
        return avatarMap;
    }

    /** Merkt sich Kanalbilder und ergänzt fehlende aus dem Zwischenspeicher. */
    public static List<Vid> prep(List<Vid> list) {
        if (list == null) return null;
        Map<String, String> fresh = new HashMap<>();
        Map<String, String> map = avatarMap();
        synchronized (Repo.class) {
            for (Vid v : list) {
                if (v.uploaderUrl == null) continue;
                String key = Db.norm(v.uploaderUrl);
                if (v.isChannel && v.uploaderAvatar == null) v.uploaderAvatar = v.thumb;
                if (v.uploaderAvatar != null) {
                    if (!v.uploaderAvatar.equals(map.get(key))) {
                        map.put(key, v.uploaderAvatar);
                        fresh.put(key, v.uploaderAvatar);
                    }
                } else {
                    v.uploaderAvatar = map.get(key);
                }
            }
        }
        if (!fresh.isEmpty()) {
            try {
                App.db().saveAvatars(fresh);
            } catch (Exception ignored) {
            }
        }
        return list;
    }

    public static void rememberAvatar(String channelUrl, String avatar) {
        if (channelUrl == null || avatar == null) return;
        Vid v = new Vid();
        v.uploaderUrl = channelUrl;
        v.uploaderAvatar = avatar;
        prep(Collections.singletonList(v));
    }

    // ---------------- Ähnliche Videos ----------------

    private static final Map<String, List<Vid>> relatedCache = Collections.synchronizedMap(
            new LinkedHashMap<String, List<Vid>>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<Vid>> e) {
                    return size() > 40;
                }
            });

    /** Ähnliche Videos über die Suche: Titel (und Kanal) des Videos aus dem Verlauf. */
    private static List<Vid> relatedBySearch(String id) {
        if (id == null) return Collections.emptyList();
        try {
            Vid src = null;
            for (Vid v : App.db().history(300)) {
                if (id.equals(v.id)) {
                    src = v;
                    break;
                }
            }
            if (src == null || src.title == null) return Collections.emptyList();
            String q = src.title.replaceAll("[\\[\\](){}|#\"“”„]", " ").replaceAll("\\s+", " ").trim();
            if (q.length() > 80) q = q.substring(0, 80);
            List<Vid> out = new ArrayList<>();
            for (Vid v : search(q).items) {
                if (v.id != null && !v.id.equals(id) && !v.isChannel) out.add(v);
            }
            if (id != null && !out.isEmpty()) relatedCache.put(id, out);
            return out;
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    public static List<Vid> related(String url) throws Exception {
        String id = Vid.idFromUrl(url);
        if (id != null) {
            List<Vid> cached = relatedCache.get(id);
            if (cached != null) return cached;
        }
        if (blocked()) return relatedBySearch(id);
        StreamInfo info;
        try {
            info = StreamInfo.getInfo(yt(), url);
        } catch (Exception e) {
            noteError(e);
            // Video-Seite gesperrt? Ähnliche Videos dann über die Suche finden (die ist nicht gesperrt)
            List<Vid> alt = relatedBySearch(id);
            if (!alt.isEmpty()) return alt;
            throw e;
        }
        try {
            App.db().setCategory(id, info.getCategory()); // Kategorie im Verlauf nachtragen
        } catch (Exception ignored) {
        }
        List<Vid> l = prep(Vid.fromAll(info.getRelatedItems(), false));
        if (id != null) relatedCache.put(id, l);
        return l;
    }

    public static void cacheRelated(String id, List<Vid> l) {
        if (id != null && l != null) relatedCache.put(id, l);
    }

    public static List<Vid> dedupe(List<Vid> in) {
        Set<String> seen = new HashSet<>();
        List<Vid> out = new ArrayList<>();
        for (Vid v : in) {
            String key = v.id != null ? v.id : v.url;
            if (key != null && seen.add(key)) out.add(v);
        }
        return out;
    }
}
