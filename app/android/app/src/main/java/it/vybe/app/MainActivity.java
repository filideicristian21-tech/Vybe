package it.vybe.app;

import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.webkit.WebView;

import com.getcapacitor.BridgeActivity;

import java.lang.ref.WeakReference;

/**
 * La schermata di Vybe (la web app dentro Capacitor).
 * Riceve "Rispondi" / "Rifiuta" dalla chiamata a schermo intero e li passa alla web app
 * con window.vybeCallAction('ans'|'rej', cid): è lei che trova la chiamata e fa partire l'audio.
 */
public class MainActivity extends BridgeActivity {
    static final String EXTRA_ACT = "vybe_call_act";
    static final String EXTRA_CID = "vybe_call_cid";
    /** dopo un "Rifiuta" con Vybe chiusa: la apro solo il tempo di rifiutare e la rimetto in background */
    static final String EXTRA_BACK = "vybe_call_back";

    static WeakReference<MainActivity> current = new WeakReference<>(null);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String pAct, pCid;
    private boolean pBack;
    private int tries;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        current = new WeakReference<>(this);
        handleCallIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleCallIntent(intent);
    }

    @Override
    public void onStop() {
        super.onStop();
        // finita la chiamata, Vybe torna a non comparire sopra il blocco schermo
        showOverLock(false);
    }

    @Override
    public void onDestroy() {
        if (current.get() == this) current = new WeakReference<>(null);
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void handleCallIntent(Intent i) {
        if (i == null) return;
        String act = i.getStringExtra(EXTRA_ACT), cid = i.getStringExtra(EXTRA_CID);
        boolean back = i.getBooleanExtra(EXTRA_BACK, false);
        i.removeExtra(EXTRA_ACT);
        i.removeExtra(EXTRA_CID);
        i.removeExtra(EXTRA_BACK);
        if (act == null || cid == null) return;
        // rispondendo col telefono bloccato, la chiamata si vede sopra il blocco schermo (come WhatsApp)
        if ("ans".equals(act)) showOverLock(true);
        deliverCall(act, cid, back);
    }

    /** provo per ~30 secondi: con l'app appena aperta la pagina ci mette un attimo a essere pronta */
    void deliverCall(String act, String cid, boolean back) {
        if (!"ans".equals(act) && !"rej".equals(act)) return;
        String c = CallNotifier.clean(cid);
        if (c.isEmpty()) return;
        pAct = act;
        pCid = c;
        pBack = back;
        tries = 0;
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (pAct == null) return;
            if (++tries > 60) { pAct = null; return; }
            WebView wv = getBridge() != null ? getBridge().getWebView() : null;
            if (wv == null) { handler.postDelayed(this, 500); return; }
            final String act = pAct, cid = pCid;
            final boolean back = pBack;
            String js = "(function(){if(typeof window.vybeCallAction==='function'&&document.readyState!=='loading'){"
                    + "window.vybeCallAction('" + act + "','" + cid + "');return 1}return 0})()";
            wv.evaluateJavascript(js, r -> {
                if (!act.equals(pAct) || !cid.equals(pCid)) return;
                if ("1".equals(r)) {
                    pAct = null;
                    if (back) handler.postDelayed(() -> moveTaskToBack(true), 1500);
                } else {
                    handler.postDelayed(this, 500);
                }
            });
        }
    };

    private void showOverLock(boolean on) {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(on);
            setTurnScreenOn(on);
        } else {
            int f = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON;
            if (on) getWindow().addFlags(f); else getWindow().clearFlags(f);
        }
    }
}
