package app.flimmer.tv;

import android.app.Activity;

import java.util.List;

/**
 * Startseite wie bei YouTube auf dem Fernseher: Reihen nach Themen untereinander
 * (Empfohlen, Weiterschauen, Neu von deinen Abos, deine Lieblings-Kategorien …),
 * jede Reihe nach rechts endlos scrollbar.
 */
public class HomeScreen extends Screen {

    private final ShelfView shelves;
    private int token;
    private long lastLoad;

    public HomeScreen(Activity a) {
        super(a);
        shelves = new ShelfView(a);
        addView(shelves, new LayoutParams(-1, -1));
        shelves.setListener(new ShelfView.Listener() {
            @Override
            public void onVideo(Vid v) {
                PlayerActivity.open(activity, v.url);
            }

            @Override
            public void onVideoMenu(Vid v, Runnable remove) {
                Menus.video(activity, v, null, remove);
            }
        });
    }

    @Override
    protected void onShow(boolean firstTime) {
        if (firstTime) load(false);
    }

    @Override
    public void onResumeScreen() {
        if (System.currentTimeMillis() - lastLoad > Repo.CACHE_MS) {
            // Wie bei YouTube: nach längerer Pause frische Empfehlungen
            load(true);
        } else if (shelves.hasShelves()) {
            // „Weiterschauen“ sofort aktualisieren (Fortschritt des gerade geschauten Videos)
            final int t = token;
            Bg.run(Repo::continueWatching, new Bg.Done<List<Vid>>() {
                @Override
                public void ok(List<Vid> l) {
                    if (t == token && alive()) shelves.replaceShelf("continue", l);
                }
            });
        }
    }

    @Override
    public boolean focusContent() {
        return shelves.focusFirst();
    }

    private void load(boolean force) {
        final int t = ++token;
        lastLoad = System.currentTimeMillis();
        shelves.showLoading();
        Bg.run(() -> Repo.shelves(force), new Bg.Done<List<Repo.Shelf>>() {
            @Override
            public void ok(List<Repo.Shelf> list) {
                if (t != token || !alive()) return;
                if (list.isEmpty()) {
                    shelves.showMessage("Gerade konnte nichts geladen werden.\nPrüfe die Internetverbindung und versuche es nochmal.");
                    return;
                }
                shelves.setShelves(list);
                if (activity instanceof MainActivity && ((MainActivity) activity).contentShouldTakeFocus()) {
                    shelves.focusFirst();
                }
            }

            @Override
            public void fail(Exception e) {
                if (t != token || !alive()) return;
                shelves.showMessage("Die Startseite konnte nicht geladen werden.\n" + msg(e));
            }
        });
    }

    static String msg(Exception e) {
        if (e instanceof java.net.UnknownHostException) return "Keine Internetverbindung.";
        return e.getMessage() == null ? "" : e.getMessage();
    }
}
