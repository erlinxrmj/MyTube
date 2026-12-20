package app.flimmer.tv;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.TextureView;

import androidx.annotation.OptIn;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;

import org.schabi.newpipe.extractor.stream.StreamInfo;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Stumme Videovorschau wie bei YouTube: Bleibt der Fokus kurz auf einer Kachel,
 * spielt das Video direkt im Vorschaubild. Es gibt immer nur eine Vorschau gleichzeitig.
 */
@OptIn(markerClass = UnstableApi.class)
public final class Preview {

    /** So lange muss man auf einer Kachel bleiben, bevor die Vorschau startet. */
    private static final long DELAY_MS = 2000;
    /** Länge einer Vorschau. */
    private static final long LENGTH_MS = 30_000;

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final Playback PLAYBACK = new Playback();

    /** Bereits geladene Video-Infos (auch für den Player, damit nichts doppelt geladen wird). */
    private static final Map<String, Cached> INFOS = Collections.synchronizedMap(
            new LinkedHashMap<String, Cached>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Cached> e) {
                    return size() > 20;
                }
            });

    private static final class Cached {
        final StreamInfo info;
        final long at = System.currentTimeMillis();

        Cached(StreamInfo info) {
            this.info = info;
        }
    }

    private static ExoPlayer player;
    private static TextureView view;
    private static Tile current;
    private static int token;

    private Preview() {}

    /** Gespeicherte Video-Infos, falls nicht älter als 20 Minuten (Video-Links laufen später ab). */
    public static StreamInfo cached(String id) {
        if (id == null) return null;
        Cached c = INFOS.get(id);
        if (c == null || System.currentTimeMillis() - c.at > 20 * 60_000) return null;
        return c.info;
    }

    /** Von den Kacheln aufgerufen, wenn sie den Fokus bekommen oder verlieren. */
    public static void focus(Tile t, boolean has) {
        if (has) {
            stop();
            if (!Prefs.previews()) return;
            current = t;
            final int tk = token;
            H.postDelayed(() -> start(t, tk), DELAY_MS);
        } else if (t == current) {
            stop();
        }
    }

    private static void start(Tile t, int tk) {
        if (tk != token || t != current) return;
        final Vid v = t.vid();
        if (v == null || v.live || v.id == null || v.url == null) return;
        if (Repo.blocked()) return; // während einer YouTube-Sperre keine Vorschauen
        Bg.run(() -> {
            StreamInfo si = cached(v.id);
            if (si == null) {
                si = StreamInfo.getInfo(Repo.yt(), v.url);
                INFOS.put(v.id, new Cached(si));
                Repo.cacheRelated(v.id, Repo.prep(Vid.fromAll(si.getRelatedItems(), false)));
            }
            return PLAYBACK.build(si, 480);
        }, new Bg.Done<Playback.Result>() {
            @Override
            public void ok(Playback.Result r) {
                if (tk != token || t != current || r.live) return;
                show(t, v, r);
            }
        });
    }

    private static void show(Tile t, Vid v, Playback.Result r) {
        Context c = t.itemView.getContext();
        if (player == null) {
            player = new ExoPlayer.Builder(c.getApplicationContext()).build();
            player.setVolume(0f);
            player.setRepeatMode(Player.REPEAT_MODE_OFF);
            player.addListener(new Player.Listener() {
                @Override
                public void onRenderedFirstFrame() {
                    if (view != null) view.animate().alpha(1f).setDuration(250).start();
                }

                @Override
                public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_ENDED) stop();
                }

                @Override
                public void onPlayerError(androidx.media3.common.PlaybackException error) {
                    stop();
                }
            });
        }
        view = new TextureView(c);
        view.setAlpha(0f);
        t.attachPreview(view);
        player.setVideoTextureView(view);

        long start = 0;
        if (v.positionMs > 5000) start = v.positionMs;
        else if (v.durationSec > 60) start = Math.min(v.durationSec * 1000 / 7, 90_000);
        player.setMediaSource(r.source, start);
        player.prepare();
        player.play();

        final int tk = token;
        H.postDelayed(() -> {
            if (tk == token) stop();
        }, LENGTH_MS);
    }

    /** Vorschau beenden und das Vorschaubild wieder zeigen. */
    public static void stop() {
        token++;
        H.removeCallbacksAndMessages(null);
        if (player != null) {
            player.stop();
            player.clearMediaItems();
            player.clearVideoSurface();
        }
        if (view != null && current != null) current.detachPreview(view);
        view = null;
        current = null;
    }

    public static boolean isOn(Tile t) {
        return t == current;
    }

    /** Beim Schliessen der App alles freigeben. */
    public static void release() {
        stop();
        if (player != null) {
            player.release();
            player = null;
        }
    }
}
