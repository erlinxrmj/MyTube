package app.flimmer.tv;

import java.util.ArrayDeque;

/** Kurzes Protokoll der letzten Schritte beim Laden eines Videos – wird unter dem Ladekreis angezeigt. */
final class Diag {

    private Diag() {
    }

    private static final ArrayDeque<String> LINES = new ArrayDeque<>();
    private static long start = System.currentTimeMillis();

    static synchronized void reset() {
        LINES.clear();
        start = System.currentTimeMillis();
    }

    static synchronized void log(String s) {
        long t = System.currentTimeMillis() - start;
        LINES.addLast(String.format(java.util.Locale.ROOT, "%.1fs %s", t / 1000.0, s));
        while (LINES.size() > 7) LINES.removeFirst();
        android.util.Log.i("MyTube", "Diag: " + s);
    }

    static synchronized String text() {
        return String.join("\n", LINES);
    }
}
