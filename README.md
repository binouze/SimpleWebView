# SimpleWebView

Simple WebView to use in Unity projects on iOS and Android

- on Android the plugin uses the CustomTabsIntent, as it is the most simple implementation of webviews for Android.
- on iOS the plugin uses a modified version of [Baris Atamer's SmartWKWebView](https://github.com/barisatamer/SmartWKWebView).
  Its Swift sources are compiled by Xcode inside the `UnityFramework` target (no prebuilt framework):
  the iOS post-build step sets `SWIFT_VERSION` and `DEFINES_MODULE` on that target.

## Installation

Choose your favourite method:

- **Plain install**
    - Clone or [download](https://github.com/binouze/SimpleWebView/archive/refs/heads/master.zip) 
this repository and put it in the `Assets/Plugins` folder of your project.
- **Unity Package Manager (Manual)**:
    - Add the following line to *Packages/manifest.json*:
    - `"com.binouze.simplewebview": "https://github.com/binouze/SimpleWebView.git"`
- **Unity Package Manager (Auto)**
    - in the package manager, click on the + 
    - select `add package from GIT url`
    - paste the following url: `"https://github.com/binouze/SimpleWebView.git"`


## How to use

```csharp
    private void OpenMyWebContent()
    {
        // just open a webview with an url
        SimpleWebView.OpenWebView( url );
        
        // opens an url and know when is it closed
        SimpleWebView.OpenWebView( url, _ => {
            Debug.Log("my webview has been closed"); 
        });
        
        // opens an url and receive datas from it when it closes
        // to send datas to unity from your webview, use your app urlscheme from the webpage,
        // this will close the webview and send the datas
        SimpleWebView.OpenWebView( url, datas => {
            Debug.Log($"my webview has been closed with datas {datas}"); 
        });
    }
    
    // Optionnaly, this plugin can open apps if installed on the device
    // if not installed, it will open the store to download it
    private void OpenMyApp()
    {
        var datas = $"utm_source={utm_source}&utm_medium={utm_medium}&utm_campaign={utm_campaign}";
        
        #if UNITY_ANDROID
            // for android it uses package name,
            // additionnal datas can be sent as referrer datas and retrived after app install
            var referrerData = Uri.EscapeDataString( datas );
            SimpleWebView.LaunchAppAndroid("com.binouze.testapp", referrerData);
        #elif UNITY_IOS
            // for ios it uses url scheme, and fallback to store url
            SimpleWebView.LaunchAppIOS(
                "test://", 
                $"test/?{datas}",
                "https://itunes.apple.com/us/app/xxxxxxxxx/idXXXXXXXXX?mt=8");
        #endif
    }
    
    // If needed, you can force close the webview
    private void CloseWebview()
    {
        SimpleWebView.CloseWebView();
    }
    
    // iOS 16.4+ only: let the next webviews be inspected from Safari (Develop menu > device),
    // for example in development builds only
    private void EnableWebInspector()
    {
        if( Debug.isDebugBuild )
            SimpleWebView.SetInspectable( true );
    }
    
```

## Trusted Web Activity (Android)

A TWA is Chrome without any browser UI (no address bar, no menu), with all of Chrome's autofill. Every site opened
in it must declare the app in `https://<domain>/.well-known/assetlinks.json` (package name and SHA-256 of the signing
certificate), otherwise Chrome shows its address bar.

```csharp
    // early (e.g. after login): binds the browser and verifies the app <-> site links, which can take seconds
    SimpleWebView.WarmupTwa( "https://my.site.com", "https://other.site.com" );

    // later
    if( SimpleWebView.TwaAvailable() )
        SimpleWebView.OpenTwa( url, new[]{ "https://my.site.com", "https://other.site.com" }, datas => { ... },
                               statusBarColor: Color.black, splashImagePath: pathToJpg, splashVeil: 0.7f );
    else
        SimpleWebView.OpenCustomTab( url, datas => { ... }, barColor: Color.black ); // stripped-down Custom Tab
```

- `origins`: the origin of `url` first (it must be verified to launch without the address bar), then the origins
  reached by redirection (passed to Chrome as additional trusted origins).
- `OpenTwa` waits up to 3 s for a pending verification, then launches anyway. If the browser can't be bound, it
  opens a Custom Tab.
- `OpenCustomTab`: a Custom Tab with as little browser UI as allowed: bars in `barColor`, dark theme, no title,
  share, bookmarks, download, "open in browser" or instant apps; close button on the right, fade animations. The
  address bar (domain) and the menu stay (imposed by the browser). Elsewhere than Android: `OpenWebView`.
- `ForceCustomTab = true` makes `TwaAvailable()` return false, to test the Custom Tab fallback.
- Splash screen (optional): the host app declares this provider in its manifest:

```xml
<provider android:name="com.binouze.SimpleWebViewFileProvider" android:authorities="${applicationId}.swv.fichiers"
          android:exported="false" android:grantUriPermissions="true">
  <meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/swv_fichiers" />
</provider>
```

with `res/xml/swv_fichiers.xml`: `<paths><files-path name="twa_splash" path="twa_splash/" /></paths>`.

### Tab events for native code (1.5.0)

The app's activity is paused behind the TWA, so the app gets no lifecycle event while the TWA is on screen. Native
code of the app (a music player, for example) can listen to the TWA's tab events in Java:
`SimpleWebViewTwa.setEcouteurOnglet( visible -> ... )` receives `false` on `TAB_HIDDEN` (screen off or locked, another
app) and `true` on `TAB_SHOWN`, on the main thread. A Custom Tab fallback sends none.

### Messages from the page to native code (1.5.2)

The page can tell the app's native code when something happens (the card it shows has entered, so the app plays a
sound: Chrome lets a page play sound only after a tap in it). In Java, before opening the TWA:
`SimpleWebViewTwa.setMessages( "https://site", texte -> ... )`. After each page load in the TWA, the plugin asks Chrome
(115 or later) for a PostMessage channel with that origin; once it is ready, Chrome hands the page the port to the
app in a first `message` event with **empty data** and an `android-app://<host>` origin (`event.ports[0]`; the
plugin's own `"swv"` then arrives on the port itself). Every string the page posts on the port reaches the listener,
on the main thread. `setMessages( null, null )` turns it off. Requires, on top of the TWA link:

- the relation `delegate_permission/common.use_as_origin` for the app in the site's `/.well-known/assetlinks.json`;
- in the app's manifest: `<service android:name="androidx.browser.customtabs.PostMessageService" android:exported="true" />`.

Without them, no message arrives (the TWA works as before). Chrome caches `assetlinks.json` like any resource: after
adding the relation, a phone may keep the old file for a while (serve it with a short `Cache-Control`).

The port arrives right after the page's `load` event: listen from an inline script in the page, not from a script
loaded after `load`, or the message is lost.

```js
let port = null;
addEventListener('message', e => {
    if( port || !e.ports?.[0] || !e.origin.startsWith('android-app://') ) return;
    port = e.ports[0];
});
// later, when the card enters
port?.postMessage('carte');
```

## Fullscreen web view (iOS)

The iOS counterpart of the TWA: a full-screen `WKWebView` with no button and no bar (status bar hidden), over a
splash image, faded in once the page has loaded. The page closes it by navigating to a data scheme (as with
`OpenWebView`); links in `_blank` open in an `SFSafariViewController` on top. Unity is paused while it is open, unless
`pauseUnity: false` (1.5.0): the game then keeps running behind the view, its music too (lower its frame rate meanwhile).
The page may play sound without a user gesture (1.5.1: `mediaTypesRequiringUserActionForPlayback` empty), Web Audio
included.

Messages from the page (1.6.0): with `SimpleWebView.SetFullscreenMessages( texte => ... )` set before `OpenFullscreen`,
the page gets `window.webkit.messageHandlers.swv` (absent otherwise, so the page can test it as soon as it loads) and
every string it posts there reaches the callback on Unity's main thread, at its next frame (the game must keep
running: with `pauseUnity` they are dropped). `SetFullscreenMessages( null )` turns it off for the next openings.

```js
window.webkit?.messageHandlers?.swv?.postMessage('clic');
```

```csharp
    // early (e.g. after login): creates the web content process on about:blank, released on memory warning
    SimpleWebView.WarmupFullscreen();

    // later
    SimpleWebView.OpenFullscreen( url, datas => { ... }, backgroundColor: Color.black, splashImagePath: pathToJpg );
```

Elsewhere than iOS, `OpenFullscreen` falls back to `OpenWebView`.

## Loading guard (TWA and fullscreen)

`OpenTwa` and `OpenFullscreen` take `maxLoadingDelay` (seconds, default 15, 0 = no guard). Without a button, a page
that never loads would trap the player: if the first load fails or doesn't finish in time, the view closes itself
and `OnData` receives `SimpleWebView.PrefixeErreurChargement + reason`:

| Reason | Android (TWA) | iOS (fullscreen) |
|---|---|---|
| `reseau` | `NAVIGATION_FAILED` | provisional navigation failed (cancellations excluded) |
| `delai` | no `NAVIGATION_FINISHED` in time | nothing committed in time |
| `http_<status>` | | main frame answered 400 or more |
| `processus` | | web content process terminated (at any time) |

On Android the guard is disarmed by the first finished navigation or when the tab is hidden; the app's activity is
brought back to the front on close.

On Android the data (app scheme or loading error) reaches Unity after the app has regained focus: the `OnData`
callback waits for it up to 0.5 s, so a close without data (Back key) is reported 0.5 s later.
