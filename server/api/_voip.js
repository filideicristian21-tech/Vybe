/* Chiamate in arrivo nell'app nativa di Vybe (come WhatsApp), anche con l'app chiusa e il telefono bloccato.

   iPhone  → push VoIP di Apple (apns-push-type: voip, topic <bundle id>.voip): l'app mostra subito CallKit.
             Stesse 4 variabili delle notifiche iPhone: APNS_KEY, APNS_KEY_ID, APNS_TEAM_ID, APNS_BUNDLE_ID.
   Android → messaggio "data" di Firebase (FCM) ad alta priorità: l'app mostra la chiamata a schermo intero.
             Serve 1 variabile su Vercel: FCM_SA = il file JSON del "service account" di Firebase
             (Firebase → Impostazioni progetto → Account di servizio → Genera nuova chiave privata).
   Se le variabili mancano, quella parte viene semplicemente saltata.

   Dove sono salvati i token (Redis):
     pv:<uid>  → token VoIP degli iPhone      { voip, env }
     pa:<uid>  → token Firebase degli Android { fcm }
     vr:<cid>  → a chi ho fatto squillare l'app nativa per quella chiamata (per mandare poi la "fine") */
import http2 from 'node:http2';
import { createHash, createPrivateKey, sign } from 'node:crypto';
import { R } from './_redis.js';

const HOST = { prod: 'https://api.push.apple.com', dev: 'https://api.sandbox.push.apple.com' };
const HEX = /^[0-9a-f]{64,200}$/i;
const FCMTOK = /^[A-Za-z0-9_:\-]{100,400}$/;
const CID = /^[0-9a-f]{20}$/;
const field = (p, t) => p + createHash('sha256').update(String(t)).digest('hex').slice(0, 32);
const b64u = b => Buffer.from(b).toString('base64').replace(/=+$/, '').replace(/\+/g, '-').replace(/\//g, '_');

export const voipOn = () => !!(process.env.APNS_KEY && process.env.APNS_KEY_ID && process.env.APNS_TEAM_ID && process.env.APNS_BUNDLE_ID);
export const fcmOn = () => !!process.env.FCM_SA;

/* HGETALL può tornare [campo, valore, campo, valore…] oppure { campo: valore } */
function rows(v) {
  if (!v) return [];
  if (Array.isArray(v)) { const o = []; for (let i = 0; i + 1 < v.length; i += 2) o.push([v[i], v[i + 1]]); return o }
  if (typeof v === 'object') return Object.entries(v);
  return [];
}
const parse = s => { try { return JSON.parse(s) } catch (e) { return null } };

/* ---------------- registrazione dei token (da _apns.js, route /api/more?m=apns) ----------------
   Torna { status, body } se l'operazione è mia, altrimenti null (e _apns.js prosegue come prima).
   - op 'voip'           token VoIP dell'iPhone (esadecimale)
   - op 'fcm'            token Firebase di Android (+ prefs come per 'sub')
   - op 'state' / 'unsub' con un token Firebase (non esadecimale) */
export async function nativeSubOp(me, b) {
  const tok = typeof b.token === 'string' ? b.token.trim() : '';
  if (b.op === 'voip') {
    if (!HEX.test(tok)) return { status: 400, body: { error: 'bad' } };
    const t = tok.toLowerCase(), env = b.env === 'dev' ? 'dev' : 'prod';
    await R([['HSET', 'pv:' + me, field('v_', t), JSON.stringify({ voip: t, env, at: Date.now() })]]);
    return { status: 200, body: { ok: true } };
  }
  const isFcm = FCMTOK.test(tok) && !HEX.test(tok);
  if (b.op === 'fcm') {
    if (!isFcm) return { status: 400, body: { error: 'bad' } };
    const cmds = [['HSET', 'pa:' + me, field('f_', tok), JSON.stringify({ fcm: tok, at: Date.now() })]];
    const p = b.prefs, pc = ['HSET', 'pp:' + me];
    for (const k of ['msg', 'like', 'fol', 'story']) if (p && p[k] !== undefined) pc.push(k, p[k] ? '1' : '0');
    if (pc.length > 2) cmds.push(pc);
    await R(cmds);
    return { status: 200, body: { ok: true } };
  }
  if (isFcm && b.op === 'state') {
    const [v, pp] = await R([['HGET', 'pa:' + me, field('f_', tok)], ['HGETALL', 'pp:' + me]]);
    const prefs = {}; for (const [k, x] of rows(pp)) prefs[k] = x !== '0';
    return { status: 200, body: { sub: !!v, prefs } };
  }
  if (isFcm && b.op === 'unsub') {
    await R([['HDEL', 'pa:' + me, field('f_', tok)]]);
    return { status: 200, body: { ok: true } };
  }
  return null;
}

/* ---------------- squillo / fine chiamata ---------------- */

/* op 'ring' di call.js: fa squillare l'app nativa di chi riceve la chiamata.
   uids: chi deve ricevere la chiamata · from: uid di chi chiama · nome: nome di chi chiama
   v: true se è una videochiamata · foto: (facoltativa) URL https della foto di chi chiama, la mostra Android */
export async function nativeRing(uids, { cid, from, nome, v, foto } = {}) {
  if (!CID.test(String(cid || '')) || (!voipOn() && !fcmOn())) return;
  const list = [...new Set((uids || []).filter(u => typeof u === 'string' && u))].slice(0, 32);
  if (!list.length) return;
  await R([['SET', 'vr:' + cid, JSON.stringify(list), 'EX', 300]]);
  const call = { cid, from: String(from || ''), nome: String(nome || 'Vybe').slice(0, 60), v: v ? 1 : 0 };
  const pic = typeof foto === 'string' && /^https:\/\//.test(foto) && foto.length < 1500 ? foto : '';
  await Promise.allSettled(list.map(u => sendTo(u, call, { type: 'call', ...call, v: String(call.v), foto: pic })));
}

/* op 'end' di call.js (chiamata finita, rifiutata, annullata o nessuno ha risposto):
   chiude la schermata di CallKit / la chiamata a schermo intero su chi stava ancora squillando. */
export async function nativeEnd(cid) {
  if (!CID.test(String(cid || ''))) return;
  const [s] = await R([['GET', 'vr:' + cid]]);
  const list = parse(s);
  if (!Array.isArray(list) || !list.length) return;
  await R([['DEL', 'vr:' + cid]]);
  await Promise.allSettled(list.map(u => sendTo(u, { cid, end: 1 }, { type: 'call_end', cid })));
}

/* (consigliato) quando qualcuno risponde dalla web app: a lui non serve più la push di "fine",
   che su iPhone farebbe comparire per un attimo un'altra schermata di chiamata */
export async function nativeAnswered(cid, uid) {
  if (!CID.test(String(cid || '')) || !uid) return;
  const [s] = await R([['GET', 'vr:' + cid]]);
  const list = parse(s);
  if (!Array.isArray(list)) return;
  const rest = list.filter(u => u !== uid);
  await R([rest.length ? ['SET', 'vr:' + cid, JSON.stringify(rest), 'EX', 300] : ['DEL', 'vr:' + cid]]);
}

async function sendTo(uid, voipPayload, fcmData) {
  const [pv, pa] = await R([['HGETALL', 'pv:' + uid], ['HGETALL', 'pa:' + uid]]);
  const jobs = [];
  if (voipOn()) for (const [f, j] of rows(pv)) {
    const o = parse(j); if (!o || !o.voip) continue;
    jobs.push(apnsVoip(o.voip, o.env, voipPayload).then(r => r.gone ? R([['HDEL', 'pv:' + uid, f]]) : null));
  }
  if (fcmOn()) for (const [f, j] of rows(pa)) {
    const o = parse(j); if (!o || !o.fcm) continue;
    jobs.push(fcmSend(o.fcm, fcmData).then(r => r.gone ? R([['HDEL', 'pa:' + uid, f]]) : null));
  }
  await Promise.allSettled(jobs);
}

/* ---------------- Apple: push VoIP ---------------- */
let JWT = null;
function apnsJwt() {
  const now = Math.floor(Date.now() / 1000);
  if (JWT && now - JWT.t < 3000) return JWT.v;
  const pem = String(process.env.APNS_KEY).replace(/\\n/g, '\n').trim();
  const h = b64u(JSON.stringify({ alg: 'ES256', kid: process.env.APNS_KEY_ID }));
  const p = b64u(JSON.stringify({ iss: process.env.APNS_TEAM_ID, iat: now }));
  const s = sign('sha256', Buffer.from(h + '.' + p), { key: createPrivateKey(pem), dsaEncoding: 'ieee-p1363' });
  JWT = { t: now, v: h + '.' + p + '.' + b64u(s) };
  return JWT.v;
}

function apnsVoip(tok, env, payload) {
  return new Promise(done => {
    let c = null, over = false;
    const fin = r => { if (over) return; over = true; clearTimeout(timer); try { c && c.close() } catch (e) { } done(r) };
    const timer = setTimeout(() => fin({ ok: false }), 8000);
    try {
      c = http2.connect(HOST[env === 'dev' ? 'dev' : 'prod']);
      c.on('error', () => fin({ ok: false }));
      const req = c.request({
        ':method': 'POST', ':path': '/3/device/' + tok,
        authorization: 'bearer ' + apnsJwt(),
        'apns-push-type': 'voip',
        'apns-topic': process.env.APNS_BUNDLE_ID + '.voip',
        'apns-priority': '10',
        // se il telefono è spento per più di 30 secondi non ha senso farlo squillare dopo
        'apns-expiration': String(Math.floor(Date.now() / 1000) + 30),
        'content-type': 'application/json'
      });
      let status = 0, data = '';
      req.on('response', h => { status = h[':status'] });
      req.setEncoding('utf8');
      req.on('data', d => { data += d });
      req.on('end', () => {
        const reason = (parse(data) || {}).reason || '';
        fin({ ok: status === 200, gone: status === 410 || /BadDeviceToken|Unregistered|DeviceTokenNotForTopic/.test(reason) });
      });
      req.on('error', () => fin({ ok: false }));
      req.end(JSON.stringify({ aps: {}, ...payload }));
    } catch (e) { fin({ ok: false }) }
  });
}

/* ---------------- Google: Firebase Cloud Messaging (API v1) ---------------- */
let GTOK = null;
function serviceAccount() {
  const raw = process.env.FCM_SA || '';
  return parse(raw) || parse(Buffer.from(raw, 'base64').toString('utf8'));
}
async function googleToken(sa) {
  if (GTOK && Date.now() < GTOK.exp) return GTOK.v;
  const now = Math.floor(Date.now() / 1000);
  const h = b64u(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
  const p = b64u(JSON.stringify({ iss: sa.client_email, scope: 'https://www.googleapis.com/auth/firebase.messaging', aud: 'https://oauth2.googleapis.com/token', iat: now, exp: now + 3600 }));
  const s = sign('sha256', Buffer.from(h + '.' + p), createPrivateKey(String(sa.private_key).replace(/\\n/g, '\n')));
  const r = await fetch('https://oauth2.googleapis.com/token', {
    method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion: h + '.' + p + '.' + b64u(s) }),
    signal: AbortSignal.timeout(8000)
  });
  if (!r.ok) return null;
  const j = await r.json();
  GTOK = { v: j.access_token, exp: Date.now() + Math.max(60, (j.expires_in || 3600) - 300) * 1000 };
  return GTOK.v;
}
export async function fcmSend(tok, data) {
  try {
    const sa = serviceAccount(); if (!sa || !sa.project_id) return { ok: false };
    const at = await googleToken(sa); if (!at) return { ok: false };
    const d = {}; for (const k in data) if (data[k] !== undefined && data[k] !== null && data[k] !== '') d[k] = String(data[k]);
    const r = await fetch('https://fcm.googleapis.com/v1/projects/' + encodeURIComponent(sa.project_id) + '/messages:send', {
      method: 'POST', headers: { authorization: 'Bearer ' + at, 'content-type': 'application/json' },
      // solo "data" + priorità alta: così arriva all'app anche chiusa e decide lei come mostrarla
      body: JSON.stringify({ message: { token: tok, data: d, android: { priority: 'HIGH', ttl: '30s' } } }),
      signal: AbortSignal.timeout(8000)
    });
    if (r.ok) return { ok: true };
    const t = await r.text().catch(() => '');
    return { ok: false, gone: r.status === 404 || /UNREGISTERED|registration-token-not-registered/i.test(t) };
  } catch (e) { return { ok: false } }
}
