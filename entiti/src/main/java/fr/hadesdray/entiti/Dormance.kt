package fr.hadesdray.entiti

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.util.Log

/**
 * Veille légère : le service de fond garde la liaison vivante écran éteint (verrou léger, seulement si la tablette est
 * branchée ou si elle est le chef), sans rien dessiner ni charger tant que personne ne regarde.
 */
object Dormance {
    private var verrou: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    fun branchee(c: Context): Boolean = try {
        val b = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        b != null && b.getIntExtra("plugged", 0) != 0
    } catch (e: Throwable) { false }

    fun ecranAllume(c: Context): Boolean = try {
        (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
    } catch (e: Throwable) { true }

    val verrouActif: Boolean get() = verrou != null

    /** Prend ou rend le verrou de veille selon la situation (appelée régulièrement). */
    @Suppress("DEPRECATION")
    @Synchronized fun ajuster(c: Context) {
        val a = c.applicationContext
        val voulu = Mur.role(a).isNotEmpty() && a.getSharedPreferences("entiti", Context.MODE_PRIVATE).getBoolean("mur_veille_active", true) && (branchee(a) || Mur.chef != null)
        try {
            if (voulu && verrou == null) {
                val pm = a.getSystemService(Context.POWER_SERVICE) as PowerManager
                verrou = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "entiti:liaison").apply { setReferenceCounted(false); acquire() }
                val wm = a.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "entiti:liaison").apply { setReferenceCounted(false); acquire() }
                Journal.ajouter("Veille : la liaison reste vivante écran éteint")
            } else if (!voulu && verrou != null) liberer()
        } catch (e: Throwable) { Log.i("MaisonMur", "veille : $e") }
    }

    @Synchronized fun liberer() {
        try { verrou?.release() } catch (e: Throwable) { }
        try { wifi?.release() } catch (e: Throwable) { }
        verrou = null; wifi = null
    }
}
