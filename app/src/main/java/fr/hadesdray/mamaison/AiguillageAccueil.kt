package fr.hadesdray.mamaison

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle

/** Réglages du « mode tablette de salon » et passage entre l'accueil de Ma Maison et l'accueil d'Android. */
object Salon {
    private fun prefs(c: Context) = c.getSharedPreferences("maison", Context.MODE_PRIVATE)

    fun actif(c: Context): Boolean = prefs(c).getBoolean("salon", false)
    fun modeAndroid(c: Context): Boolean = prefs(c).getBoolean("mode_android", false)
    fun poserModeAndroid(c: Context, oui: Boolean) { prefs(c).edit().putBoolean("mode_android", oui).apply() }

    private fun composant(c: Context) = ComponentName(c, AiguillageAccueil::class.java)

    /** Ma Maison n'est proposée comme écran d'accueil d'Android que quand le mode salon est activé (jamais sur téléphone ni télé sinon). */
    fun proposerCommeAccueil(c: Context, oui: Boolean) {
        try {
            c.packageManager.setComponentEnabledSetting(
                composant(c),
                if (oui) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        } catch (e: Throwable) { }
    }

    private fun intentAccueil() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

    fun estAccueilParDefaut(c: Context): Boolean = try {
        c.packageManager.resolveActivity(intentAccueil(), 0)?.activityInfo?.packageName == c.packageName
    } catch (e: Throwable) { false }

    /** L'autre écran d'accueil installé (Launcher3, lanceur de la tablette…). */
    fun autreAccueil(c: Context): ComponentName? {
        val l = try { c.packageManager.queryIntentActivities(intentAccueil(), 0).filter { it.activityInfo.packageName != c.packageName } } catch (e: Throwable) { emptyList() }
        if (l.isEmpty()) return null
        val retenu = prefs(c).getString("accueil_android", null)
        l.firstOrNull { it.activityInfo.packageName + "/" + it.activityInfo.name == retenu }?.let { return ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
        val x = l.firstOrNull { it.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 } ?: l[0]
        return ComponentName(x.activityInfo.packageName, x.activityInfo.name)
    }

    fun lancerAccueilAndroid(c: Context): Boolean {
        val cn = autreAccueil(c) ?: return false
        return try {
            c.startActivity(intentAccueil().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
            prefs(c).edit().putString("accueil_android", cn.packageName + "/" + cn.className).apply()
            true
        } catch (e: Throwable) { false }
    }
}

/**
 * Appelée par Android quand on appuie sur « Accueil » (seulement si le mode salon est activé).
 * Elle n'affiche rien : elle renvoie tout de suite vers l'accueil d'Android (si le mode Android est mémorisé)
 * ou vers Ma Maison, sans clignotement.
 */
class AiguillageAccueil : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Salon.modeAndroid(this) && Salon.lancerAccueilAndroid(this)) {
            finish()
            overridePendingTransition(0, 0)
            return
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .putExtra("retourAccueil", true)
        )
        finish()
        overridePendingTransition(0, 0)
    }
}
