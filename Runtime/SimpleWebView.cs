using System;
using JetBrains.Annotations;
using UnityEngine;

#if UNITY_IOS
using System.Runtime.InteropServices;
#endif

namespace com.binouze
{
    public class SimpleWebView : MonoBehaviour
    {
        private static Action OnIframeOpen;
        private static Action OnIframeClose;
        
        private static  Action<string> PopupClosed;
        private static  Action<string> PopupClosedWait;

        private static bool LogEnabled;
        public static  bool HasWebView { get; private set; }
        private static bool HasWebViewFocus;

        /// <summary>
        /// (Android Only) if true, webview will be shown as cards
        /// </summary>
        public static bool ShowWebViewAsCards = true;
        /// <summary>
        /// if true, the webviews will be closed if the app is put to background then re-focused
        /// </summary>
        public static bool AutoCloseWebViewOnAppRefocus = true;
        
        #if UNITY_IOS
        [DllImport( "__Internal")]
        private static extern void WK_openFrame(string url,bool openBlankInWebview,bool showNavigationButtons);
        [DllImport( "__Internal")]
        private static extern void WK_closeFrame();
        [DllImport( "__Internal")]
        private static extern bool WK_CanOpenURL(string url);
        [DllImport( "__Internal")]
        private static extern void WK_setInspectable(bool inspectable);
        [DllImport( "__Internal")]
        private static extern void WK_openFullscreen(string url, string cheminSplash, int couleurFond, float delai, [MarshalAs( UnmanagedType.U1 )] bool pauseUnity);
        [DllImport( "__Internal")]
        private static extern void WK_warmupFullscreen();
        [DllImport( "__Internal")]
        private static extern void WK_setFullscreenMessages([MarshalAs( UnmanagedType.U1 )] bool actifs);
        #elif UNITY_ANDROID
        private const string AndroidClass    = "com.binouze.SimpleWebView";
        private const string AndroidTwaClass = "com.binouze.SimpleWebViewTwa";
        #endif
        
        private static void Log( string str )
        {
            if( LogEnabled )
                Debug.Log( $"[SimpleWebView] {str}" );
        }

        /// <summary>
        /// set it to true to enable plugin logs
        /// </summary>
        /// <param name="enabled"></param>
        [UsedImplicitly]
        public static void SetDebugLogging( bool enabled )
        {
            LogEnabled = enabled;
        }

        /// <summary>
        /// (iOS 16.4+ uniquement) si true, les prochaines webviews ouvertes sont inspectables depuis
        /// Safari (menu Développement > appareil). Sans effet sur une webview déjà ouverte.
        /// </summary>
        /// <param name="inspectable"></param>
        [UsedImplicitly]
        public static void SetInspectable( bool inspectable )
        {
            Log( $"SetInspectable {inspectable}" );

            #if UNITY_IOS && !UNITY_EDITOR
            WK_setInspectable( inspectable );
            #endif
        }

        
        /// <summary>
        /// set a global handler for webview open
        /// </summary>
        /// <param name="onOpen"></param>
        [UsedImplicitly]
        public static void OnWebViewOpen( Action onOpen )
        {
            OnIframeOpen = onOpen;
        }
        
        /// <summary>
        /// set a global handler for webview closed
        /// </summary>
        /// <param name="onClose"></param>
        [UsedImplicitly]
        public static void OnWebViewClosed( Action onClose )
        {
            OnIframeClose = onClose;
        }

        [UsedImplicitly]
        public static void OpenWebView( string url, Action<string> OnData, bool showAsCardView, bool autoCloseOnRefocus, bool openBlankInWebview, bool showNavigationButtons )
        {
            Log( $"OpenWebViewWithParams {url} {showAsCardView} {autoCloseOnRefocus} " );
            
            // be sure to have an instance
            SetInstance();
            
            // close any previous webview
            CloseWebView();

            // init variables
            PopupClosed     = null;
            PopupClosedWait = OnData;
            HasWebView      = true;
            HasWebViewFocus = false;
            
            // call the global handler if any
            OnIframeOpen?.Invoke();
            
            // show the webview
            #if UNITY_EDITOR
            Application.OpenURL( url );
            #elif UNITY_ANDROID
            using( var cls = new AndroidJavaClass( AndroidClass ) ) 
            {
                var ok = cls.CallStatic<bool>( "OpenWebView", url, showAsCardView, autoCloseOnRefocus );  
                if( !ok )
                {
                    Log( $"CutomTab not available, opening external browser" );
                    Application.OpenURL( url );
                }
            }	
            #elif UNITY_IOS
            OnApplicationFocused( false );
            WK_openFrame(url,openBlankInWebview,showNavigationButtons);
            #endif
        }

        [UsedImplicitly]
        public static void OpenWebView( string url, Action<string> OnData = null, bool openBlankInWebview = true, bool showNavigationButtons = true )
        {
            Log( $"OpenWebView {url}" );

            OpenWebView( url, OnData, ShowWebViewAsCards, AutoCloseWebViewOnAppRefocus, openBlankInWebview,showNavigationButtons );
            
            /*
            // be sure to have an instance
            SetInstance();
            
            // close any previous webview
            CloseWebView();

            // init variables
            PopupClosed     = null;
            PopupClosedWait = OnData;
            HasWebView      = true;
            HasWebViewFocus = false;
            
            // call the global handler if any
            OnIframeOpen?.Invoke();
            
            // show the webview
            #if UNITY_EDITOR
            Application.OpenURL( url );
            #elif UNITY_ANDROID
            using( var cls = new AndroidJavaClass( AndroidClass ) ) 
            {
                var ok = cls.CallStatic<bool>( "OpenWebView", url, ShowWebViewAsCards, AutoCloseWebViewOnAppRefocus );  
                if( !ok )
                {
                    Log( $"CutomTab not available, opening external browser" );
                    Application.OpenURL( url );
                }
            }	
            #elif UNITY_IOS
            OnApplicationFocused( false );
            WK_openFrame(url);
            #endif
            */
        }

        // -------------------------------------------------------------------------------------------------------------
        // TWA (Android) : Chrome sans interface, toute son autocompletion. Voir SimpleWebViewTwa.java et le README.

        /// <summary>
        /// (Android, debug) si true, TwaAvailable() répond false : l'appelant ouvre alors un Custom Tab (test du repli)
        /// </summary>
        public static bool ForceCustomTab;

        /// <summary>
        /// (Android) le navigateur choisi par Android fournit-il les Trusted Web Activities ? Toujours false ailleurs.
        /// Si false, ouvrir avec OpenWebView (Custom Tab).
        /// </summary>
        [UsedImplicitly]
        public static bool TwaAvailable()
        {
            if( ForceCustomTab )
                return false;

            #if UNITY_ANDROID && !UNITY_EDITOR
            try
            {
                using var player = new AndroidJavaClass( "com.unity3d.player.UnityPlayer" );
                using var act    = player.GetStatic<AndroidJavaObject>( "currentActivity" );
                using var cls    = new AndroidJavaClass( AndroidTwaClass );
                return cls.CallStatic<bool>( "isAvailable", act );
            }
            catch( Exception e )
            {
                Debug.LogException( e );
                return false;
            }
            #else
            return false;
            #endif
        }

        /// <summary>
        /// (Android) préchauffage d'une TWA : lie le navigateur et fait vérifier le lien appli/site des origines
        /// (https://domaine), bien avant l'ouverture. Sans effet si déjà fait ; à rappeler sans crainte.
        /// </summary>
        [UsedImplicitly]
        public static void WarmupTwa( params string[] origins )
        {
            Log( $"WarmupTwa {string.Join( ",", origins )}" );

            #if UNITY_ANDROID && !UNITY_EDITOR
            using var player = new AndroidJavaClass( "com.unity3d.player.UnityPlayer" );
            using var act    = player.GetStatic<AndroidJavaObject>( "currentActivity" );
            using var cls    = new AndroidJavaClass( AndroidTwaClass );
            cls.CallStatic( "warmup", act, string.Join( ",", origins ) );
            #endif
        }

        /// <summary>
        /// Donnée rendue à OnData (OpenTwa, OpenFullscreen) quand la garde de chargement ferme la webview :
        /// « erreur_chargement:&lt;raison&gt; », raison = reseau, delai, http_&lt;statut&gt; (iOS), processus (iOS).
        /// </summary>
        public const string PrefixeErreurChargement = "erreur_chargement:";

        /// <summary>
        /// (Android) ouvre url en TWA, suivie comme une webview (OnData à la fermeture, deep link compris).
        /// origins : l'origine de url d'abord, puis celles des redirections. statusBarColor : barres système.
        /// splashImagePath : image de l'écran de démarrage (null = aucun), assombrie par splashVeil (0 à 1).
        /// maxLoadingDelay : garde de chargement en secondes (0 = aucune) : si la page n'a pas fini son premier
        /// chargement à temps, ou s'il échoue, la TWA se ferme et OnData reçoit PrefixeErreurChargement + raison.
        /// Ailleurs qu'Android : OpenWebView.
        /// </summary>
        [UsedImplicitly]
        public static void OpenTwa( string url, string[] origins, Action<string> OnData, Color32 statusBarColor, string splashImagePath = null, float splashVeil = 0f, float maxLoadingDelay = 15f )
        {
            #if UNITY_ANDROID && !UNITY_EDITOR
            Log( "OpenTwa" );

            SetInstance();
            CloseWebView();

            PopupClosed     = null;
            PopupClosedWait = OnData;
            HasWebView      = true;
            HasWebViewFocus = false;

            OnIframeOpen?.Invoke();

            var couleur = (statusBarColor.a << 24) | (statusBarColor.r << 16) | (statusBarColor.g << 8) | statusBarColor.b;
            using var player = new AndroidJavaClass( "com.unity3d.player.UnityPlayer" );
            using var act    = player.GetStatic<AndroidJavaObject>( "currentActivity" );
            using var cls    = new AndroidJavaClass( AndroidTwaClass );
            cls.CallStatic( "open", act, url, string.Join( ",", origins ?? Array.Empty<string>() ), couleur, splashImagePath ?? "", splashVeil,
                            Mathf.Max( 0, Mathf.RoundToInt( maxLoadingDelay * 1000f ) ) );
            #else
            OpenWebView( url, OnData );
            #endif
        }

        /// <summary>
        /// (iOS) ouvre url en plein écran, à la manière d'une TWA : ni barre, ni adresse, ni bouton ; écran de démarrage
        /// (splashImagePath, null = couleur de fond seule) jusqu'au premier chargement. La page se ferme en naviguant
        /// vers un schéma de l'appli (CFBundleURLTypes), rendu à OnData. Liens _blank dans un SFSafariViewController
        /// par-dessus. maxLoadingDelay : garde de chargement en secondes (0 = aucune), comme OpenTwa, plus les erreurs
        /// HTTP (http_&lt;statut&gt;) et la perte du processus (processus). pauseUnity : Unity en pause tant que la vue
        /// est ouverte ; à false (1.5.0), le jeu tourne derrière la vue, sa musique avec (baisser sa cadence d'images
        /// en attendant revient à l'appelant). Ailleurs qu'iOS : OpenWebView.
        /// </summary>
        [UsedImplicitly]
        public static void OpenFullscreen( string url, Action<string> OnData, Color32 backgroundColor, string splashImagePath = null, float maxLoadingDelay = 15f, bool pauseUnity = true )
        {
            #if UNITY_IOS && !UNITY_EDITOR
            Log( "OpenFullscreen" );

            SetInstance();
            CloseWebView();

            PopupClosed     = null;
            PopupClosedWait = OnData;
            HasWebView      = true;
            HasWebViewFocus = false;

            OnIframeOpen?.Invoke();

            // comme OpenWebView sur iOS : le focus n'est pas rendu par Unity pendant une vue de l'appli
            OnApplicationFocused( false );
            var couleur = (backgroundColor.r << 16) | (backgroundColor.g << 8) | backgroundColor.b;
            WK_openFullscreen( url, splashImagePath ?? "", couleur, Mathf.Max( 0f, maxLoadingDelay ), pauseUnity );
            #else
            OpenWebView( url, OnData );
            #endif
        }

        /// <summary>
        /// (iOS) préchauffage d'OpenFullscreen : lance le processus de WebKit (webview cachée sur about:blank) avant la
        /// première ouverture ; libéré sur alerte mémoire. Sans effet si déjà fait, ou ailleurs qu'iOS.
        /// </summary>
        [UsedImplicitly]
        public static void WarmupFullscreen()
        {
            #if UNITY_IOS && !UNITY_EDITOR
            Log( "WarmupFullscreen" );
            WK_warmupFullscreen();
            #endif
        }

        private static Action<string> PageMessage;

        /// <summary>
        /// (iOS, 1.6.0) messages de la page de la vue plein écran vers le jeu : à poser avant OpenFullscreen, la page y a
        /// alors window.webkit.messageHandlers.swv (absent sinon : elle peut le tester dès son chargement) et chaque chaîne
        /// qu'elle y poste arrive à onMessage, dans le thread principal d'Unity, à sa frame suivante. Avec pauseUnity, les
        /// messages sont perdus (Unity ne les recevrait qu'à sa reprise). null : coupés aux ouvertures suivantes.
        /// Ailleurs qu'iOS : sans effet (Android : SimpleWebViewTwa.setMessages, en Java).
        /// </summary>
        [UsedImplicitly]
        public static void SetFullscreenMessages( Action<string> onMessage )
        {
            PageMessage = onMessage;
            #if UNITY_IOS && !UNITY_EDITOR
            SetInstance();
            WK_setFullscreenMessages( onMessage != null );
            #endif
        }

        /// <summary>
        /// (Android) ouvre url dans un Custom Tab au plus dépouillé, typiquement le repli d'OpenTwa quand TwaAvailable()
        /// est false : barres à la couleur donnée, thème sombre, ni titre, ni partage, ni favoris, ni téléchargement, ni
        /// bouton « ouvrir dans le navigateur », croix à droite, fondu. Suivi comme une webview (OnData à la fermeture).
        /// Navigateur sans Custom Tab : navigateur externe. Ailleurs qu'Android : OpenWebView.
        /// </summary>
        [UsedImplicitly]
        public static void OpenCustomTab( string url, Action<string> OnData, Color32 barColor )
        {
            #if UNITY_ANDROID && !UNITY_EDITOR
            Log( "OpenCustomTab" );

            SetInstance();
            CloseWebView();

            PopupClosed     = null;
            PopupClosedWait = OnData;
            HasWebView      = true;
            HasWebViewFocus = false;

            OnIframeOpen?.Invoke();

            var couleur = (barColor.a << 24) | (barColor.r << 16) | (barColor.g << 8) | barColor.b;
            using var cls = new AndroidJavaClass( AndroidClass );
            if( !cls.CallStatic<bool>( "OpenCustomTab", url, AutoCloseWebViewOnAppRefocus, couleur ) )
            {
                Log( "CustomTab not available, opening external browser" );
                Application.OpenURL( url );
            }
            #else
            OpenWebView( url, OnData );
            #endif
        }

        [UsedImplicitly]
        public static void CloseWebView(bool callGlobalHandler = false)
        {
            Log( $"CloseWebView HasWebView:{HasWebView} HasWebViewFocus:{HasWebViewFocus}" );

            var hasWebview = HasWebView;
            
            PopupClosed     = null;
            PopupClosedWait = null;
            HasWebView      = false;
            HasWebViewFocus = false;
            DatasReceived   = null;

            // call the global handler if any and if needed
            if( callGlobalHandler )
                OnIframeClose?.Invoke();

            if( !hasWebview )
                return;
            
            #if UNITY_ANDROID && !UNITY_EDITOR
            using( var cls = new AndroidJavaClass( AndroidClass ) ) 
            {
                cls.CallStatic( "CloseWebView" ); 
            }
            #elif UNITY_IOS && !UNITY_EDITOR
            WK_closeFrame();
            #endif
        }

        [UsedImplicitly]
        public static void LaunchAppAndroid( string packageName, string referrer )
        {
            Log( $"LaunchApp {packageName} {referrer}" );
            
            SetInstance();
            #if UNITY_ANDROID && !UNITY_EDITOR
            using( var cls = new AndroidJavaClass( AndroidClass ) ) 
            {
                cls.CallStatic( "LaunchApp", packageName, referrer );  
            }
            #endif
        }
        
        [UsedImplicitly]
        public static bool LaunchAppAndroidIfInstalled( string packageName, string referrer )
        {
            Log( $"LaunchApp {packageName} {referrer}" );
            
            SetInstance();
            #if UNITY_ANDROID && !UNITY_EDITOR
            using( var cls = new AndroidJavaClass( AndroidClass ) ) 
            {
                var ok = cls.CallStatic<bool>( "LaunchAppIfInstalled", packageName, referrer );  
                return ok;
            }
            #endif

            return false;
        }
        
        [UsedImplicitly]
        public static void LaunchAppIOS( string urlscheme, string datas, string storeUrl )
        {
            Log( $"LaunchAppIOS {urlscheme} {datas} {storeUrl}" );
            
            SetInstance();
            
            #if UNITY_IOS && !UNITY_EDITOR
            if( WK_CanOpenURL( urlscheme ) )
            {
                Application.OpenURL( urlscheme+datas );
            }
            else
            {
                Application.OpenURL( storeUrl );
            }
            #endif
        }
        
        [UsedImplicitly]
        public static bool CanOpenURL( string urlscheme )
        {
            SetInstance();
            
            #if UNITY_IOS && !UNITY_EDITOR
            var ok = WK_CanOpenURL( urlscheme );
            Log( $"CanOpenURL {urlscheme} -> {ok}" );
            return ok;
            #else
            Log( $"CanOpenURL {urlscheme} -> ONLY SUPPORTED ON IOS" );
            return false;
            #endif
        }
        
        [UsedImplicitly]
        public void OnPopupClosed()
        {
            Log( "OnPopupClosed" );
            OnApplicationFocused( true );
        }

        [UsedImplicitly]
        public void OnPageMessage( string str )
        {
            Log( $"OnPageMessage {str}" );
            PageMessage?.Invoke( str );
        }

        private static string DatasReceived;
        [UsedImplicitly]
        public void OnPopupData( string str )
        {
            Log( $"OnPopupData {str}" );
            DatasReceived = str;
            
            OnPopupClosed();
            
            #if UNITY_IOS && !UNITY_EDITOR
            WK_closeFrame();
            #endif
            
        }

        #if UNITY_ANDROID || UNITY_EDITOR
        private void OnApplicationFocus( bool hasFocus )
        {
            OnApplicationFocused( hasFocus );
        }
        #endif

        private static void OnApplicationFocused( bool hasFocus )
        {
            Log( $"OnApplicationFocus hasFocus:{hasFocus} HasWebView:{HasWebView} HasWebViewFocus:{HasWebViewFocus}" );
            if( !hasFocus && HasWebView )
            {
                Log( "Start focus webview => OPEN" );
                
                HasWebViewFocus = true;
                PopupClosed     = PopupClosedWait;
                PopupClosedWait = null;
                DatasReceived   = null;
            }
            else if( hasFocus && HasWebViewFocus )
            {
                Log( "Stop focus webview => CLOSE" );

                HasWebView      = false;
                HasWebViewFocus = false;

                var rappel = PopupClosed;
                PopupClosed     = null;
                PopupClosedWait = null;

                #if UNITY_ANDROID && !UNITY_EDITOR
                // Android : la donnée (schéma de l'appli, garde de chargement) arrive APRÈS le retour du focus (30 à
                // 140 ms mesurés sur l'A03 : UnitySendMessage et deepLinkActivated sont délivrés une fois le jeu repris).
                // On l'attend un peu avant d'appeler le rappel, sinon il la reçoit vide. Le rappel global part tout de
                // suite, comme avant : la vue est fermée, ce qui en dépend (loader, overlays) n'a pas à attendre.
                if( DatasReceived == null && rappel != null && _instance != null )
                {
                    OnIframeClose?.Invoke();
                    _instance.StartCoroutine( AttendreDonneeAvantFermeture( rappel ) );
                    return;
                }
                #endif

                TerminerFermeture( rappel );

                // call the global handler as the frame is closed
                OnIframeClose?.Invoke();
            }
        }

        private static void TerminerFermeture( Action<string> rappel )
        {
            var donnee    = DatasReceived;
            DatasReceived = null;
            if( donnee != null )
                Log( $"Fermeture avec la donnee {donnee}" );

            rappel?.Invoke( donnee );
        }

        #if UNITY_ANDROID && !UNITY_EDITOR
        /// <summary>Attente maximale de la donnée après le retour du focus (secondes, temps réel).</summary>
        private const float cAttenteDonneeFermeture = 0.5f;

        private static System.Collections.IEnumerator AttendreDonneeAvantFermeture( Action<string> rappel )
        {
            var debut = Time.realtimeSinceStartup;
            while( DatasReceived == null && Time.realtimeSinceStartup - debut < cAttenteDonneeFermeture )
                yield return null;

            Log( $"Donnee attendue {(int)( ( Time.realtimeSinceStartup - debut ) * 1000 )} ms : {(DatasReceived ?? "aucune")}" );
            TerminerFermeture( rappel );
        }
        #endif

        private static SimpleWebView _instance;
        private static void SetInstance() 
        {
            if( _instance == null ) 
            {
                _instance = (SimpleWebView)FindObjectOfType( typeof(SimpleWebView) );
                if( _instance == null ) 
                {
                    const string goName = "_Extern_WebViewLight";          

                    var go = GameObject.Find( goName );
                    if( go == null ) 
                    {
                        go = new GameObject {name = goName};
                        DontDestroyOnLoad( go );
                    }
                    _instance = go.AddComponent<SimpleWebView>();
                    Application.deepLinkActivated += _instance.OnPopupData;
                }
            }
        }
    }
}