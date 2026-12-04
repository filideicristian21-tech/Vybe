package it.vybe.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.Person;
import androidx.core.graphics.drawable.IconCompat;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

/**
 * Chiamata in arrivo come WhatsApp: notifica a schermo intero (categoria CALL) che suona
 * finché non rispondi, con i pulsanti Rispondi e Rifiuta. Funziona anche con l'app chiusa
 * e il telefono bloccato (si accende lo schermo e compare IncomingCallActivity).
 */
public final class CallNotifier {
    static final String CHANNEL = "vybe_calls";
    static final int NOTIF_ID = 7701;
    /** se nessuno chiude la chiamata, smetto di suonare dopo 50 secondi */
    static final long RING_MS = 50_000;

    static volatile String currentCid;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Runnable timeout;

    private CallNotifier() {}

    /** il cid di Vybe è di 20 caratteri esadecimali: tengo solo quelli */
    static String clean(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (char ch : s.toLowerCase().toCharArray()) {
            if ((ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f')) b.append(ch);
            if (b.length() >= 32) break;
        }
        return b.toString();
    }

    static String name(String s) {
        if (s == null || s.trim().isEmpty()) return "Vybe";
        s = s.trim();
        return s.length() > 60 ? s.substring(0, 60) : s;
    }

    static boolean isTrue(String s) {
        return "1".equals(s) || "true".equalsIgnoreCase(s);
    }

    static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null || nm.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Chiamate", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("Chiamate e videochiamate in arrivo su Vybe");
        AudioAttributes aa = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), aa);
        ch.enableVibration(true);
        ch.setVibrationPattern(new long[]{0, 1000, 800, 1000, 800});
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
    }

    /** chiamata dal servizio di Firebase, su un thread in background (posso scaricare la foto) */
    static void showIncoming(Context ctx, Map<String, String> d) {
        final Context c = ctx.getApplicationContext();
        final String cid = clean(d.get("cid"));
        if (cid.isEmpty()) return;
        final String nome = name(d.get("nome"));
        final boolean video = isTrue(d.get("v"));
        final String foto = d.get("foto");
        Bitmap photo = loadPhoto(foto);

        ensureChannel(c);
        currentCid = cid;

        PendingIntent full = screen(c, cid, nome, video, foto, null, 1);
        PendingIntent ans = screen(c, cid, nome, video, foto, "ans", 2);
        PendingIntent rej = screen(c, cid, nome, video, foto, "rej", 3);

        Person.Builder pb = new Person.Builder().setName(nome).setImportant(true);
        if (photo != null) pb.setIcon(IconCompat.createWithBitmap(circle(photo)));
        Person caller = pb.build();

        NotificationCompat.Builder b = new NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_vybe_call)
                .setContentTitle(nome)
                .setContentText(video ? "Videochiamata Vybe in arrivo" : "Chiamata Vybe in arrivo")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(false)
                .setFullScreenIntent(full, true)
                .setContentIntent(full)
                .setTimeoutAfter(RING_MS)
                .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
                .setVibrate(new long[]{0, 1000, 800, 1000, 800})
                .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, rej, ans).setIsVideo(video));
        if (photo != null) b.setLargeIcon(photo);
        Notification n = b.build();
        n.flags |= Notification.FLAG_INSISTENT; // suona finché non rispondi o rifiuti

        try {
            NotificationManagerCompat.from(c).notify(NOTIF_ID, n);
        } catch (SecurityException e) {
            // notifiche non consentite su questo telefono (Android 13+): non posso mostrare la chiamata
            return;
        }
        main.post(() -> {
            if (timeout != null) main.removeCallbacks(timeout);
            timeout = () -> end(c, cid);
            main.postDelayed(timeout, RING_MS);
        });
    }

    /** la chiamata è finita, nessuno ha risposto, oppure ho toccato Rispondi/Rifiuta: smetto di suonare */
    static void end(Context ctx, String cidRaw) {
        final Context c = ctx.getApplicationContext();
        final String cid = clean(cidRaw);
        String cur = currentCid;
        if (!cid.isEmpty() && cur != null && !cid.equals(cur)) return; // è una chiamata vecchia
        currentCid = null;
        NotificationManagerCompat.from(c).cancel(NOTIF_ID);
        main.post(() -> {
            if (timeout != null) { main.removeCallbacks(timeout); timeout = null; }
            IncomingCallActivity.closeAll();
        });
    }

    /** Rispondi / Rifiuta: chiudo la chiamata a schermo intero e lo passo alla web app */
    static void act(Context from, String act, String cidRaw) {
        String cid = clean(cidRaw);
        end(from, cid);
        if (cid.isEmpty()) return;
        MainActivity m = MainActivity.current.get();
        if ("rej".equals(act) && m != null && !m.isFinishing()) {
            // Vybe è aperta in background: rifiuto senza portarla davanti
            m.deliverCall("rej", cid, false);
            return;
        }
        Intent i = new Intent(from, MainActivity.class)
                .putExtra(MainActivity.EXTRA_ACT, act)
                .putExtra(MainActivity.EXTRA_CID, cid)
                .putExtra(MainActivity.EXTRA_BACK, "rej".equals(act))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        from.startActivity(i);
    }

    private static PendingIntent screen(Context c, String cid, String nome, boolean video, String foto, String act, int req) {
        Intent i = new Intent(c, IncomingCallActivity.class)
                .putExtra("cid", cid)
                .putExtra("nome", nome)
                .putExtra("v", video)
                .putExtra("foto", foto)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_USER_ACTION);
        if (act != null) i.putExtra("act", act);
        return PendingIntent.getActivity(c, req, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** foto di chi chiama (solo https, max 4 secondi, max 2 MB) */
    static Bitmap loadPhoto(String url) {
        if (url == null || !url.startsWith("https://")) return null;
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(3000);
            con.setReadTimeout(4000);
            con.setInstanceFollowRedirects(true);
            if (con.getResponseCode() != 200 || con.getContentLength() > 2_000_000) return null;
            try (InputStream in = con.getInputStream()) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = 2;
                Bitmap b = BitmapFactory.decodeStream(in, null, o);
                if (b == null) return null;
                int s = Math.min(b.getWidth(), b.getHeight());
                if (s > 256) {
                    float k = 256f / s;
                    b = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * k), Math.round(b.getHeight() * k), true);
                }
                return b;
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    static Bitmap circle(Bitmap src) {
        int s = Math.min(src.getWidth(), src.getHeight());
        Bitmap out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        cv.drawCircle(s / 2f, s / 2f, s / 2f, p);
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
        int x = (src.getWidth() - s) / 2, y = (src.getHeight() - s) / 2;
        cv.drawBitmap(src, new Rect(x, y, x + s, y + s), new Rect(0, 0, s, s), p);
        return out;
    }
}
