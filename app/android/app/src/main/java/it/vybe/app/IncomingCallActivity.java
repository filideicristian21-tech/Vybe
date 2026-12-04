package it.vybe.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * La schermata di chiamata in arrivo sopra il blocco schermo, con lo stile di Vybe: logo in alto, "Chiamata Vybe", foto, nome,
 * e i due pulsanti grandi Rifiuta (rosso) e Rispondi (verde).
 * Se la apro con act=ans|rej (pulsanti della notifica) non mostro niente: passo l'azione e mi chiudo.
 */
public class IncomingCallActivity extends Activity {
    private static WeakReference<IncomingCallActivity> showing = new WeakReference<>(null);

    private String cid;

    static void closeAll() {
        IncomingCallActivity a = showing.get();
        if (a != null && !a.isFinishing()) a.finish();
        showing = new WeakReference<>(null);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (handleAct(getIntent())) return;
        overLock();
        showing = new WeakReference<>(this);
        render(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (handleAct(intent)) return;
        render(intent);
    }

    @Override
    protected void onDestroy() {
        if (showing.get() == this) showing = new WeakReference<>(null);
        super.onDestroy();
    }

    private boolean handleAct(Intent i) {
        String act = i != null ? i.getStringExtra("act") : null;
        if (act == null) return false;
        CallNotifier.act(this, act, i.getStringExtra("cid"));
        finish();
        overridePendingTransition(0, 0);
        return true;
    }

    private void overLock() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private void render(Intent i) {
        cid = CallNotifier.clean(i.getStringExtra("cid"));
        final String nome = CallNotifier.name(i.getStringExtra("nome"));
        final boolean video = i.getBooleanExtra("v", false);
        final String foto = i.getStringExtra("foto");
        if (cid.isEmpty()) { finish(); return; }

        FrameLayout root = new FrameLayout(this);
        root.setBackground(background());

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setGravity(Gravity.CENTER_HORIZONTAL);
        top.setPadding(dp(24), dp(64), dp(24), 0);

        // logo "Vybe" in alto
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.vybe_logo);
        logo.setAdjustViewBounds(true);
        logo.setContentDescription("Vybe");
        top.addView(logo, new LinearLayout.LayoutParams(-2, dp(44)));

        TextView app = text("Chiamata Vybe", 16, 0xCCFFFFFF, false);
        app.setLetterSpacing(0.04f);
        app.setPadding(0, dp(10), 0, 0);
        top.addView(app);

        // foto con l'anello viola/fucsia di Vybe (o l'iniziale del nome finché la foto non arriva)
        FrameLayout ring = new FrameLayout(this);
        LinearLayout.LayoutParams ringLp = new LinearLayout.LayoutParams(dp(148), dp(148));
        ringLp.topMargin = dp(44);
        ring.setLayoutParams(ringLp);
        GradientDrawable ringBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFFA855F7, 0xFFD946EF});
        ringBg.setShape(GradientDrawable.OVAL);
        ring.setBackground(ringBg);
        ring.setPadding(dp(4), dp(4), dp(4), dp(4));
        FrameLayout avWrap = new FrameLayout(this);
        GradientDrawable avBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF2A1250, 0xFF1A0B2E});
        avBg.setShape(GradientDrawable.OVAL);
        avBg.setStroke(dp(3), 0xFF050308);
        avWrap.setBackground(avBg);
        TextView initial = text(nome.substring(0, 1).toUpperCase(), 56, Color.WHITE, true);
        initial.setGravity(Gravity.CENTER);
        avWrap.addView(initial, new FrameLayout.LayoutParams(-1, -1));
        final ImageView av = new ImageView(this);
        av.setScaleType(ImageView.ScaleType.CENTER_CROP);
        avWrap.addView(av, new FrameLayout.LayoutParams(-1, -1));
        ring.addView(avWrap, new FrameLayout.LayoutParams(-1, -1));
        top.addView(ring);

        TextView who = text(nome, 32, Color.WHITE, true);
        who.setPadding(0, dp(22), 0, 0);
        top.addView(who);

        if (video) {
            TextView kind = text("Videochiamata", 15, 0xFFE9B8FF, false);
            kind.setPadding(0, dp(6), 0, 0);
            top.addView(kind);
        }

        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(24), 0, dp(24), dp(72));
        row.addView(button(R.drawable.ic_stat_vybe_call, 135f, "Rifiuta", 0xFFEF4444, v -> CallNotifier.act(this, "rej", cid)));
        View gap = new View(this);
        row.addView(gap, new LinearLayout.LayoutParams(dp(96), 1));
        row.addView(button(video ? R.drawable.ic_call_video : R.drawable.ic_stat_vybe_call, 0f, "Rispondi", 0xFF22C55E, v -> CallNotifier.act(this, "ans", cid)));
        root.addView(row, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        setContentView(root);

        if (foto != null && foto.startsWith("https://")) {
            new Thread(() -> {
                Bitmap b = CallNotifier.loadPhoto(foto);
                if (b == null) return;
                Bitmap c = CallNotifier.circle(b);
                runOnUiThread(() -> av.setImageBitmap(c));
            }).start();
        }
    }

    /** sfondo di Vybe: dal viola scuro al nero (#1a0b2e → #050308) con due riflessi #a855f7 e #d946ef */
    private Drawable background() {
        int w = getResources().getDisplayMetrics().widthPixels;
        GradientDrawable base = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF1A0B2E, 0xFF050308});
        GradientDrawable glow1 = new GradientDrawable();
        glow1.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glow1.setColors(new int[]{0x66A855F7, 0x00A855F7});
        glow1.setGradientCenter(0.15f, 0.18f);
        glow1.setGradientRadius(w * 0.85f);
        GradientDrawable glow2 = new GradientDrawable();
        glow2.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glow2.setColors(new int[]{0x4DD946EF, 0x00D946EF});
        glow2.setGradientCenter(0.92f, 0.62f);
        glow2.setGradientRadius(w * 0.75f);
        return new LayerDrawable(new Drawable[]{base, glow1, glow2});
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /** pulsante tondo con icona bianca (cornetta, cornetta girata per Rifiuta, videocamera) e scritta sotto */
    private LinearLayout button(int icon, float rotation, String label, int color, View.OnClickListener click) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView circle = new ImageView(this);
        circle.setImageResource(icon);
        circle.setRotation(rotation);
        circle.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        circle.setPadding(dp(22), dp(22), dp(22), dp(22));
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        circle.setBackground(d);
        circle.setContentDescription(label);
        circle.setOnClickListener(click);
        col.addView(circle, new LinearLayout.LayoutParams(dp(76), dp(76)));
        TextView l = text(label, 15, Color.WHITE, false);
        l.setPadding(0, dp(10), 0, 0);
        col.addView(l);
        return col;
    }
}
