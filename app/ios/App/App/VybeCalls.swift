import UIKit
import PushKit
import CallKit
import AVFoundation
import WebKit
import Capacitor

/*
 Chiamate in arrivo come WhatsApp, anche con l'app chiusa e il telefono bloccato.

 1. All'avvio mi registro alle notifiche VoIP di Apple (PushKit) e passo il token alla web app
    (window.vybeVoipToken + evento 'vybevoip'): è lei che lo manda al server col mio account.
 2. Quando il server manda una push VoIP { cid, from, nome, v } mostro SUBITO la chiamata di CallKit
    (nome di chi chiama, "Video" se è una videochiamata). Se arriva { cid, end: 1 } la chiudo.
 3. Rispondi / Rifiuta: lo passo alla web app con window.vybeCallAction('ans'|'rej', cid),
    che trova la chiamata, risponde o la rifiuta e fa partire l'audio.
    Quando la web app ha risposto, chiudo la chiamata di CallKit: da lì in poi audio e video
    li gestisce la web app (WebRTC), come quando rispondi da dentro Vybe.

 Regola di Apple: per OGNI push VoIP bisogna mostrare una chiamata con CallKit, altrimenti iOS
 chiude l'app e smette di mandare le push VoIP. Per questo anche la push di "fine chiamata"
 passa da reportNewIncomingCall (con lo stesso UUID: se la chiamata c'è già, iOS la lascia com'è).
*/
final class VybeCalls: NSObject, PKPushRegistryDelegate, CXProviderDelegate {
    static let shared = VybeCalls()
    static let tokenKey = "vybe_voip_token"

    private var registry: PKPushRegistry?
    private let provider: CXProvider
    /// chiamate che CallKit sta mostrando: UUID -> cid di Vybe
    private var calls: [UUID: String] = [:]
    /// se nessuno risponde, dopo un po' chiudo io la schermata (nel caso la push di fine non arrivi)
    private var timeouts: [UUID: DispatchWorkItem] = [:]
    /// Rispondi/Rifiuta da passare alla web app appena è pronta
    private var pending: (act: String, cid: String, uuid: UUID?)?
    private var deliverTimer: Timer?
    private var injectedToken: String?
    weak var bridgeVC: CAPBridgeViewController?

    private override init() {
        // nome sul pulsante dell'app nella schermata di chiamata ("Vybe Audio", "Vybe Video")
        let cfg = CXProviderConfiguration(localizedName: "Vybe")
        // logo di Vybe: PNG bianco su trasparente 40x40 pt (Assets.xcassets/CallKitIcon)
        if let icon = UIImage(named: "CallKitIcon") {
            cfg.iconTemplateImageData = icon.pngData()
        }
        // suoneria di Vybe (vybe_ring.caf nel bundle dell'app): CallKit la ripete finché non rispondi
        if Bundle.main.url(forResource: "vybe_ring", withExtension: "caf") != nil {
            cfg.ringtoneSound = "vybe_ring.caf"
        }
        cfg.supportsVideo = true
        cfg.maximumCallGroups = 1
        cfg.maximumCallsPerCallGroup = 1
        cfg.supportedHandleTypes = [.generic]
        cfg.includesCallsInRecents = false
        provider = CXProvider(configuration: cfg)
        super.init()
        provider.setDelegate(self, queue: nil)
    }

    /// da chiamare in application(_:didFinishLaunchingWithOptions:): anche quando iOS apre l'app
    /// in background solo per consegnare una push VoIP
    func start() {
        let r = PKPushRegistry(queue: .main)
        r.delegate = self
        r.desiredPushTypes = [.voIP]
        registry = r
        NotificationCenter.default.addObserver(self, selector: #selector(appDidBecomeActive),
                                               name: UIApplication.didBecomeActiveNotification, object: nil)
    }

    // MARK: - token VoIP -> web app -> server

    var token: String? { UserDefaults.standard.string(forKey: Self.tokenKey) }

    /// le build di Xcode (Debug) usano i server di prova di Apple, TestFlight e App Store quelli veri
    var env: String {
        #if DEBUG
        return "dev"
        #else
        return "prod"
        #endif
    }

    func pushRegistry(_ registry: PKPushRegistry, didUpdate pushCredentials: PKPushCredentials, for type: PKPushType) {
        guard type == .voIP else { return }
        let hex = pushCredentials.token.map { String(format: "%02x", $0) }.joined()
        UserDefaults.standard.set(hex, forKey: Self.tokenKey)
        injectToken()
    }

    func pushRegistry(_ registry: PKPushRegistry, didInvalidatePushTokenFor type: PKPushType) {
        guard type == .voIP else { return }
        UserDefaults.standard.removeObject(forKey: Self.tokenKey)
    }

    /// metto il token nella pagina: subito, e anche per le prossime volte che la pagina si ricarica
    func injectToken() {
        guard let t = token, t.allSatisfy({ $0.isHexDigit }), let wv = webView() else { return }
        let js = "window.vybeVoipToken='\(t)';window.vybeVoipEnv='\(env)';try{window.dispatchEvent(new Event('vybevoip'))}catch(e){}"
        if injectedToken != t {
            wv.configuration.userContentController.addUserScript(
                WKUserScript(source: js, injectionTime: .atDocumentStart, forMainFrameOnly: true))
            injectedToken = t
        }
        wv.evaluateJavaScript(js, completionHandler: nil)
    }

    // MARK: - push VoIP in arrivo

    func pushRegistry(_ registry: PKPushRegistry, didReceiveIncomingPushWith payload: PKPushPayload,
                      for type: PKPushType, completion: @escaping () -> Void) {
        guard type == .voIP else { completion(); return }
        let d = payload.dictionaryPayload
        let cid = Self.cleanCid(d["cid"])
        let uuid = Self.uuid(for: cid)

        if Self.isTrue(d["end"]) {
            // fine chiamata: la chiudo (se c'è ancora). Prima la "riporto" con lo stesso UUID per la regola di Apple.
            let up = CXCallUpdate()
            up.remoteHandle = CXHandle(type: .generic, value: cid.isEmpty ? "vybe" : cid)
            up.localizedCallerName = "Vybe"
            provider.reportNewIncomingCall(with: uuid, update: up) { [weak self] _ in
                self?.finish(uuid, reason: .remoteEnded)
                completion()
            }
            return
        }

        let nome = Self.str(d["nome"]).isEmpty ? "Vybe" : Self.str(d["nome"])
        let from = Self.str(d["from"])
        let up = CXCallUpdate()
        up.remoteHandle = CXHandle(type: .generic, value: from.isEmpty ? (cid.isEmpty ? "vybe" : cid) : from)
        up.localizedCallerName = nome
        up.hasVideo = Self.isTrue(d["v"])
        up.supportsHolding = false
        up.supportsGrouping = false
        up.supportsUngrouping = false
        up.supportsDTMF = false
        let appWasActive = UIApplication.shared.applicationState == .active

        provider.reportNewIncomingCall(with: uuid, update: up) { [weak self] error in
            defer { completion() }
            guard let self = self else { return }
            // errore = chiamata già mostrata (stesso cid), oppure bloccata da "Non disturbare"
            if error != nil { return }
            if appWasActive || cid.isEmpty {
                // Vybe è già aperta e suona la sua schermata di chiamata: non ne mostro una seconda
                self.provider.reportCall(with: uuid, endedAt: nil, reason: .answeredElsewhere)
                return
            }
            self.calls[uuid] = cid
            let w = DispatchWorkItem { [weak self] in self?.finish(uuid, reason: .unanswered) }
            self.timeouts[uuid] = w
            DispatchQueue.main.asyncAfter(deadline: .now() + 50, execute: w)
        }
    }

    private func finish(_ uuid: UUID, reason: CXCallEndedReason) {
        timeouts.removeValue(forKey: uuid)?.cancel()
        calls.removeValue(forKey: uuid)
        if pending?.uuid == uuid && pending?.act == "ans" { pending = nil }
        provider.reportCall(with: uuid, endedAt: nil, reason: reason)
    }

    // MARK: - CallKit: Rispondi / Rifiuta

    func providerDidReset(_ provider: CXProvider) {
        timeouts.values.forEach { $0.cancel() }
        timeouts.removeAll()
        calls.removeAll()
    }

    func provider(_ provider: CXProvider, perform action: CXAnswerCallAction) {
        timeouts.removeValue(forKey: action.callUUID)?.cancel()
        let cid = calls[action.callUUID] ?? ""
        action.fulfill()
        deliver("ans", cid, uuid: action.callUUID)
    }

    func provider(_ provider: CXProvider, perform action: CXEndCallAction) {
        timeouts.removeValue(forKey: action.callUUID)?.cancel()
        let cid = calls.removeValue(forKey: action.callUUID) ?? ""
        action.fulfill()
        // Rifiuta (o riattacca dalla schermata di CallKit prima di aprire Vybe)
        deliver("rej", cid, uuid: nil)
    }

    func provider(_ provider: CXProvider, didActivate audioSession: AVAudioSession) {}
    func provider(_ provider: CXProvider, didDeactivate audioSession: AVAudioSession) {}

    // MARK: - passaggio alla web app

    private func deliver(_ act: String, _ cid: String, uuid: UUID?) {
        guard !cid.isEmpty else { return }
        pending = (act, cid, uuid)
        flush()
    }

    @objc private func appDidBecomeActive() {
        injectToken()
        flush()
    }

    /// Provo per ~30 secondi finché la pagina è pronta (all'avvio da app chiusa ci mette un attimo).
    /// "Rispondi" lo passo solo con l'app aperta: audio e microfono della web app funzionano solo in primo piano.
    /// Con il telefono bloccato: su una videochiamata iOS chiede Face ID e apre Vybe da solo,
    /// su una chiamata vocale si tocca il pulsante "Vybe" nella schermata di chiamata.
    private func flush() {
        guard let p = pending else { return }
        if p.act == "ans" && UIApplication.shared.applicationState != .active { return }
        deliverTimer?.invalidate()
        var tries = 0
        let js = "(function(){if(typeof window.vybeCallAction==='function'&&document.readyState!=='loading'){window.vybeCallAction('\(p.act)','\(p.cid)');return 1}return 0})()"
        deliverTimer = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] t in
            guard let self = self, let cur = self.pending, cur.cid == p.cid, cur.act == p.act else { t.invalidate(); return }
            tries += 1
            if tries > 60 { t.invalidate(); return }
            guard let wv = self.webView() else { return }
            wv.evaluateJavaScript(js) { res, _ in
                guard (res as? NSNumber)?.intValue == 1, self.pending?.cid == p.cid else { return }
                t.invalidate()
                self.pending = nil
                if p.act == "ans", let u = p.uuid {
                    // ora la chiamata la porta avanti la web app: tolgo quella di CallKit
                    DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
                        self.calls.removeValue(forKey: u)
                        self.provider.reportCall(with: u, endedAt: nil, reason: .answeredElsewhere)
                    }
                }
            }
        }
    }

    private func webView() -> WKWebView? {
        if let wv = bridgeVC?.webView { return wv }
        for scene in UIApplication.shared.connectedScenes {
            guard let ws = scene as? UIWindowScene else { continue }
            for w in ws.windows {
                if let vc = w.rootViewController as? CAPBridgeViewController, let wv = vc.webView {
                    bridgeVC = vc
                    return wv
                }
            }
        }
        return nil
    }

    // MARK: - piccoli aiuti

    private static func str(_ v: Any?) -> String {
        if let s = v as? String { return String(s.prefix(80)) }
        if let n = v as? NSNumber { return n.stringValue }
        return ""
    }

    private static func isTrue(_ v: Any?) -> Bool {
        if let b = v as? Bool { return b }
        if let n = v as? NSNumber { return n.intValue != 0 }
        if let s = v as? String { return s == "1" || s.lowercased() == "true" }
        return false
    }

    /// il cid di Vybe è di 20 caratteri esadecimali: tengo solo quelli
    private static func cleanCid(_ v: Any?) -> String {
        let s = str(v).lowercased().filter { "0123456789abcdef".contains($0) }
        return String(s.prefix(32))
    }

    /// stesso cid -> stesso UUID, così la push di fine chiude proprio quella chiamata
    private static func uuid(for cid: String) -> UUID {
        guard !cid.isEmpty else { return UUID() }
        let h = Array((cid + String(repeating: "0", count: 32)).prefix(32))
        let s = String(h[0..<8]) + "-" + String(h[8..<12]) + "-" + String(h[12..<16]) + "-" + String(h[16..<20]) + "-" + String(h[20..<32])
        return UUID(uuidString: s) ?? UUID()
    }
}

/// La schermata dell'app: quella di Capacitor, più l'aggancio per passare il token VoIP alla pagina
class VybeBridgeViewController: CAPBridgeViewController {
    override func capacitorDidLoad() {
        super.capacitorDidLoad()
        VybeCalls.shared.bridgeVC = self
        VybeCalls.shared.injectToken()
    }
}
