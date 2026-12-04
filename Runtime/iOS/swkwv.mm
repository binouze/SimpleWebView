#ifndef __has_feature
#define __has_feature(x) 0 /* for non-clang compilers */
#endif

#if !__has_feature(objc_arc)
#error ARC must be enabled by adding -fobjc-arc under your target => Build Phases => Compile Sources => UnityDeeplinks.mm => Compiler Flags
#endif

// UIKit et WebKit AVANT le header Swift genere : en Objective-C++ sans modules, ses @import sont ignores
// et il ne declare pas lui-meme les types UIKit / WebKit qu'il utilise
#import <UIKit/UIKit.h>
#import <WebKit/WebKit.h>
#import "swkwv.h"
// les sources Swift sont compilees dans la cible UnityFramework : Xcode genere ce header
#import <UnityFramework/UnityFramework-Swift.h>
#import <UnityAppController.h>
#import "UnityInterface.h"

@interface swkwv : NSObject <SmartWKWebViewControllerDelegateDissmissed>
- (void)openURL:(NSString*)url openBlankInsideWebview:(Boolean)openBlankInsideWebview showNavigationButtons:(Boolean)showNavigationButtons;
@end

@implementation swkwv
- (void)ondismiss
{
    UnitySendMessage("_Extern_WebViewLight", "OnPopupClosed", "");
}
- (void)ondataWithStr:(NSString *)str
{
    const char* url = (const char*) [str UTF8String];
    UnitySendMessage("_Extern_WebViewLight", "OnPopupData", url);
}
- (void)openURL:(NSString*)url 
openBlankInsideWebview:(Boolean)openBlankInsideWebview
showNavigationButtons:(Boolean)showNavigationButtons
{
    SmartWK *myClass = [[SmartWK alloc] init];
    [myClass openWkWvWithUnityviewcontroller:UnityGetGLViewController() 
                                         url:url dismisseddelegate:self
                      openBlankInsideWebview:openBlankInsideWebview
                       showNavigationButtons:showNavigationButtons];
}
@end

// vue plein ecran (1.4.0) : Unity en pause tant qu'elle est ouverte, repris AVANT d'envoyer le message pour qu'il parte
// tout de suite ; depuis 1.5.0, seulement si l'appelant le demande (pauseUnity), sinon le jeu tourne derriere la vue
// (sa musique continue)
static bool swvUnityEnPause = false;

static void swvReprendreUnity()
{
    if( !swvUnityEnPause )
        return;
    swvUnityEnPause = false;
    UnityPause(0);
}

@interface swvPleinEcran : NSObject <SWVFullscreenDelegate>
@end

@implementation swvPleinEcran
- (void)ondismiss
{
    swvReprendreUnity();
    UnitySendMessage("_Extern_WebViewLight", "OnPopupClosed", "");
}
- (void)ondataWithStr:(NSString *)str
{
    swvReprendreUnity();
    UnitySendMessage("_Extern_WebViewLight", "OnPopupData", (const char*) [str UTF8String]);
}
// message de la page (1.6.0) ; Unity en pause : il attendrait la reprise et partirait en retard, il est perdu
- (void)onmessageWithStr:(NSString *)str
{
    if( swvUnityEnPause )
        return;
    UnitySendMessage("_Extern_WebViewLight", "OnPageMessage", (const char*) [str UTF8String]);
}
@end

// le delegue de la vue est faible : gardé ici le temps de la vue
static swvPleinEcran* swvDeleguePleinEcran = nil;


extern "C"
{
    bool isInit = FALSE;

    void init()
    {
        isInit = TRUE;
        [SmartWK setDatasSchemesFromBundleWithBundle:NSBundle.mainBundle];
    }

    void WK_openFrame(const char *curl, bool openBlankInsideWebview, bool showNavigationButtons)
    {
        if( isInit != TRUE )
            init();
        
        swkwv *myClass = [[swkwv alloc] init];
        NSString* url = [NSString stringWithCString:curl encoding:NSUTF8StringEncoding];
        [myClass openURL:url 
  openBlankInsideWebview:openBlankInsideWebview
   showNavigationButtons:showNavigationButtons];
    }

    void WK_closeFrame()
    {
        [SmartWK closeWkWv];
        swvReprendreUnity();
    }

    void WK_openFullscreen(const char *curl, const char *ccheminSplash, int couleurFond, float delai, bool pauseUnity)
    {
        if( isInit != TRUE )
            init();

        NSString* url    = [NSString stringWithCString:curl encoding:NSUTF8StringEncoding];
        NSString* chemin = [NSString stringWithCString:(ccheminSplash ? ccheminSplash : "") encoding:NSUTF8StringEncoding];

        swvDeleguePleinEcran = [[swvPleinEcran alloc] init];
        [SmartWK openFullscreenWithUnityviewcontroller:UnityGetGLViewController()
                                                   url:url
                                          cheminSplash:chemin
                                           couleurFond:couleurFond
                                                 delai:delai
                                               delegue:swvDeleguePleinEcran];

        if( pauseUnity && !swvUnityEnPause )
        {
            swvUnityEnPause = true;
            UnityPause(1);
        }
    }

    void WK_warmupFullscreen()
    {
        [SmartWK warmupFullscreen];
    }

    void WK_setFullscreenMessages(bool actifs)
    {
        [SmartWK setMessagesWithActifs:actifs];
    }
    
    void WK_setInspectable(bool inspectable)
    {
        [SmartWK setInspectableWithInspectable:inspectable];
    }
    
    BOOL WK_CanOpenURL(const char* url)
    {
        NSString* urlStr = [NSString stringWithCString:url encoding:NSUTF8StringEncoding];
        return [[UIApplication sharedApplication] canOpenURL:[NSURL URLWithString:urlStr]];
    }
}
