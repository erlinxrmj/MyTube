package app.flimmer.tv;

import android.content.Context;
import android.graphics.Rect;
import android.os.Parcelable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Startseite wie bei YouTube auf dem Fernseher: untereinander Reihen mit Überschrift
 * (Empfohlen, Weiterschauen, Musik …), jede Reihe lässt sich nach rechts endlos durchscrollen.
 */
public class ShelfView extends FrameLayout {

    public interface Listener {
        void onVideo(Vid v);

        /** @param remove entfernt die Kachel aus ihrer Reihe (nach „Nicht interessiert“) */
        void onVideoMenu(Vid v, Runnable remove);
    }

    private final RecyclerView rows;
    private final ProgressBar progress;
    private final TextView message;
    private final List<Repo.Shelf> shelves = new ArrayList<>();
    private final Map<String, RowAdapter> adapters = new HashMap<>();
    private final Map<String, Parcelable> rowState = new HashMap<>();
    private Listener listener;
    private final int tileWidth;

    public ShelfView(Context c) {
        super(c);
        // So breit, dass gut drei Kacheln und ein Stück der vierten zu sehen sind (wie bei YouTube)
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int usable = screenW - Ui.dp(c, 80) - Ui.dp(c, 40);
        tileWidth = Math.round(usable / 3.25f) - Ui.dp(c, 16);

        rows = new RecyclerView(c);
        rows.setLayoutManager(new TopAlignManager(c, LinearLayoutManager.VERTICAL));
        rows.setAdapter(new ShelfAdapter());
        rows.setItemAnimator(null);
        rows.setClipToPadding(false);
        rows.setPadding(0, Ui.dp(c, 18), 0, Ui.dp(c, 200));
        rows.setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
        addView(rows, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        progress = new ProgressBar(c);
        progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        addView(progress, new LayoutParams(Ui.dp(c, 48), Ui.dp(c, 48), Gravity.CENTER));
        progress.setVisibility(GONE);

        message = Ui.text(c, 17, Ui.TEXT2, Ui.medium(c));
        message.setGravity(Gravity.CENTER);
        message.setLineSpacing(Ui.dp(c, 4), 1f);
        message.setPadding(Ui.dp(c, 60), 0, Ui.dp(c, 60), 0);
        addView(message, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        message.setVisibility(GONE);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void showLoading() {
        clear();
        message.setVisibility(GONE);
        progress.setVisibility(VISIBLE);
    }

    public void showMessage(String text) {
        clear();
        progress.setVisibility(GONE);
        message.setText(text);
        message.setVisibility(VISIBLE);
    }

    private void clear() {
        shelves.clear();
        adapters.clear();
        rowState.clear();
        rows.getAdapter().notifyDataSetChanged();
    }

    public void setShelves(List<Repo.Shelf> list) {
        progress.setVisibility(GONE);
        message.setVisibility(GONE);
        shelves.clear();
        adapters.clear();
        rowState.clear();
        shelves.addAll(list);
        rows.getAdapter().notifyDataSetChanged();
        rows.scrollToPosition(0);
    }

    /** Eine Reihe neu befüllen (z. B. „Weiterschauen“ nach dem Zurückkommen aus dem Player). */
    public void replaceShelf(String key, List<Vid> items) {
        for (int i = 0; i < shelves.size(); i++) {
            Repo.Shelf s = shelves.get(i);
            if (!s.key.equals(key)) continue;
            s.items.clear();
            s.items.addAll(items);
            RowAdapter a = adapters.get(key);
            if (a != null) a.notifyDataSetChanged();
            if (items.isEmpty()) {
                shelves.remove(i);
                rows.getAdapter().notifyItemRemoved(i);
            }
            return;
        }
    }

    public boolean hasShelves() {
        return !shelves.isEmpty();
    }

    /** Fokus auf die erste Kachel der ersten Reihe. */
    public boolean focusFirst() {
        if (shelves.isEmpty()) return false;
        rows.scrollToPosition(0);
        rows.post(() -> {
            RecyclerView.ViewHolder h = rows.findViewHolderForAdapterPosition(0);
            if (!(h instanceof RowHolder)) return;
            RecyclerView inner = ((RowHolder) h).list;
            RecyclerView.ViewHolder t = inner.findViewHolderForAdapterPosition(0);
            if (t != null) t.itemView.requestFocus();
            else inner.requestFocus();
        });
        return true;
    }

    // ------------------------------------------------------------------ Reihen

    private class ShelfAdapter extends RecyclerView.Adapter<RowHolder> {
        @Override
        public int getItemCount() {
            return shelves.size();
        }

        @NonNull
        @Override
        public RowHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new RowHolder(parent.getContext());
        }

        @Override
        public void onBindViewHolder(@NonNull RowHolder h, int position) {
            h.bind(shelves.get(position));
        }

        @Override
        public void onViewRecycled(@NonNull RowHolder h) {
            h.saveState();
        }
    }

    private class RowHolder extends RecyclerView.ViewHolder {
        final TextView title;
        final RecyclerView list;
        Repo.Shelf shelf;

        RowHolder(Context c) {
            super(new LinearLayout(c));
            LinearLayout l = (LinearLayout) itemView;
            l.setOrientation(LinearLayout.VERTICAL);
            l.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            l.setClipChildren(false);
            l.setClipToPadding(false);
            l.setPadding(0, 0, 0, Ui.dp(c, 6));

            title = Ui.lines(Ui.text(c, 22, Ui.TEXT, Ui.medium(c)), 1);
            title.setPadding(Ui.dp(c, 36), Ui.dp(c, 8), Ui.dp(c, 36), Ui.dp(c, 4));
            l.addView(title);

            list = new RecyclerView(c);
            list.setLayoutManager(new TopAlignManager(c, LinearLayoutManager.HORIZONTAL));
            list.setClipToPadding(false);
            list.setClipChildren(false);
            list.setItemAnimator(null);
            list.setPadding(Ui.dp(c, 28), 0, Ui.dp(c, 28), 0);
            list.setHasFixedSize(true);
            l.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        void bind(Repo.Shelf s) {
            saveState();
            shelf = s;
            title.setText(s.title);
            RowAdapter a = adapters.get(s.key);
            if (a == null) {
                a = new RowAdapter(s);
                adapters.put(s.key, a);
            }
            list.setAdapter(a);
            Parcelable st = rowState.get(s.key);
            if (st != null && list.getLayoutManager() != null) list.getLayoutManager().onRestoreInstanceState(st);
            else list.scrollToPosition(0);
        }

        void saveState() {
            if (shelf != null && list.getLayoutManager() != null) {
                rowState.put(shelf.key, list.getLayoutManager().onSaveInstanceState());
            }
        }
    }

    // ------------------------------------------------------------------ Kacheln einer Reihe

    private class RowAdapter extends RecyclerView.Adapter<Tile> {
        final Repo.Shelf shelf;
        boolean loading;

        RowAdapter(Repo.Shelf s) {
            shelf = s;
        }

        @Override
        public int getItemCount() {
            return shelf.items.size();
        }

        @NonNull
        @Override
        public Tile onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            final Tile[] self = new Tile[1];
            Tile t = new Tile(parent.getContext(), tileWidth, new Tile.Actions() {
                @Override
                public void open(Vid v) {
                    if (listener != null) listener.onVideo(v);
                }

                @Override
                public void menu(Vid v) {
                    if (listener != null) listener.onVideoMenu(v, () -> remove(v));
                }
            });
            self[0] = t;
            // Am Ende der Reihe nicht in eine andere Reihe springen
            t.itemView.setOnKeyListener((v, keyCode, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN || keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                int pos = self[0].getBindingAdapterPosition();
                return pos >= 0 && pos == getItemCount() - 1;
            });
            return t;
        }

        @Override
        public void onBindViewHolder(@NonNull Tile h, int position) {
            h.bind(shelf.items.get(position), true);
            if (!loading && shelf.more != null && position >= shelf.items.size() - 6) loadMore();
        }

        void remove(Vid v) {
            int i = shelf.items.indexOf(v);
            if (i < 0) return;
            shelf.items.remove(i);
            notifyItemRemoved(i);
        }

        void loadMore() {
            loading = true;
            final java.util.concurrent.Callable<List<Vid>> more = shelf.more;
            Bg.run(more, new Bg.Done<List<Vid>>() {
                @Override
                public void ok(List<Vid> result) {
                    loading = false;
                    if (result == null || result.isEmpty()) {
                        shelf.more = null; // nichts mehr da
                        return;
                    }
                    int start = shelf.items.size();
                    shelf.items.addAll(result);
                    notifyItemRangeInserted(start, result.size());
                }

                @Override
                public void fail(Exception e) {
                    loading = false;
                }
            });
        }
    }

    // ------------------------------------------------------------------ Scrollen wie bei YouTube

    /**
     * Hält das fokussierte Element an einer festen Stelle: die aktive Reihe oben,
     * die aktive Kachel links – statt nur so wenig wie nötig zu scrollen.
     */
    private static class TopAlignManager extends LinearLayoutManager {
        TopAlignManager(Context c, int orientation) {
            super(c, orientation, false);
        }

        @Override
        public boolean requestChildRectangleOnScreen(@NonNull RecyclerView parent, @NonNull View child,
                                                     @NonNull Rect rect, boolean immediate,
                                                     boolean focusedChildVisible) {
            int dx = 0, dy = 0;
            if (getOrientation() == VERTICAL) {
                dy = child.getTop() - parent.getPaddingTop();
            } else {
                int pos = getPosition(child);
                // die ersten Kacheln bleiben, wo sie sind; danach wandert die Reihe mit
                if (pos > 0) dx = child.getLeft() - parent.getPaddingLeft() - child.getWidth() / 3;
                else dx = child.getLeft() - parent.getPaddingLeft();
            }
            if (dx == 0 && dy == 0) return false;
            if (immediate) parent.scrollBy(dx, dy);
            else parent.smoothScrollBy(dx, dy);
            return true;
        }
    }
}
