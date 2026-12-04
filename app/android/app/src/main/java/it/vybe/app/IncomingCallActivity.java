package it.vybe.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
 * La schermata di chiamata in arrivo sopra il blocco schermo: foto, nome, "Chiamata/Videochiamata Vybe",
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
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF2A0E4A, 0xFF0B0A10, 0xFF0B0A10});
        root.setBackground(bg);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setGravity(Gravity.CENTER_HORIZONTAL);
        top.setPadding(dp(24), dp(96), dp(24), 0);

        TextView app = text(video ? "Videochiamata Vybe" : "Chiamata Vybe", 15, 0xB3FFFFFF, false);
        top.addView(app);

        // foto (o iniziale del nome finché la foto non arriva)
        FrameLayout avWrap = new FrameLayout(this);
        LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(132), dp(132));
        avLp.topMargin = dp(36);
        avWrap.setLayoutParams(avLp);
        GradientDrawable avBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF7C3AED, 0xFFEC4899, 0xFFF97316});
        avBg.setShape(GradientDrawable.OVAL);
        avWrap.setBackground(avBg);
        TextView initial = text(nome.substring(0, 1).toUpperCase(), 52, Color.WHITE, true);
        initial.setGravity(Gravity.CENTER);
        avWrap.addView(initial, new FrameLayout.LayoutParams(-1, -1));
        final ImageView av = new ImageView(this);
        av.setScaleType(ImageView.ScaleType.CENTER_CROP);
        avWrap.addView(av, new FrameLayout.LayoutParams(-1, -1));
        top.addView(avWrap);

        TextView who = text(nome, 32, Color.WHITE, true);
        who.setPadding(0, dp(22), 0, 0);
        who.setGravity(Gravity.CENTER);
        top.addView(who);

        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(24), 0, dp(24), dp(72));
        row.addView(button("✕", "Rifiuta", 0xFFEF4444, v -> CallNotifier.act(this, "rej", cid)));
        View gap = new View(this);
        row.addView(gap, new LinearLayout.LayoutParams(dp(96), 1));
        row.addView(button(video ? "🎥" : "✆", "Rispondi", 0xFF22C55E, v -> CallNotifier.act(this, "ans", cid)));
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

    private LinearLayout button(String icon, String label, int color, View.OnClickListener click) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView circle = text(icon, 30, Color.WHITE, true);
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
