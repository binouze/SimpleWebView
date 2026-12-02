package com.binouze;

import androidx.core.content.FileProvider;

/**
 * FileProvider propre a SimpleWebView (ecran de demarrage des TWA) : une sous-classe, pour ne pas entrer en conflit au
 * merge du manifest avec un autre plugin qui declare androidx.core.content.FileProvider. Declare par l'appli hote :
 * <provider android:name="com.binouze.SimpleWebViewFileProvider" android:authorities="${applicationId}.swv.fichiers"
 *           android:exported="false" android:grantUriPermissions="true"> + meta-data FILE_PROVIDER_PATHS
 * (files-path name="twa_splash" path="twa_splash/").
 */
public class SimpleWebViewFileProvider extends FileProvider
{
}
