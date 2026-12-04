package it.vybe.app;

import androidx.annotation.NonNull;

import com.capacitorjs.plugins.pushnotifications.PushNotificationsPlugin;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Map;

/**
 * Tutte le notifiche di Firebase passano da qui (anche con l'app chiusa):
 * - type=call      → chiamata in arrivo a schermo intero (CallNotifier)
 * - type=call_end  → la chiamata è finita o nessuno ha risposto: chiudo la schermata
 * - tutto il resto → al plugin di Capacitor, come prima (messaggi, mi piace, follower…)
 */
public class VybeMessagingService extends FirebaseMessagingService {
    @Override
    public void onMessageReceived(@NonNull RemoteMessage message) {
        Map<String, String> d = message.getData();
        String type = d.get("type");
        if ("call".equals(type)) {
            CallNotifier.showIncoming(this, d);
            return;
        }
        if ("call_end".equals(type)) {
            CallNotifier.end(this, d.get("cid"));
            return;
        }
        PushNotificationsPlugin.sendRemoteMessage(message);
    }

    @Override
    public void onNewToken(@NonNull String token) {
        super.onNewToken(token);
        PushNotificationsPlugin.onNewToken(token);
    }
}
