//
//  SWVFullscreenViewController.swift
//  SimpleWebView 1.4.0
//
//  Vue web plein ecran, a la maniere d'une Trusted Web Activity Android : ni barre, ni adresse, ni bouton ; un ecran de
//  demarrage (image fournie, typiquement une capture du jeu) jusqu'au premier chargement ; la page se ferme elle-meme en
//  naviguant vers un schema de l'appli (CFBundleURLTypes), rendu a Unity.
//
//  Garde de chargement (delai > 0) : si le premier chargement echoue (reseau), repond en erreur HTTP (statut >= 400),
//  perd son processus WebContent, ou n'a rien affiche (didCommit) au bout du delai, la vue se ferme et rend
//  « erreur_chargement:<raison> » (reseau, http_<statut>, processus, delai). Le processus perdu ferme aussi apres le
//  premier chargement (la page serait blanche, sans issue).
//
//  Unity est mis en pause par le pont (swkwv.mm) tant que la vue est ouverte : tout ce qui est minuteur est natif.
//
//  Messages de la page (1.6.0, messagesActifs, SmartWK.setMessages) : la page poste des chaines par
//  window.webkit.messageHandlers.swv.postMessage(texte), rendues au delegue (onmessage) ; le gestionnaire n'existe dans
//  la page que s'ils sont actifs a l'ouverture, la page peut donc le tester des son chargement.
//

import Foundation
import UIKit
import WebKit
import SafariServices

@objc public protocol SWVFullscreenDelegate
{
    // la page a navigue vers un schema de l'appli, ou la garde a ferme la vue : donnee a rendre a Unity
    @objc func ondata( str : String )
    // vue fermee sans donnee (fermeture par le systeme)
    @objc func ondismiss()
    // message de la page (1.6.0, si les messages sont actifs)
    @objc func onmessage( str : String )
}

// relais des messages de la page : WKUserContentController garde son gestionnaire, la vue n'est tenue que faiblement
private class SWVRelaisMessages: NSObject, WKScriptMessageHandler
{
    weak var vue: SWVFullscreenViewController?

    init( _ vue: SWVFullscreenViewController ) { self.vue = vue }

    func userContentController( _ userContentController: WKUserContentController, didReceive message: WKScriptMessage )
    {
        guard let texte = message.body as? String else { return }
        vue?.messageDeLaPage(texte)
    }
}

public class SWVFullscreenViewController: UIViewController, WKNavigationDelegate, WKUIDelegate
{
    // MARK: - Parametres (poses avant la presentation)

    public var url:            URL!
    public var cheminSplash:   String?
    public var couleurFond:    UIColor = .black
    public var delaiMax:       TimeInterval = 15
    public weak var delegue:   SWVFullscreenDelegate?

    // MARK: - Etat

    private var webView:        WKWebView!
    private let splash        = UIImageView(frame: .zero)
    private var garde:          Timer?
    private var premierCommit = false
    private var premierFini   = false
    private var termine       = false
    private var hauteurClavier: CGFloat = 0

    // configuration partagee avec le prechauffage : meme pool de processus, magasin de donnees par defaut
    static let pool = WKProcessPool()
    static var prechauffee: WKWebView?

    // messages de la page (1.6.0) : nom du gestionnaire dans la page, et s'il est pose aux prochaines ouvertures
    static let nomMessages = "swv"
    static var messagesActifs = false

    static func configuration() -> WKWebViewConfiguration
    {
        let c = WKWebViewConfiguration()
        c.processPool = SWVFullscreenViewController.pool
        c.websiteDataStore = WKWebsiteDataStore.default()
        c.allowsInlineMediaPlayback = true
        // 1.5.1 : la page peut jouer du son sans geste (Web Audio et medias), ex. a l'arrivee de son premier ecran
        c.mediaTypesRequiringUserActionForPlayback = []
        return c
    }

    /// cree une WKWebView cachee sur about:blank pour lancer le processus WebContent avant l'ouverture ; sans effet si deja fait
    static func prechauffer()
    {
        if prechauffee != nil { return }
        let w = WKWebView(frame: CGRect(x: 0, y: 0, width: 1, height: 1), configuration: configuration())
        w.loadHTMLString("", baseURL: nil)
        prechauffee = w
        print("SWV:: prechauffage")
    }

    static func liberer()
    {
        if prechauffee != nil { print("SWV:: prechauffage libere (memoire)") }
        prechauffee = nil
    }

    // MARK: - Initialisation

    override public init(nibName nibNameOrNil: String?, bundle nibBundleOrNil: Bundle?)
    {
        super.init(nibName: nil, bundle: nil)
        modalPresentationStyle = .overFullScreen
        modalTransitionStyle   = .crossDissolve
        // la vue presentee decide de la barre d'etat (cachee, comme la TWA immersive)
        modalPresentationCapturesStatusBarAppearance = true
    }

    required public init?(coder aDecoder: NSCoder)
    {
        super.init(coder: aDecoder)
        modalPresentationStyle = .overFullScreen
        modalTransitionStyle   = .crossDissolve
        modalPresentationCapturesStatusBarAppearance = true
    }

    public override var prefersStatusBarHidden: Bool { return true }
    public override var prefersHomeIndicatorAutoHidden: Bool { return true }

    public override func loadView()
    {
        view = UIView(frame: UIScreen.main.bounds)
        view.backgroundColor = couleurFond
    }

    public override func viewDidLoad()
    {
        super.viewDidLoad()

        // ecran de demarrage : l'image, recadree pour remplir l'ecran (comme le CENTER_CROP de la TWA)
        splash.contentMode     = .scaleAspectFill
        splash.clipsToBounds   = true
        splash.backgroundColor = couleurFond
        if let chemin = cheminSplash, !chemin.isEmpty, let image = UIImage(contentsOfFile: chemin)
        {
            splash.image = image
        }
        view.addSubview(splash)

        // webview transparente par-dessus, qui le reste : la page peint son propre fond et recouvre l'ecran de demarrage
        let configuration = SWVFullscreenViewController.configuration()
        if SWVFullscreenViewController.messagesActifs
        {
            configuration.userContentController.add(SWVRelaisMessages(self), name: SWVFullscreenViewController.nomMessages)
        }
        webView = WKWebView(frame: .zero, configuration: configuration)
        webView.isOpaque                  = false
        webView.backgroundColor           = .clear
        webView.scrollView.backgroundColor = .clear
        webView.scrollView.contentInsetAdjustmentBehavior = .never // la page gere les safe areas (viewport-fit=cover)
        webView.scrollView.bounces        = false
        webView.allowsBackForwardNavigationGestures = false
        if #available(iOS 16.4, *)
        {
            webView.isInspectable = SmartWKWebViewController.inspectable
        }
        webView.navigationDelegate = self
        webView.uiDelegate         = self
        view.addSubview(webView)

        NotificationCenter.default.addObserver(self, selector: #selector(clavierChange(_:)),
                                               name: UIResponder.keyboardWillChangeFrameNotification, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(clavierCache(_:)),
                                               name: UIResponder.keyboardWillHideNotification, object: nil)

        // la webview prechauffee a lance le processus WebContent : elle n'a plus d'usage
        SWVFullscreenViewController.prechauffee = nil

        if let u = url
        {
            armerGarde()
            webView.load(URLRequest(url: u))
        }
    }

    public override func viewDidLayoutSubviews()
    {
        super.viewDidLayoutSubviews()
        splash.frame  = view.bounds
        webView.frame = CGRect(x: 0, y: 0, width: view.bounds.width, height: view.bounds.height - hauteurClavier)
    }

    public override func viewDidDisappear(_ animated: Bool)
    {
        super.viewDidDisappear(animated)
        // fermee autrement que par nous (systeme) : Unity doit reprendre la main quand meme
        if !termine
        {
            termine = true
            desarmerGarde()
            delegue?.ondismiss()
        }
    }

    deinit
    {
        NotificationCenter.default.removeObserver(self)
        garde?.invalidate()
        webView?.configuration.userContentController.removeScriptMessageHandler(forName: SWVFullscreenViewController.nomMessages)
    }

    /// message de la page (SWVRelaisMessages) : rendu au delegue tant que la vue n'a pas rendu sa donnee
    fileprivate func messageDeLaPage( _ texte: String )
    {
        if termine { return }
        delegue?.onmessage(str: texte)
    }

    // MARK: - Fermeture

    /// fermeture par l'appli (C#) : sans rappel
    @objc public func fermer()
    {
        termine = true
        desarmerGarde()
        delegue = nil
        OperationQueue.main.addOperation
        {
            self.presentingViewController?.dismiss(animated: true, completion: nil)
        }
    }

    /// rend la donnee a Unity (le delegue reprend Unity), puis ferme en fondu ; une seule fois
    private func terminer(_ donnee: String)
    {
        if termine { return }
        termine = true
        desarmerGarde()
        let d = delegue
        delegue = nil
        d?.ondata(str: donnee)
        // la vue plein ecran peut avoir un SFSafariViewController au-dessus : dismiss du presentateur ferme tout
        presentingViewController?.dismiss(animated: true, completion: nil)
    }

    // MARK: - Garde de chargement

    private func armerGarde()
    {
        desarmerGarde()
        if delaiMax <= 0 { return }
        garde = Timer.scheduledTimer(withTimeInterval: delaiMax, repeats: false)
        { [weak self] _ in
            guard let s = self else { return }
            if !s.premierCommit
            {
                print("SWV:: garde : rien d'affiche apres \(s.delaiMax) s")
                s.terminer("erreur_chargement:delai")
            }
        }
    }

    private func desarmerGarde()
    {
        garde?.invalidate()
        garde = nil
    }

    private func retirerSplash()
    {
        if splash.superview == nil { return }
        UIView.animate(withDuration: 0.25, animations: { self.splash.alpha = 0 }, completion: { _ in self.splash.removeFromSuperview() })
    }

    private static func estAnnulation(_ erreur: Error) -> Bool
    {
        let e = erreur as NSError
        // navigation annulee par une autre (redirection JS, nouveau load, schema intercepte) : pas une erreur
        if e.domain == NSURLErrorDomain && e.code == NSURLErrorCancelled { return true }
        // « Frame load interrupted » (WebKitErrorDomain 102) : navigation remplacee par une decision .cancel
        if e.domain == "WebKitErrorDomain" && e.code == 102 { return true }
        return false
    }

    // MARK: - WKNavigationDelegate

    public func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void)
    {
        let u      = navigationAction.request.url
        let schema = u?.scheme ?? ""

        // schema de l'appli : la page rend la main (croix, lien d'erreur du site)
        if SmartWKWebViewController.dataschemes.contains(schema)
        {
            print("SWV:: schema de l'appli \(schema)")
            decisionHandler(.cancel)
            terminer(u?.absoluteString ?? "")
            return
        }
        if schema == "https" || schema == "about"
        {
            decisionHandler(.allow)
            return
        }
        decisionHandler(.cancel)
    }

    public func webView(_ webView: WKWebView, decidePolicyFor navigationResponse: WKNavigationResponse, decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void)
    {
        // WKWebView n'echoue pas sur une erreur HTTP, il affiche la page d'erreur : la garde la voit ici
        if !premierFini && navigationResponse.isForMainFrame,
           let r = navigationResponse.response as? HTTPURLResponse, r.statusCode >= 400
        {
            print("SWV:: garde : statut HTTP \(r.statusCode)")
            decisionHandler(.cancel)
            terminer("erreur_chargement:http_\(r.statusCode)")
            return
        }
        decisionHandler(.allow)
    }

    public func webView(_ webView: WKWebView, didCommit navigation: WKNavigation!)
    {
        premierCommit = true
        desarmerGarde()
    }

    public func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!)
    {
        if !premierFini
        {
            premierFini = true
            retirerSplash()
        }
    }

    public func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error)
    {
        print("SWV:: didFailProvisionalNavigation \(error)")
        if SWVFullscreenViewController.estAnnulation(error) { return }
        if !premierFini { terminer("erreur_chargement:reseau") }
    }

    public func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error)
    {
        // page deja affichee (commit) : ses propres erreurs restent a la page ; l'ecran de demarrage s'en va quand meme
        print("SWV:: didFail \(error)")
        if !SWVFullscreenViewController.estAnnulation(error) { retirerSplash() }
    }

    public func webViewWebContentProcessDidTerminate(_ webView: WKWebView)
    {
        print("SWV:: processus WebContent termine")
        terminer("erreur_chargement:processus")
    }

    // MARK: - WKUIDelegate

    // liens _blank (conditions, politique) : par-dessus, dans un SFSafariViewController ; le formulaire reste derriere
    public func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView?
    {
        if navigationAction.targetFrame == nil, let u = navigationAction.request.url, u.scheme == "https"
        {
            let safari = SFSafariViewController(url: u)
            safari.modalPresentationStyle = .overFullScreen
            present(safari, animated: true, completion: nil)
        }
        return nil
    }

    // MARK: - Clavier

    // la webview est reduite a la zone au-dessus du clavier : la page se comporte comme sur Android (resizes-content),
    // au lieu de glisser tout entiere sous le clavier, fond compris
    @objc private func clavierChange(_ n: Notification)
    {
        guard let fin = (n.userInfo?[UIResponder.keyboardFrameEndUserInfoKey] as? NSValue)?.cgRectValue else { return }
        let dansVue = view.convert(fin, from: nil)
        appliquerClavier(max(0, view.bounds.maxY - dansVue.minY), n)
    }

    @objc private func clavierCache(_ n: Notification)
    {
        appliquerClavier(0, n)
    }

    private func appliquerClavier(_ hauteur: CGFloat, _ n: Notification)
    {
        if hauteur == hauteurClavier { return }
        hauteurClavier = hauteur
        let duree = (n.userInfo?[UIResponder.keyboardAnimationDurationUserInfoKey] as? NSNumber)?.doubleValue ?? 0.25
        let courbe = (n.userInfo?[UIResponder.keyboardAnimationCurveUserInfoKey] as? NSNumber)?.uintValue ?? 7
        UIView.animate(withDuration: duree, delay: 0, options: UIView.AnimationOptions(rawValue: courbe << 16),
                       animations: { self.view.setNeedsLayout(); self.view.layoutIfNeeded() }, completion: nil)
    }
}
