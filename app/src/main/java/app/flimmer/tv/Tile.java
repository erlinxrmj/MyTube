package app.flimmer.tv;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;

/** Eine Video-Kachel wie bei YouTube: Vorschaubild, darunter Kanalbild, Titel, Kanal, Aufrufe • Datum. */
public class Tile extends RecyclerView.ViewHolder {

    /** Was beim Anklicken / langen Drücken passiert. */
    public interface Actions {
        void open(Vid v);

        void menu(Vid v);
    }

    private boolean showUploader = true;
    private final Actions actions;

    final VideoGrid.Thumb thumbBox;
    final ImageView thumb, avatar;
    final TextView duration, title, channel, stats, initial;
    final FrameLayout avatarBox;
    final View progressTrack, progressFill;
    final View ring;
    Vid vid;

    /** @param widthPx feste Breite (für Reihen) oder -1 für volle Spaltenbreite (Raster) */
    public Tile(Context c, int widthPx, Actions actions) {
        super(new LinearLayout(c));
        this.actions = actions;
        LinearLayout card = (LinearLayout) itemView;
        card.setOrientation(LinearLayout.VERTICAL);
        int m = Ui.dp(c, 8);
        RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                widthPx > 0 ? widthPx : ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(m, m, m, Ui.dp(c, 18));
        card.setLayoutParams(lp);
        card.setFocusable(true);
        card.setClickable(true);
        card.setPadding(Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4));

        float radius = Ui.dp(c, 12);
        thumbBox = new VideoGrid.Thumb(c);
        thumbBox.setBackground(Ui.round(Ui.SURFACE, radius));
        Ui.clipRound(thumbBox, radius);
        thumb = new ImageView(c);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbBox.addView(thumb, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        duration = Ui.text(c, 14, Color.WHITE, Ui.medium(c));
        duration.setBackground(Ui.round(0xCC000000, Ui.dp(c, 4)));
        duration.setPadding(Ui.dp(c, 4), Ui.dp(c, 2), Ui.dp(c, 4), Ui.dp(c, 2));
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        dlp.setMargins(0, 0, Ui.dp(c, 8), Ui.dp(c, 8));
        thumbBox.addView(duration, dlp);

        progressTrack = new View(c);
        progressTrack.setBackgroundColor(0x99717171);
        thumbBox.addView(progressTrack, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, Ui.dp(c, 4), Gravity.BOTTOM));
        progressFill = new View(c);
        progressFill.setBackgroundColor(Ui.ACCENT);
        thumbBox.addView(progressFill, new FrameLayout.LayoutParams(0, Ui.dp(c, 4), Gravity.BOTTOM | Gravity.START));

        ring = new View(c);
        ring.setBackground(Ui.ring(Color.WHITE, Ui.dp(c, 4), radius));
        ring.setVisibility(View.GONE);
        thumbBox.addView(ring, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        card.addView(thumbBox, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Zeile unter dem Bild: Kanalbild links, Texte rechts – wie bei YouTube
        LinearLayout info = new LinearLayout(c);
        info.setOrientation(LinearLayout.HORIZONTAL);
        info.setPadding(0, Ui.dp(c, 12), 0, 0);

        avatarBox = new FrameLayout(c);
        GradientDrawable oval = new GradientDrawable();
        oval.setShape(GradientDrawable.OVAL);
        oval.setColor(Ui.SURFACE);
        avatarBox.setBackground(oval);
        Ui.clipCircle(avatarBox);
        initial = Ui.text(c, 18, Color.WHITE, Ui.medium(c));
        initial.setGravity(Gravity.CENTER);
        avatarBox.addView(initial, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        avatar = new ImageView(c);
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        avatarBox.addView(avatar, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(Ui.dp(c, 44), Ui.dp(c, 44));
        alp.rightMargin = Ui.dp(c, 12);
        info.addView(avatarBox, alp);

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        title = Ui.lines(Ui.text(c, 19, Ui.TEXT, Ui.medium(c)), 2);
        title.setLineSpacing(Ui.dp(c, 3), 1f);
        texts.addView(title);
        channel = Ui.lines(Ui.text(c, 15, Ui.TEXT2, Ui.regular(c)), 1);
        channel.setPadding(0, Ui.dp(c, 6), 0, 0);
        texts.addView(channel);
        stats = Ui.lines(Ui.text(c, 15, Ui.TEXT2, Ui.regular(c)), 1);
        stats.setPadding(0, Ui.dp(c, 3), 0, 0);
        texts.addView(stats);
        info.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(info);

        card.setOnFocusChangeListener((v, has) -> {
            Preview.focus(this, has);
            ring.setVisibility(has ? View.VISIBLE : View.GONE);
            card.animate().scaleX(has ? 1.05f : 1f).scaleY(has ? 1.05f : 1f).setDuration(150).start();
            card.setElevation(has ? Ui.dp(c, 8) : 0);
            title.setTextColor(has ? Color.WHITE : Ui.TEXT);
        });
        card.setOnClickListener(v -> {
            if (this.actions != null && vid != null) this.actions.open(vid);
        });
        card.setOnLongClickListener(v -> {
            if (this.actions != null && vid != null) this.actions.menu(vid);
            return true;
        });
    }

    public Vid vid() {
        return vid;
    }

    /** Vorschau-Video über das Vorschaubild legen (unter Dauer und Fokus-Rahmen). */
    void attachPreview(View v) {
        thumbBox.addView(v, 1, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
    }

    void detachPreview(View v) {
        thumbBox.removeView(v);
    }

    public void bind(Vid v, boolean showUploader) {
        if (Preview.isOn(this)) Preview.stop();
        this.showUploader = showUploader;
        vid = v;
        Context c = itemView.getContext();
        title.setText(v.title);
        if (showUploader) {
            avatarBox.setVisibility(View.VISIBLE);
            channel.setVisibility(View.VISIBLE);
            channel.setText(v.uploader == null ? "" : v.uploader);
            String name = v.uploader == null ? "?" : v.uploader.trim();
            initial.setText(name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase());
            ((GradientDrawable) avatarBox.getBackground()).setColor(Ui.avatarColor(v.uploader));
            if (v.uploaderAvatar != null) {
                Glide.with(avatar).load(v.uploaderAvatar).circleCrop().into(avatar);
            } else {
                Glide.with(avatar).clear(avatar);
                avatar.setImageDrawable(null);
            }
        } else {
            avatarBox.setVisibility(View.GONE);
            channel.setVisibility(View.GONE);
        }
        stats.setText(Fmt.stats(v));
        if (v.live) {
            duration.setText("● LIVE");
            duration.setBackground(Ui.round(Ui.LIVE, Ui.dp(c, 4)));
            duration.setVisibility(View.VISIBLE);
        } else {
            String d = v.isShort && v.durationSec <= 0 ? "SHORTS" : Fmt.duration(v.durationSec);
            duration.setText(d);
            duration.setBackground(Ui.round(0xCC000000, Ui.dp(c, 4)));
            duration.setVisibility(d == null ? View.GONE : View.VISIBLE);
        }
        boolean showProgress = v.positionMs > 5000 && v.durationSec > 0;
        progressTrack.setVisibility(showProgress ? View.VISIBLE : View.GONE);
        progressFill.setVisibility(showProgress ? View.VISIBLE : View.GONE);
        if (showProgress) {
            float frac = Math.min(1f, v.positionMs / (v.durationSec * 1000f));
            thumbBox.post(() -> {
                ViewGroup.LayoutParams lp = progressFill.getLayoutParams();
                lp.width = Math.max(Ui.dp(c, 4), (int) (thumbBox.getWidth() * frac));
                progressFill.setLayoutParams(lp);
            });
        }
        Glide.with(thumb).load(v.thumb).placeholder(new ColorDrawable(Ui.SURFACE)).centerCrop().into(thumb);
    }
}
