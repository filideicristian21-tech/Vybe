# Chiamate in arrivo come WhatsApp (app iPhone e Android)

Con l'app chiusa e il telefono bloccato, quando qualcuno ti chiama su Vybe:

- **iPhone:** compare la schermata di chiamata di sistema (CallKit), con il nome di chi chiama e "Video" se è una videochiamata.
- **Android:** si accende lo schermo e compare la chiamata a schermo intero, con la foto, il nome e i pulsanti **Rispondi** e **Rifiuta**. Il telefono suona finché non rispondi.

Quando tocchi **Rispondi** o **Rifiuta**, l'app passa la scelta a Vybe, che trova la chiamata, risponde o la rifiuta e fa partire l'audio.

Dove sta il codice:

| Parte | File |
|---|---|
| iPhone | `app/ios/App/App/VybeCalls.swift` (PushKit + CallKit) |
| Android | `app/android/app/src/main/java/it/vybe/app/` (`CallNotifier`, `IncomingCallActivity`, `VybeMessagingService`, `MainActivity`) |
| Web app | blocco "APP NATIVA" in `index.html`: manda al server il token VoIP dell'iPhone e quello Firebase di Android |
| Server | `server/api/_voip.js`. Va collegato a `api/call.js` e `api/_apns.js`: le istruzioni sono in `server/INTEGRA-CHIAMATE.md` |

---

## 1. iPhone: cosa serve

Non serve niente di nuovo da Apple. La push VoIP usa la **stessa chiave APNs** delle notifiche, cioè le 4 variabili già su Vercel: `APNS_KEY`, `APNS_KEY_ID`, `APNS_TEAM_ID`, `APNS_BUNDLE_ID`.

- Nel progetto è già attivo "Voice over IP" tra le modalità in background (Info.plist). Codemagic lo firma come le altre volte.
- Se Apple chiede perché l'app usa VoIP, scrivi nelle note per la revisione: *"Vybe ha chiamate e videochiamate tra utenti. Usiamo PushKit e CallKit per mostrare le chiamate in arrivo."*

**Aspetto:** la schermata di CallKit mostra il logo di Vybe sul pulsante dell'app e il nome "Vybe", e suona la suoneria di Vybe.
- Logo: `app/ios/App/App/Assets.xcassets/CallKitIcon.imageset`, bianco su trasparente, 40×40 pt.
- Suoneria: `app/ios/App/App/vybe_ring.caf`. Per cambiarla, sostituisci il file con un altro `.caf` con lo stesso nome, al massimo 30 secondi.

**Da sapere:**

- **Foto:** sulla schermata di CallKit Apple non permette di mostrare la foto di chi chiama. Succede lo stesso con WhatsApp, che mostra solo il nome.
- **Rispondere con il telefono bloccato:**
  - videochiamata: iOS chiede Face ID e apre Vybe da solo;
  - chiamata vocale: tocca il pulsante **Vybe** nella schermata di chiamata.
  L'audio parte appena Vybe è aperta, perché la chiamata è gestita dalla web app.
- **App già aperta:** suona la schermata di chiamata di Vybe, non quella di CallKit.

## 2. Android: Firebase (una volta sola, circa 10 minuti)

Su Android le notifiche con l'app chiusa passano da Firebase (gratuito).

1. Vai su **console.firebase.google.com** → **Aggiungi progetto** → nome `Vybe` (Google Analytics non serve).
2. Nel progetto: **Aggiungi app** → **Android** → nome pacchetto **`it.vybe.app`** → Registra.
3. Scarica il file **`google-services.json`**.
4. **Per Codemagic** (compila l'app):
   1. Codemagic → **Team settings → Global variables and secrets**.
   2. Crea un gruppo chiamato **`firebase`**.
   3. Dentro il gruppo aggiungi la variabile **`GOOGLE_SERVICES_JSON`**: il valore è il contenuto del file codificato in base64. Per ottenerlo, sul Mac apri il Terminale e scrivi `base64 -i google-services.json`; su Windows usa un sito "file to base64". Spunta **Secure**.
5. **Per il server** (manda le chiamate):
   1. Firebase → ⚙️ **Impostazioni progetto** → **Account di servizio** → **Genera nuova chiave privata**: si scarica un file `.json`. ⚠️ È un segreto: non incollarlo in chat né su GitHub.
   2. Vai su **vercel.com** → progetto **vybe** → **Settings** → **Environment Variables**.
   3. Aggiungi **`FCM_SA`**: il valore è tutto il testo di quel file (ambiente Production).
   4. Fai un nuovo deploy, così il server legge la variabile.
6. Su Codemagic avvia il workflow **Vybe Android → APK di prova**. Ti dà un file `.apk` da installare sul telefono Android per provare.

**Aspetto su Android:** la schermata di chiamata ha lo stile di Vybe:
- sfondo dal viola scuro al nero (`#1a0b2e` → `#050308`) con riflessi `#a855f7` e `#d946ef`;
- logo "Vybe" in alto e la scritta "Chiamata Vybe";
- foto con l'anello viola/fucsia;
- pulsanti Rifiuta (rosso) e Rispondi (verde).

**Da sapere su Android:**

- Al primo avvio, Vybe deve poter mandare notifiche: in Vybe vai in Impostazioni → Notifiche → Attiva. Su Android 13 e più recenti è il telefono a chiedere il permesso.
- Su Android 14 e più recenti il permesso "notifiche a schermo intero" di solito è già attivo per le app che fanno chiamate. Se una chiamata arriva solo come banner in alto, vai su Impostazioni del telefono → App → Vybe → **Notifiche a schermo intero** → attiva.
- Sul Play Store, nel modulo delle autorizzazioni, dichiara l'uso di **USE_FULL_SCREEN_INTENT** per "chiamate in arrivo".

## 3. Come provarla

1. Installa l'app sui due telefoni (TestFlight sull'iPhone, APK su Android) ed entra con due account diversi che si seguono a vicenda.
2. Su ognuno attiva le notifiche da Vybe (Impostazioni → Notifiche).
3. Chiudi del tutto Vybe sul telefono A e bloccalo.
4. Dal telefono B chiama A: su A deve comparire la chiamata a schermo intero.
5. Prova anche **Rifiuta**, la chiamata a cui non risponde nessuno (dopo circa 50 secondi deve sparire da sola) e B che riattacca prima che A risponda (su A deve smettere di suonare).
