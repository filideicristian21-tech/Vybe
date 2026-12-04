# Server: chiamate in arrivo nell'app nativa

Il server di Vybe (cartella `api/` su Vercel) non è in questo repository. Il nuovo modulo
**`server/api/_voip.js`** va copiato in `api/_voip.js` accanto agli altri file, e poi collegato
con le poche righe qui sotto. Il deploy va fatto come sempre.

`_voip.js` fa tutto da solo:
- salva i token per utente: VoIP dell'iPhone in `pv:<uid>`, Firebase di Android in `pa:<uid>`;
- manda la push VoIP di Apple (`apns-push-type: voip`, topic `<APNS_BUNDLE_ID>.voip`) con `{ cid, from, nome, v }`;
- manda a Android un messaggio Firebase "data" ad alta priorità;
- cancella i token che Apple o Google dicono non validi.

Variabili su Vercel:
- **iPhone:** le 4 `APNS_*` che ci sono già;
- **Android:** in più `FCM_SA`, cioè il JSON del service account di Firebase (vedi `app/GUIDA-CHIAMATE.md`).

Se una variabile manca, quella parte viene saltata senza errori.

## 1. `api/_apns.js`: registrare i token

In cima:

```js
import { nativeSubOp } from './_voip.js';
```

Subito dopo aver trovato l'utente (`const me = await who(b.sid); if (!me) return …`) e
**prima** delle operazioni esistenti (`sub`, `unsub`, `state`, …):

```js
const nat = await nativeSubOp(me, b);
if (nat) return res.status(nat.status).json(nat.body);
```

`nativeSubOp` gestisce:
- `op: 'voip'`: il token VoIP dell'iPhone;
- `op: 'fcm'`: il token Firebase di Android;
- `state` e `unsub` quando il token è di Firebase.

Per tutto il resto restituisce `null` e `_apns.js` continua come prima.

## 2. `api/call.js`: squillo e fine chiamata

In cima:

```js
import { nativeRing, nativeEnd, nativeAnswered } from './_voip.js';
```

**Operazione `'ring'`**: subito dopo la notifica normale a chi riceve la chiamata, e **prima** di rispondere
alla richiesta (su Vercel, una volta mandata la risposta la funzione viene fermata):

```js
await nativeRing(destinatari, {
  cid,                 // id della chiamata (20 caratteri esadecimali)
  from: me,            // uid di chi chiama
  nome: nomeDiChiChiama,
  v: !!video,          // true se è una videochiamata
  foto: urlFotoHttps   // facoltativa: URL https della foto profilo (la mostra Android)
});
```

`destinatari` è l'elenco degli uid a cui si manda già la notifica normale.
In una chiamata di gruppo sono tutti i partecipanti tranne chi chiama.

**Operazione `'end'`** (chiamata finita, rifiutata, annullata, oppure nessuno ha risposto), sempre prima di rispondere:

```js
await nativeEnd(cid);
```

Manda la push di chiusura solo a chi era stato fatto squillare con `nativeRing`, e una volta sola.

**Consigliato.** Quando qualcuno risponde, nell'operazione con cui la web app accetta la chiamata:

```js
await nativeAnswered(cid, me);
```

Così chi ha già risposto non riceve la push di "fine". Su iPhone farebbe comparire per un attimo
un'altra schermata di chiamata, perché Apple obbliga a mostrare una chiamata per ogni push VoIP.

## Cosa manda ai telefoni

| | iPhone (push VoIP) | Android (Firebase, solo `data`) |
|---|---|---|
| Squillo | `{ aps: {}, cid, from, nome, v }` | `{ type: 'call', cid, from, nome, v, foto }` |
| Fine | `{ aps: {}, cid, end: 1 }` | `{ type: 'call_end', cid }` |

Le push scadono dopo 30 secondi: se il telefono era spento, non squilla in ritardo.

## Non ancora fatto

Su Android le **notifiche normali** (messaggi, mi piace, follower) non arrivano ancora,
perché `pushTo()` in `_redis.js` le manda solo via web push e APNs. Per farle arrivare,
`pushTo()` deve mandarle anche ai token in `pa:<uid>`, con `fcmSend()` di `_voip.js`.
