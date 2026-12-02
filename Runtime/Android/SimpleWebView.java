package com.binouze;

import android.content.pm.PackageManager;
import android.content.Intent;
import android.net.Uri;
import com.unity3d.player.UnityPlayer;
import androidx.browser.customtabs.CustomTabColorSchemeParams;
import androidx.browser.customtabs.CustomTabsIntent;
import android.app.Activity;
import android.util.DisplayMetrics;
import android.util.Log;

public class SimpleWebView
{
    public static boolean OpenWebView( String url, boolean cardView, boolean autoCloseOnRefocus )
    {
        try
        {
            if( cardView )
            {
                DisplayMetrics displayMetrics = new DisplayMetrics();
                UnityPlayer.currentActivity
                        .getWindowManager()
                        .getDefaultDisplay()
                        .getMetrics(displayMetrics);

                int height = displayMetrics.heightPixels;
                int width  = displayMetrics.widthPixels;
                if( width > height )
                    height = width;
                float density = displayMetrics.density;
                int calcHeight = (int)(height*density);
                Log.d("SimpleWebView","SimpleWebView.OpenWebView as CardView -> displayMetric Height: "+height+" Width: "+width+" Density: "+density+" CalcHeight: "+calcHeight);

                CustomTabsIntent customTabsIntent = new CustomTabsIntent.Builder()
                        .setInitialActivityHeightPx(calcHeight,CustomTabsIntent.ACTIVITY_HEIGHT_FIXED)
                        .setToolbarCornerRadiusDp(10)
                        .setUrlBarHidingEnabled(true)
                        .setShowTitle(true)
                        .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                        .build();

                if( autoCloseOnRefocus )
                {
                    customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY);
                }
                    
                customTabsIntent.intent.setData( Uri.parse(url) );

                UnityPlayer.currentActivity.startActivityForResult(customTabsIntent.intent, 1);
            }
            else
            {
                Log.d("SimpleWebView","SimpleWebView.OpenWebView Normal");

                CustomTabsIntent customTabsIntent = new CustomTabsIntent.Builder()
                        .setUrlBarHidingEnabled(true)
                        .setShowTitle(true)
                        .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                        .build();
                
                if( autoCloseOnRefocus )
                {
                    customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY);
                }
                    
                customTabsIntent.launchUrl( UnityPlayer.currentActivity, Uri.parse(url) );
            }
        }
        catch( Exception e )
        {
            return false;
        }
        
        return true;
    }

    /**
     * Custom Tab au plus depouille (repli d'une TWA) : barres a la couleur donnee, theme sombre, ni titre, ni partage,
     * ni favoris, ni telechargement, ni bouton "ouvrir dans le navigateur", ni applis instantanees ; croix a droite,
     * fondu a l'ouverture et a la fermeture. Reste la barre d'adresse (domaine) et le menu, imposes par le navigateur.
     * Un navigateur qui ignore une option garde son comportement par defaut.
     */
    public static boolean OpenCustomTab( String url, boolean autoCloseOnRefocus, int couleur )
    {
        try
        {
            Activity act = UnityPlayer.currentActivity;
            CustomTabColorSchemeParams couleurs = new CustomTabColorSchemeParams.Builder()
                    .setToolbarColor(couleur)
                    .setNavigationBarColor(couleur)
                    .setNavigationBarDividerColor(couleur)
                    .build();

            CustomTabsIntent customTabsIntent = new CustomTabsIntent.Builder()
                    .setDefaultColorSchemeParams(couleurs)
                    .setColorSchemeParams(CustomTabsIntent.COLOR_SCHEME_DARK, couleurs)
                    .setColorScheme(CustomTabsIntent.COLOR_SCHEME_DARK)
                    .setShowTitle(false)
                    .setUrlBarHidingEnabled(true)
                    .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                    .setBookmarksButtonEnabled(false)
                    .setDownloadButtonEnabled(false)
                    .setOpenInBrowserButtonState(CustomTabsIntent.OPEN_IN_BROWSER_STATE_OFF)
                    .setInstantAppsEnabled(false)
                    .setCloseButtonPosition(CustomTabsIntent.CLOSE_BUTTON_POSITION_END)
                    .setStartAnimations(act, android.R.anim.fade_in, android.R.anim.fade_out)
                    .setExitAnimations(act, android.R.anim.fade_in, android.R.anim.fade_out)
                    .build();

            if( autoCloseOnRefocus )
                customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY);

            Log.d("SimpleWebView","SimpleWebView.OpenCustomTab");
            customTabsIntent.launchUrl( act, Uri.parse(url) );
        }
        catch( Exception e )
        {
            Log.e("SimpleWebView","SimpleWebView.OpenCustomTab", e);
            return false;
        }

        return true;
    }

    public static void CloseWebView()
    {
        Log.d("SimpleWebView","SimpleWebView.CloseWebView");


        PackageManager pm = UnityPlayer.currentActivity.getPackageManager();
        Intent intent     = pm.getLaunchIntentForPackage(UnityPlayer.currentActivity.getPackageName());

        if( intent != null )
        {
            Log.d("SimpleWebView","SimpleWebView.CloseWebView -> CLOSED ?");
            UnityPlayer.currentActivity.startActivity(intent);
        }
    }

    public static void LaunchApp( String packageName, String referrer )
    {
        Intent intent = UnityPlayer.currentActivity.getPackageManager().getLaunchIntentForPackage(packageName);
        if( intent != null )
        {
            // Activity was found, launch new app
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if( referrer != null )
                intent.putExtra("lagoonxtra","lagoonxtra="+referrer);
            UnityPlayer.currentActivity.startActivity(intent);
        }
        else
        {
            // Activity not found. Send user to market
            intent = new Intent(Intent.ACTION_VIEW);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.setData(Uri.parse("https://play.google.com/store/apps/details?id="+packageName+"&referrer="+referrer));
            intent.setPackage("com.android.vending");
            UnityPlayer.currentActivity.startActivity(intent);
        }
    }

    public static boolean LaunchAppIfInstalled( String packageName, String referrer )
    {
        Intent intent = UnityPlayer.currentActivity.getPackageManager().getLaunchIntentForPackage(packageName);
        if( intent != null )
        {
            // Activity was found, launch new app
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if( referrer != null )
                intent.putExtra("lagoonxtra","lagoonxtra="+referrer);
            UnityPlayer.currentActivity.startActivity(intent);

            return true;
        }

        return false;
    }
}