package fr.hadesdray.entiti

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log

/**
 * Tout ce qui garde la liaison du mur vivante : verrou Wi-Fi haute performance (ou faible latence), verrou multicast pour la découverte,
 * et deux surveillances qui déclenchent une reconnexion immédiate : retour du Wi-Fi, réveil de la tablette.
 * Pris par le service de liaison (premier plan), rendu quand le service s'arrête.
 */
object Verrous {
    private const val ETIQ = "EntitiLiaison"
    private var wifi: WifiManager.WifiLock? = null
    private var wifiFort: WifiManager.WifiLock? = null   // haute performance : reste actif écran éteint (la faible latence, elle, ne vaut qu'écran allumé)
    private var multi: WifiManager.MulticastLock? = null
    private var rappel: ConnectivityManager.NetworkCallback? = null
    private var ecran: BroadcastReceiver? = null
    @Volatile private var dernierBalayage = 0L
    @Volatile var reveils = 0
        private set

    val wifiTenu: Boolean get() = wifi?.isHeld == true
    val multicastTenu: Boolean get() = multi?.isHeld == true

    @Suppress("DEPRECATION")
    @Synchronized fun prendre(c: Context) {
        val a = c.applicationContext
        try {
            val wm = a.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (wifi == null) {
                val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifi = wm.createWifiLock(mode, "entiti:liaison-wifi").apply { setReferenceCounted(false) }
            }
            if (wifi?.isHeld != true) wifi?.acquire()
            if (Build.VERSION.SDK_INT >= 29) {
                if (wifiFort == null) wifiFort = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "entiti:liaison-wifi-fort").apply { setReferenceCounted(false) }
                if (wifiFort?.isHeld != true) wifiFort?.acquire()
            }
            if (multi == null) multi = wm.createMulticastLock("entiti:liaison-multi").apply { setReferenceCounted(false) }
            if (multi?.isHeld != true) multi?.acquire()
        } catch (e: Throwable) { Log.i(ETIQ, "verrous Wi-Fi : $e") }
        if (rappel == null) try {
            val cm = a.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val rq = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) { Log.i(ETIQ, "Wi-Fi disponible : reconnexion immédiate"); reveil(a, "retour du Wi-Fi") }
                override fun onLost(n: Network) { Log.i(ETIQ, "Wi-Fi perdu : la liaison reprendra dès son retour") }
            }
            cm.registerNetworkCallback(rq, cb)
            rappel = cb
        } catch (e: Throwable) { Log.i(ETIQ, "surveillance du Wi-Fi : $e") }
        if (ecran == null) try {
            val r = object : BroadcastReceiver() {
                override fun onReceive(x: Context, i: Intent) { reveil(a, "tablette réveillée") }
            }
            val f = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_USER_PRESENT) }
            if (Build.VERSION.SDK_INT >= 33) a.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else a.registerReceiver(r, f)
            ecran = r
        } catch (e: Throwable) { Log.i(ETIQ, "surveillance du réveil : $e") }
    }

    @Synchronized fun rendre(c: Context) {
        val a = c.applicationContext
        try { wifi?.let { if (it.isHeld) it.release() } } catch (e: Throwable) { }
        try { wifiFort?.let { if (it.isHeld) it.release() } } catch (e: Throwable) { }
        wifiFort = null
        try { multi?.let { if (it.isHeld) it.release() } } catch (e: Throwable) { }
        wifi = null; multi = null
        try { rappel?.let { (a.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it) } } catch (e: Throwable) { }
        rappel = null
        try { ecran?.let { a.unregisterReceiver(it) } } catch (e: Throwable) { }
        ecran = null
    }

    /** Le réseau est revenu ou la tablette se réveille : l'écran en plus se reconnecte tout de suite, et cherche le chef si personne n'est en vue. */
    fun reveil(c: Context, raison: String) {
        reveils++
        Log.i(ETIQ, "réveil de la liaison ($raison)")
        try { Mur.client?.reveiller() } catch (e: Throwable) { }
        val sansLiaison = Mur.chef == null && Mur.client?.connecte != true
        val now = System.currentTimeMillis()
        if (sansLiaison && Reunion.enMarche && now - dernierBalayage > 20000) {
            dernierBalayage = now
            Thread({ try { Reunion.balayer() } catch (e: Throwable) { } }, "liaison-balayage").apply { isDaemon = true }.start()
        }
    }
}

/** Indicateur discret de qualité de la liaison : -1 rien à montrer, 0 bonne, 1 moyenne, 2 mauvaise. Chef : la pire des tablettes ; écran : sa liaison avec le chef. */
object QualiteLiaison {
    fun niveau(): Int {
        val ch = Mur.chef
        if (ch != null) {
            var pire = -1
            val now = ch.moteur.maintenant()
            for (e in ch.plan) {
                if (e.id == ch.monId || e.detache) continue
                val r = ch.sante[e.id]
                val n = if (!e.connecte) 2 else if (r == null) 0 else if (now - r.optLong("_t") > 8000) 1 else r.optInt("ql", 0)
                pire = Math.max(pire, n)
            }
            return pire
        }
        val cl = Mur.client ?: return -1
        return cl.qualite()
    }

    fun texte(n: Int): String = when (n) { 0 -> "bonne"; 1 -> "moyenne"; 2 -> "mauvaise"; else -> "rien à relier" }
}
