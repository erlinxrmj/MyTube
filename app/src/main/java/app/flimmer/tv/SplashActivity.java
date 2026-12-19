package app.flimmer.tv;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;

/**
 * Start-Animation: Der Play-Button erscheint in der Mitte, gleitet dann nach links,
 * während der Schriftzug „MyTube“ dahinter hervorfährt. Danach öffnet sich die App.
 * Im Hintergrund wird die Startseite schon vorgeladen.
 */
public class SplashActivity extends Activity {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean started;

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Ui.fixScale(base));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Repo.preloadHome();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);

        int h = Ui.dp(this, 68);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        Drawable btnD = getDrawable(R.drawable.logo_button);
        Drawable wordD = getDrawable(R.drawable.logo_word);
        int btnW = btnD == null ? h : Math.round(h * btnD.getIntrinsicWidth() / (float) btnD.getIntrinsicHeight());
        int wordW = wordD == null ? h * 2 : Math.round(h * wordD.getIntrinsicWidth() / (float) wordD.getIntrinsicHeight());

        ImageView button = new ImageView(this);
        button.setImageDrawable(btnD);
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        row.addView(button, new LinearLayout.LayoutParams(btnW, h));

        // Der Schriftzug sitzt in einem Rahmen, dessen Breite von 0 auf voll wächst
        FrameLayout clip = new FrameLayout(this);
        clip.setClipChildren(true);
        ImageView word = new ImageView(this);
        word.setImageDrawable(wordD);
        word.setScaleType(ImageView.ScaleType.FIT_START);
        clip.addView(word, new FrameLayout.LayoutParams(wordW, h, Gravity.START | Gravity.CENTER_VERTICAL));
        int gap = Ui.dp(this, 10);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, h);
        clp.leftMargin = 0;
        row.addView(clip, clp);

        setContentView(root);

        // 1. Button taucht auf
        button.setAlpha(0f);
        button.setScaleX(0.6f);
        button.setScaleY(0.6f);
        button.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(380)
                .setInterpolator(new OvershootInterpolator(1.6f)).setStartDelay(120).start();

        // 2. Schriftzug fährt heraus, der Button rutscht dabei nach links
        word.setTranslationX(-wordW * 0.35f);
        handler.postDelayed(() -> {
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(520);
            a.setInterpolator(new DecelerateInterpolator(1.8f));
            a.addUpdateListener(v -> {
                float f = (float) v.getAnimatedValue();
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) clip.getLayoutParams();
                lp.width = Math.round((wordW + gap) * f);
                lp.leftMargin = 0;
                clip.setLayoutParams(lp);
                FrameLayout.LayoutParams wl = (FrameLayout.LayoutParams) word.getLayoutParams();
                wl.leftMargin = gap;
                word.setLayoutParams(wl);
                word.setTranslationX(-wordW * 0.35f * (1f - f));
                word.setAlpha(Math.min(1f, f * 1.6f));
            });
            a.start();
        }, 620);

        // 3. Kurz stehen lassen, dann in die App
        handler.postDelayed(this::openApp, 1900);
    }

    private void openApp() {
        if (started || isFinishing()) return;
        started = true;
        startActivity(new Intent(this, MainActivity.class));
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
