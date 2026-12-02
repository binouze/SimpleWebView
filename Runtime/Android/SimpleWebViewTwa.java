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
        act.runOnUiThread(() -> {
            final List<String> liste = decouper(origines);
            final String principale = liste.isEmpty() ? origineDe(url) : liste.get(0);
            if( session != null && originesVerifiees.contains(principale) )
            {
                Log.d(TAG, "twa : lien deja verifie, lancement immediat");
                lancer(act, url, liste, couleur, cheminSplash, voile);
                return;
            }
            final Runnable lancement = () -> lancer(act, url, liste, couleur, cheminSplash, voile);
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
                });
                paquetLie = paquet;
                if( session == null ) { Log.e(TAG, "twa : session refusee par " + paquet); echecLiaison(); return; }
                demanderVerifications();
            }

            @Override public void onServiceDisconnected(ComponentName nom)
            {
                // le navigateur a ete arrete (souvent : tue en arriere-plan) ; la prochaine ouverture refait la liaison
                client = null; session = null; paquetLie = null; liaisonEnCours = false;
                originesDemandees.clear(); originesVerifiees.clear();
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
    }

    private static void lancer(Activity act, String url, List<String> origines, int couleur, String cheminSplash, float voile)
    {
        if( session == null )
        {
            Log.e(TAG, "twa : pas de session, repli Custom Tab");
            SimpleWebView.OpenCustomTab(url, true, couleur);
            return;
        }
        if( cheminSplash == null || cheminSplash.isEmpty() || !serviceDeclare(act, paquetLie, CATEGORIE_DEMARRAGE) )
        {
            lancerTwa(act, url, origines, couleur, null);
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
            principal.post(() -> lancerTwa(act, url, origines, couleur, p));
        }, "twa_splash").start();
    }

    private static void lancerTwa(Activity act, String url, List<String> origines, int couleur, Bundle splash)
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
            Log.d(TAG, "twa : lancee" + (splash != null ? " avec ecran de demarrage" : ""));
        }
        catch( Throwable t )
        {
            Log.e(TAG, "twa : lancement, repli Custom Tab", t);
            SimpleWebView.OpenCustomTab(url, true, couleur);
        }
    }
}
