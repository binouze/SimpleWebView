import Foundation
import UIKit

@objc public class SmartWK : NSObject {

    @objc public static var curWV : SmartWKWebViewController?;
    
    @objc public func openWkWv( unityviewcontroller:UIViewController, url:String, dismisseddelegate:SmartWKWebViewControllerDelegateDissmissed, openBlankInsideWebview:Bool = true, showNavigationButtons:Bool = true )
    {
        // fermer les WV precedentes au cas ou
        //SmartWK.closeWkWv()
        
        // ouvrir la nouvelle WV
        let vc = SmartWKWebViewController()
        
        vc.openBlankInWebView    = openBlankInsideWebview
        vc.showNavigationButtons = showNavigationButtons
        vc.url                   = URL(string: url)
        vc.ondismiss             = dismisseddelegate;
        
        unityviewcontroller.present(vc, animated: true)
        
        SmartWK.curWV = vc;
    }
    
    @objc public static func setDatasSchemesFromBundle(bundle:Bundle)
    {
        print("setDatasSchemesFromBundle")
        
        let schemes = self.getExternalURLSchemes(bundle: bundle)
        
        for scheme in schemes {
            print("scheme added: \(scheme)")
        }
        
        SmartWKWebViewController.dataschemes = schemes
    }
    
    @objc public static func closeWkWv()
    {
        curWV?.forceDismiss();
        curFullscreen?.fermer()
        curFullscreen = nil
    }

    // MARK: - vue plein ecran (1.4.0, SWVFullscreenViewController)

    @objc public static var curFullscreen : SWVFullscreenViewController?

    /// ouvre url en plein ecran ; cheminSplash : image de l'ecran de demarrage ("" = aucune) ; couleurFond : ARGB ;
    /// delai : garde de chargement en secondes (0 = aucune)
    @objc public static func openFullscreen( unityviewcontroller:UIViewController, url:String, cheminSplash:String, couleurFond:Int, delai:Double, delegue:SWVFullscreenDelegate )
    {
        curFullscreen?.fermer()

        let vc = SWVFullscreenViewController()
        vc.url          = URL(string: url)
        vc.cheminSplash = cheminSplash
        vc.couleurFond  = UIColor(red:   CGFloat((couleurFond >> 16) & 0xFF) / 255,
                                  green: CGFloat((couleurFond >> 8)  & 0xFF) / 255,
                                  blue:  CGFloat(couleurFond         & 0xFF) / 255,
                                  alpha: 1)
        vc.delaiMax     = delai
        vc.delegue      = delegue

        unityviewcontroller.present(vc, animated: true)
        curFullscreen = vc
    }

    /// messages de la page (1.6.0) : pose le gestionnaire window.webkit.messageHandlers.swv aux prochaines ouvertures
    @objc public static func setMessages( actifs:Bool )
    {
        SWVFullscreenViewController.messagesActifs = actifs
    }

    /// lance le processus WebContent avant la premiere ouverture plein ecran ; libere sur alerte memoire
    @objc public static func warmupFullscreen()
    {
        SWVFullscreenViewController.prechauffer()
        if !observeMemoire
        {
            observeMemoire = true
            NotificationCenter.default.addObserver(forName: UIApplication.didReceiveMemoryWarningNotification, object: nil, queue: .main)
            { _ in SWVFullscreenViewController.liberer() }
        }
    }
    private static var observeMemoire = false

    // rend les prochaines webviews inspectables depuis Safari (iOS 16.4+, sans effet avant)
    @objc public static func setInspectable(inspectable:Bool)
    {
        SmartWKWebViewController.inspectable = inspectable
    }
    
    static func getExternalURLSchemes(bundle:Bundle) -> [String] {
        guard let urlTypes = bundle.infoDictionary?["CFBundleURLTypes"] as? [[String: Any]] else {
            return []
        }

        var result: [String] = []
        for urlTypeDictionary in urlTypes {
            guard let urlSchemes = urlTypeDictionary["CFBundleURLSchemes"] as? [String] else { continue }
            
            for scheme in urlSchemes {
                result.append(scheme)
            }
            //guard let externalURLScheme = urlSchemes.first else { continue }
            //result.append(externalURLScheme)
        }

        return result
    }
}

extension Bundle {

    static let getExternalURLSchemes: [String] = {
        guard let urlTypes = main.infoDictionary?["CFBundleURLTypes"] as? [[String: Any]] else {
            return []
        }

        var result: [String] = []
        for urlTypeDictionary in urlTypes {
            guard let urlSchemes = urlTypeDictionary["CFBundleURLSchemes"] as? [String] else { continue }
            guard let externalURLScheme = urlSchemes.first else { continue }
            result.append(externalURLScheme)
        }

        return result
    }()
}

extension UIApplication {
    var keyWindowInConnectedScenes: UIWindow? {
        return windows.first(where: { $0.isKeyWindow })
    }
}

extension UIView {
    var safeAreaBottom: CGFloat {
        if #available(iOS 11, *) {
            if let window = UIApplication.shared.keyWindowInConnectedScenes {
                return window.safeAreaInsets.bottom
            }
        }
        return 0
    }

    var safeAreaTop: CGFloat {
        if #available(iOS 11, *) {
            if let window = UIApplication.shared.keyWindowInConnectedScenes {
                return window.safeAreaInsets.top
            }
        }
        return 0
    }
}
