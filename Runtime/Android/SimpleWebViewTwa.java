package com.binouze;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.WindowManager;
import android.widget.ImageView;

import androidx.browser.customtabs.CustomTabColorSchemeParams;
import androidx.browser.customtabs.CustomTabsCallback;
import androidx.browser.customtabs.CustomTabsClient;
import androidx.browser.customtabs.CustomTabsService;
import androidx.browser.customtabs.CustomTabsServiceConnection;
import androidx.browser.customtabs.CustomTabsSession;
import androidx.browser.trusted.TrustedWebActivityDisplayMode;
import androidx.browser.trusted.TrustedWebActivityIntentBuilder;
import androidx.browser.trusted.splashscreens.SplashScreenParamKey;
import androidx.browser.trusted.splashscreens.SplashScreenVersion;
import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Trusted Web Activity (TWA) : Chrome sans aucune interface (ni barre, ni domaine, ni menu), avec toute son
 * autocompletion. Chaque site ouvert doit prouver qu'il appartient a l'appli : /.well-known/assetlinks.json de son
 * domaine liste le paquet et l'empreinte SHA-256 du certificat de signature. Sinon Chrome affiche sa barre d'adresse.
 *
 * Piege : une TWA lancee AVANT la fin de la verification du lien appli/site s'affiche avec la barre de Chrome, et la
 * garde. La verification peut prendre plusieurs secondes a froid : prechauffer (liaison au navigateur et verification)
 * bien avant l'ouverture. Ouvrir attend la verification au plus ATTENTE_MAX_MS, puis lance quand meme.
 *
 * Repli : sans navigateur qui fournit les TWA (isAvailable faux), l'appelant ouvre un Custom Tab. Si la liaison au
 * navigateur echoue au moment d'ouvrir, open() ouvre lui-meme le Custom Tab (SimpleWebView.OpenCustomTab, aux couleurs de la TWA).
 *
 * Ecran de demarrage (facultatif) : une image (capture du jeu) assombrie d'un voile, passee a Chrome par un FileProvider.
 * L'appli hote doit declarer le provider com.binouze.SimpleWebViewFileProvider avec l'autorite
 * <paquet>.swv.fichiers et un chemin files-path "twa_splash/" (voir README).
 *
 * Garde de chargement (1.4.0, facultative : delaiMs > 0) : si la page n'a pas fini son premier chargement au bout du
 * delai (NAVIGATION_FINISHED), ou si ce chargement echoue (NAVIGATION_FAILED), la TWA est fermee et Unity recoit
 * « erreur_chargement:<raison> » (delai, reseau) par OnPopupData, comme un lien profond de retour. Le minuteur est natif :
 * Unity est en pause tant que la TWA est devant. Une erreur HTTP n'est pas visible d'ici (la page s'affiche) : au site de
 * renvoyer lui-meme vers l'appli. Fermer la TWA : relancer l'activite de l'appli avec CLEAR_TOP | SINGLE_TOP, la TWA etant
 * lancee dans la tache de l'appli (rien dans l'API des Custom Tabs pour la fermer).
 *
 * Evenements d'onglet (1.5.0) : setEcouteurOnglet recoit TAB_HIDDEN / TAB_SHOWN de la TWA (onglet cache : ecran eteint
 * ou verrouille, autre appli), sur le thread principal. L'activite de l'appli etant en pause derriere la TWA, c'est le
 * seul moyen pour du code natif de l'appli (un lecteur de musique, par exemple) de savoir que la TWA n'est plus a l'ecran.
 *
 * Messages de la page (1.5.2) : setMessages(origine, ecouteur) fait ouvrir par Chrome un canal de messages avec la page
 * (PostMessage des TWA, Chrome 115 et plus) a chaque fin de chargement d'une page de la TWA ; Chrome donne a la page le
 * port vers l'appli dans un premier evenement message sans donnee, d'origine « android-app://<hote> » (event.ports[0] ;
 * le « swv » du plugin arrive ensuite par le port lui-meme), juste apres le load : l'ecouter depuis un script en ligne.
 * Ce que la page poste sur le port arrive a l'ecouteur, sur le thread principal. L'activite de l'appli etant en pause derriere la TWA, c'est au code natif de l'appli d'y repondre (jouer un
 * son au bon moment, par exemple). Exige, en plus du lien de la TWA : la relation
 * « delegate_permission/common.use_as_origin » pour l'appli dans l'assetlinks.json du site, et le service
 * androidx.browser.customtabs.PostMessageService (exported) dans le manifest de l'appli. Sans eux, aucun message.
 *
 * Journal : tag SimpleWebView, lignes « twa ». Les URL ne sont jamais journalisees avec leur requete.
 */
public class SimpleWebViewTwa
{
    private static final String TAG            = "SimpleWebView";
    private static final long   ATTENTE_MAX_MS = 3000;
    private static final String CATEGORIE_TWA     = "androidx.browser.trusted.category.TrustedWebActivities";
    private static final String CATEGORIE_DEMARRAGE = "androidx.browser.trusted.category.TrustedWebActivitySplashScreensV1";

    private static final Handler principal = new Handler(Looper.getMainLooper());

    private static CustomTabsClient            client;
    private static CustomTabsSession           session;
    private static CustomTabsServiceConnection connexion;
    private static String                      paquetLie;
    private static boolean                     liaisonEnCours;
    private static final Set<String>           originesDemandees = new HashSet<>();
    private static final Set<String>           originesVerifiees = new HashSet<>();
    private static final Set<String>           originesAttendues = new HashSet<>();
    private static Runnable                    lancementEnAttente;

    // garde de chargement de la TWA ouverte : le minuteur arme (null = pas de garde en cours) et l'activite a ramener
    private static Runnable                    gardeEnCours;
    private static java.lang.ref.WeakReference<Activity> activiteGarde;

    // -----------------------------------------------------------------------------------------------------------------

    /** le navigateur choisi par Android fournit-il les TWA ? (sinon ouvrir un Custom Tab) */
    public static boolean isAvailable(Activity act)
    {
        try
        {
            String paquet = CustomTabsClient.getPackageName(act, null);
            return paquet != null && serviceDeclare(act, paquet, CATEGORIE_TWA);
        }
        catch( Throwable t )
        {
            Log.e(TAG, "twa : isAvailable", t);
            return false;
        }
    }

    /** lie le navigateur et fait verifier le lien appli/site pour ces origines (https://domaine) ; sans effet si deja fait */
    public static void warmup(final Activity act, final String origines)
    {
        act.runOnUiThread(() -> assurerSession(act, decouper(origines)));
    }

    /**
     * Ouvre url en TWA. origines : les origines de la navigation (celle de url d'abord, puis celles des redirections),
     * separees par des virgules ; la premiere doit etre verifiee pour lancer sans attendre, les autres sont passees a
     * Chrome comme origines de confiance supplementaires. couleur : barres systeme. cheminSplash : image de l'ecran
     * de demarrage ("" = aucun) ; voile : opacite du voile noir pose dessus (0 a 1).
     */
    public static void open(final Activity act, final String url, final String origines, final int couleur,
                            final String cheminSplash, final float voile)
    {
        open(act, url, origines, couleur, cheminSplash, voile, 0);
    }

    /** comme open ci-dessus, avec la garde de chargement : delaiMs > 0 (voir l'en-tete), 0 = pas de garde */
    public static void open(final Activity act, final String url, final String origines, final int couleur,
                            final String cheminSplash, final float voile, final int delaiMs)
    {
        act.runOnUiThread(() -> {
            desarmerGarde("nouvelle ouverture");
            final List<String> liste = decouper(origines);
            final String principale = liste.isEmpty() ? origineDe(url) : liste.get(0);
            if( session != null && originesVerifiees.contains(principale) )
            {
                Log.d(TAG, "twa : lien deja verifie, lancement immediat");
                lancer(act, url, liste, couleur, cheminSplash, voile, delaiMs);
                return;
            }
            final Runnable lancement = () -> lancer(act, url, liste, couleur, cheminSplash, voile, delaiMs);
            lancementEnAttente = lancement;
            if( liste.isEmpty() ) liste.add(principale);
            assurerSession(act, liste);
            principal.postDelayed(() -> {
                if( lancementEnAttente != lancement ) return;
                lancementEnAttente = null;
                Log.d(TAG, "twa : lien non verifie apres " + ATTENTE_MAX_MS + " ms, lancement quand meme (barre de Chrome probable)");
                lancement.run();
            }, ATTENTE_MAX_MS);
            Log.d(TAG, "twa : lancement en attente de la verification du lien");
        });
    }

    // -----------------------------------------------------------------------------------------------------------------

    private static List<String> decouper(String origines)
    {
        List<String> l = new ArrayList<>();
        if( origines == null ) return l;
        for( String o : Arrays.asList(origines.split(",")) )
        {
            o = o.trim();
            if( !o.isEmpty() ) l.add(origineDe(o));
        }
        return l;
    }

    private static String origineDe(String url)
    {
        Uri u = Uri.parse(url);
        return new Uri.Builder().scheme(u.getScheme()).authority(u.getAuthority()).build().toString();
    }

    private static boolean serviceDeclare(Activity act, String paquet, String categorie)
    {
        Intent i = new Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION).addCategory(categorie).setPackage(paquet);
        return !act.getPackageManager().queryIntentServices(i, 0).isEmpty();
    }

    /** lie le navigateur si besoin, puis demande la verification des origines ni faites ni en cours */
    private static void assurerSession(Activity act, List<String> origines)
    {
        originesAttendues.addAll(origines);
        if( session != null ) { demanderVerifications(); return; }
        if( liaisonEnCours ) return; // verifiees des que la liaison aboutit

        final String paquet = CustomTabsClient.getPackageName(act, null);
        if( paquet == null ) { Log.e(TAG, "twa : aucun navigateur ne fournit les Custom Tabs"); echecLiaison(); return; }

        liaisonEnCours = true;
        connexion = new CustomTabsServiceConnection() {
            @Override public void onCustomTabsServiceConnected(ComponentName nom, CustomTabsClient c)
            {
                liaisonEnCours = false;
                client = c;
                client.warmup(0);
                session = client.newSession(new CustomTabsCallback() {
                    @Override public void onRelationshipValidationResult(int relation, Uri origineUri, boolean resultat, Bundle extras)
                    {
                        final String origine = origineDe(origineUri.toString());
                        if( relation == CustomTabsService.RELATION_USE_AS_ORIGIN )
                        {
                            // verification faite a l'avance pour le canal de messages (setMessages) : rien a lancer
                            Log.d(TAG, "twa : origine des messages " + origine + " verifiee = " + resultat);
                            return;
                        }
                        Log.d(TAG, "twa : lien appli <-> " + origine + " verifie = " + resultat);
                        principal.post(() -> {
                            originesDemandees.remove(origine);
                            if( resultat ) originesVerifiees.add(origine);
                            // le lancement attend la premiere origine (celle de l'URL ouverte) ; il part sur son resultat
                            Runnable r = lancementEnAttente;
                            if( r != null && originesDemandees.isEmpty() )
                            {
                                lancementEnAttente = null;
                                r.run();
                            }
                        });
                    }

                    // evenements de l'onglet (garde de chargement) : envoyes par Chrome hors du thread principal
                    @Override public void onNavigationEvent(int evenement, Bundle extras)
                    {
                        principal.post(() -> surNavigation(evenement));
                    }

                    // canal de messages pret (setMessages) : Chrome a donne le port a la page ; ce premier message passe par lui
                    @Override public void onMessageChannelReady(Bundle extras)
                    {
                        principal.post(SimpleWebViewTwa::surCanalPret);
                    }

                    @Override public void onPostMessage(String message, Bundle extras)
                    {
                        principal.post(() -> surMessage(message));
                    }
                });
                paquetLie = paquet;
                if( session == null ) { Log.e(TAG, "twa : session refusee par " + paquet); echecLiaison(); return; }
                demanderVerifications();
            }

            @Override public void onServiceDisconnected(ComponentName nom)
            {
                // le navigateur a ete arrete (souvent : tue en arriere-plan) ; la prochaine ouverture refait la liaison
                client = null; session = null; paquetLie = null; liaisonEnCours = false;
                originesDemandees.clear(); originesVerifiees.clear(); origineMessagesVerifiee = null;
                Log.d(TAG, "twa : service deconnecte");
            }
        };
        boolean lie = CustomTabsClient.bindCustomTabsService(act, paquet, connexion);
        Log.d(TAG, "twa : liaison a " + paquet + " = " + lie);
        if( !lie ) { liaisonEnCours = false; echecLiaison(); }
    }

    /** pas de session possible : un lancement en attente part tout de suite (lancer() fera le repli Custom Tab) */
    private static void echecLiaison()
    {
        Runnable r = lancementEnAttente;
        lancementEnAttente = null;
        if( r != null ) principal.post(r);
    }

    private static void demanderVerifications()
    {
        if( session == null ) return;
        for( String origine : originesAttendues )
        {
            if( originesVerifiees.contains(origine) || originesDemandees.contains(origine) ) continue;
            boolean demande = session.validateRelationship(CustomTabsService.RELATION_HANDLE_ALL_URLS, Uri.parse(origine), null);
            Log.d(TAG, "twa : verification demandee pour " + origine + " (acceptee=" + demande + ")");
            if( demande ) originesDemandees.add(origine);
        }
        verifierOrigineMessages();
    }

    /** fait verifier a l'avance l'origine des messages (relation use_as_origin), une fois par session */
    private static void verifierOrigineMessages()
    {
        String origine = origineMessages;
        if( session == null || origine == null || origine.equals(origineMessagesVerifiee) ) return;
        boolean demande = session.validateRelationship(CustomTabsService.RELATION_USE_AS_ORIGIN, Uri.parse(origine), null);
        Log.d(TAG, "twa : verification de l'origine des messages " + origine + " demandee (acceptee=" + demande + ")");
        if( demande ) origineMessagesVerifiee = origine;
    }

    private static void lancer(Activity act, String url, List<String> origines, int couleur, String cheminSplash, float voile, int delaiMs)
    {
        if( session == null )
        {
            Log.e(TAG, "twa : pas de session, repli Custom Tab");
            SimpleWebView.OpenCustomTab(url, true, couleur);
            return;
        }
        if( cheminSplash == null || cheminSplash.isEmpty() || !serviceDeclare(act, paquetLie, CATEGORIE_DEMARRAGE) )
        {
            lancerTwa(act, url, origines, couleur, null, delaiMs);
            return;
        }
        final long t0 = System.currentTimeMillis();
        // preparation de l'image hors du thread principal : decodage, voile, ecriture, transfert a Chrome (appel binder)
        new Thread(() -> {
            Bundle params = null;
            try
            {
                Bitmap source = BitmapFactory.decodeFile(cheminSplash);
                if( source == null ) throw new IllegalStateException("image illisible");
                Bitmap image = source.copy(Bitmap.Config.ARGB_8888, true);
                source.recycle();
                new Canvas(image).drawColor(Color.argb(Math.round(Math.max(0f, Math.min(1f, voile)) * 255), 0, 0, 0));

                File dossier = new File(act.getFilesDir(), "twa_splash");
                dossier.mkdirs();
                File fichier = new File(dossier, "splash.jpg");
                // JPEG plutot que PNG : l'encodage PNG prenait l'essentiel des ~560 ms de preparation sur un A03
                try( FileOutputStream os = new FileOutputStream(fichier) ) { image.compress(Bitmap.CompressFormat.JPEG, 85, os); }
                image.recycle();

                Uri uri = FileProvider.getUriForFile(act, act.getPackageName() + ".swv.fichiers", fichier);
                act.grantUriPermission(paquetLie, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                // Chrome 152+ verifie aussi que l'APPELANT a un droit de lecture sur l'URI ; Android n'en enregistre pas
                // pour le proprietaire de son propre FileProvider, sauf avec PERSISTABLE (rien n'est ecrit sur disque).
                // Contournement d'android-browser-helper, ticket #623.
                act.grantUriPermission(act.getPackageName(), uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                boolean recu = session.receiveFile(uri, CustomTabsService.FILE_PURPOSE_TRUSTED_WEB_ACTIVITY_SPLASH_IMAGE, null);
                Log.d(TAG, "twa : ecran de demarrage transmis = " + recu + " en " + (System.currentTimeMillis() - t0) + " ms");
                if( recu )
                {
                    params = new Bundle();
                    params.putString(SplashScreenParamKey.KEY_VERSION, SplashScreenVersion.V1);
                    params.putInt(SplashScreenParamKey.KEY_BACKGROUND_COLOR, Color.BLACK);
                    params.putInt(SplashScreenParamKey.KEY_SCALE_TYPE, ImageView.ScaleType.CENTER_CROP.ordinal());
                    params.putInt(SplashScreenParamKey.KEY_FADE_OUT_DURATION_MS, 250);
                }
            }
            catch( Throwable t )
            {
                Log.e(TAG, "twa : ecran de demarrage", t);
            }
            final Bundle p = params;
            principal.post(() -> lancerTwa(act, url, origines, couleur, p, delaiMs));
        }, "twa_splash").start();
    }

    private static void lancerTwa(Activity act, String url, List<String> origines, int couleur, Bundle splash, int delaiMs)
    {
        try
        {
            if( session == null ) { Log.e(TAG, "twa : session perdue, repli Custom Tab"); SimpleWebView.OpenCustomTab(url, true, couleur); return; }
            CustomTabColorSchemeParams couleurs = new CustomTabColorSchemeParams.Builder()
                    .setNavigationBarColor(couleur)
                    .setNavigationBarDividerColor(couleur)
                    .setToolbarColor(couleur) // en TWA : couleur de la barre d'etat
                    .build();
            TrustedWebActivityIntentBuilder b = new TrustedWebActivityIntentBuilder(Uri.parse(url))
                    .setDefaultColorSchemeParams(couleurs)
                    // immersif : ni barre d'etat ni barre de navigation (un glissement depuis le bord les rappelle)
                    .setDisplayMode(new TrustedWebActivityDisplayMode.ImmersiveMode(true,
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES));
            if( origines.size() > 1 ) b.setAdditionalTrustedOrigins(origines.subList(1, origines.size()));
            if( splash != null ) b.setSplashScreenParams(splash);
            b.build(session).launchTrustedWebActivity(act);
            Log.d(TAG, "twa : lancee" + (splash != null ? " avec ecran de demarrage" : "")
                    + (delaiMs > 0 ? ", garde de " + delaiMs + " ms" : ""));
            armerGarde(act, delaiMs);
        }
        catch( Throwable t )
        {
            Log.e(TAG, "twa : lancement, repli Custom Tab", t);
            SimpleWebView.OpenCustomTab(url, true, couleur);
        }
    }

    // -----------------------------------------------------------------------------------------------------------------
    // garde de chargement

    private static void armerGarde(Activity act, int delaiMs)
    {
        desarmerGarde(null);
        if( delaiMs <= 0 ) return;
        activiteGarde = new java.lang.ref.WeakReference<>(act);
        final Runnable garde = new Runnable() {
            @Override public void run()
            {
                if( gardeEnCours != this ) return;
                fermerSurErreur("delai");
            }
        };
        gardeEnCours = garde;
        principal.postDelayed(garde, delaiMs);
    }

    /** coupe la garde en cours, s'il y en a une ; pourquoi : journalise (null = rien) */
    private static void desarmerGarde(String pourquoi)
    {
        if( gardeEnCours == null ) return;
        principal.removeCallbacks(gardeEnCours);
        gardeEnCours = null;
        if( pourquoi != null ) Log.d(TAG, "twa : garde levee (" + pourquoi + ")");
    }

    /** ecouteur des evenements d'onglet de la TWA (voir l'en-tete) */
    public interface EcouteurOnglet
    {
        /** faux : TAB_HIDDEN (ecran eteint ou verrouille, autre appli) ; vrai : TAB_SHOWN */
        void ongletVisible(boolean visible);
    }

    private static volatile EcouteurOnglet ecouteurOnglet;

    /** ecouteur des evenements d'onglet des TWA (null = aucun) ; appele sur le thread principal */
    public static void setEcouteurOnglet(EcouteurOnglet ecouteur)
    {
        ecouteurOnglet = ecouteur;
    }

    /** ecouteur des messages de la page (voir l'en-tete) */
    public interface EcouteurMessages
    {
        /** texte poste par la page sur le port recu */
        void message(String texte);
    }

    private static volatile String           origineMessages;
    private static volatile EcouteurMessages ecouteurMessages;
    private static String                    origineMessagesVerifiee;

    /**
     * Canal de messages avec les pages de la TWA (voir l'en-tete) : origine = l'origine de la page (https://domaine),
     * ecouteur appele sur le thread principal. null, null : plus de canal. A poser avant l'ouverture ; la verification
     * de l'origine part tout de suite si Chrome est deja lie.
     */
    public static void setMessages(final String origine, final EcouteurMessages ecouteur)
    {
        final String o = origine == null || origine.isEmpty() ? null : origineDe(origine);
        principal.post(() -> {
            origineMessages  = o;
            ecouteurMessages = o == null ? null : ecouteur;
            verifierOrigineMessages();
        });
    }

    /** page chargee : demande du canal de messages (Chrome le cree pour la page affichee) */
    private static void demanderCanal()
    {
        String origine = origineMessages;
        if( origine == null || session == null ) return;
        Uri u = Uri.parse(origine);
        boolean demande = session.requestPostMessageChannel(u, u, new Bundle());
        Log.d(TAG, "twa : canal de messages demande pour " + origine + " (accepte=" + demande + ")");
    }

    private static void surCanalPret()
    {
        if( session == null ) return;
        int r = session.postMessage("swv", null);
        Log.d(TAG, "twa : canal de messages pret, port envoye a la page (resultat " + r + ")");
    }

    private static void surMessage(String message)
    {
        EcouteurMessages ecouteur = ecouteurMessages;
        Log.d(TAG, "twa : message de la page : " + message + (ecouteur == null ? " (pas d'ecouteur)" : ""));
        if( ecouteur == null ) return;
        try { ecouteur.message(message); }
        catch( Throwable t ) { Log.e(TAG, "twa : ecouteur de messages", t); }
    }

    private static void surNavigation(int evenement)
    {
        Log.d(TAG, "twa : navigation " + nomEvenement(evenement) + (gardeEnCours != null ? " (garde armee)" : ""));
        if( evenement == CustomTabsCallback.NAVIGATION_FINISHED ) demanderCanal();
        EcouteurOnglet ecouteur = ecouteurOnglet;
        if( ecouteur != null && (evenement == CustomTabsCallback.TAB_HIDDEN || evenement == CustomTabsCallback.TAB_SHOWN) )
        {
            try { ecouteur.ongletVisible(evenement == CustomTabsCallback.TAB_SHOWN); }
            catch( Throwable t ) { Log.e(TAG, "twa : ecouteur d'onglet", t); }
        }
        if( gardeEnCours == null ) return;
        switch( evenement )
        {
            case CustomTabsCallback.NAVIGATION_FINISHED: desarmerGarde("page chargee"); break;
            // l'onglet quitte l'ecran (croix de la page, lien de retour, touche Retour) : plus rien a garder
            case CustomTabsCallback.TAB_HIDDEN:          desarmerGarde("onglet cache"); break;
            case CustomTabsCallback.NAVIGATION_FAILED:   fermerSurErreur("reseau"); break;
            default: break;
        }
    }

    /** ferme la TWA (relance de l'activite de l'appli, CLEAR_TOP) et rend « erreur_chargement:<raison> » a Unity */
    private static void fermerSurErreur(String raison)
    {
        desarmerGarde(null);
        Activity act = activiteGarde != null ? activiteGarde.get() : null;
        activiteGarde = null;
        Log.w(TAG, "twa : fermeture sur erreur de chargement : " + raison);
        // donnee d'abord : Unity la traite a sa reprise, comme celle d'un lien profond de retour
        com.unity3d.player.UnityPlayer.UnitySendMessage("_Extern_WebViewLight", "OnPopupData", "erreur_chargement:" + raison);
        if( act == null ) { Log.e(TAG, "twa : activite perdue, la TWA reste ouverte"); return; }
        try
        {
            Intent i = new Intent(act, act.getClass());
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            act.startActivity(i);
        }
        catch( Throwable t )
        {
            Log.e(TAG, "twa : retour a l'appli", t);
        }
    }

    private static String nomEvenement(int e)
    {
        switch( e )
        {
            case CustomTabsCallback.NAVIGATION_STARTED:  return "STARTED";
            case CustomTabsCallback.NAVIGATION_FINISHED: return "FINISHED";
            case CustomTabsCallback.NAVIGATION_FAILED:   return "FAILED";
            case CustomTabsCallback.NAVIGATION_ABORTED:  return "ABORTED";
            case CustomTabsCallback.TAB_SHOWN:           return "TAB_SHOWN";
            case CustomTabsCallback.TAB_HIDDEN:          return "TAB_HIDDEN";
            default:                                     return String.valueOf(e);
        }
    }
}
