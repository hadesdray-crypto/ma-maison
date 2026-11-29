package fr.hadesdray.entiti

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Journal du mur : les derniers événements (arrivées, départs, chef, qualité, réparations), consultable dans les Réglages. */
object Journal {
    private val lignes = ArrayList<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.FRANCE)

    @Synchronized fun ajouter(t: String) {
        lignes.add(fmt.format(Date()) + "  " + t)
        while (lignes.size > 300) lignes.removeAt(0)
        Log.i("MaisonMur", "journal : $t")
    }

    @Synchronized fun dernieres(n: Int): List<String> = lignes.takeLast(n).reversed()
    @Synchronized fun effacer() { lignes.clear() }
}

/** Santé de la tablette : images par seconde, latence, mémoire, batterie, Wi-Fi — remontée au chef toutes les 3 secondes. */
object Sante {
    private var images = 0
    private var depuis = SystemClock.elapsedRealtime()
    @Volatile private var dernierFps = 0

    /** Taille maximale des photos décodées : plus petite sur une tablette à mémoire courte ou aux effets allégés (auto-amélioration). */
    fun cibleImage(niveau: Int): Int {
        val tas = Runtime.getRuntime().maxMemory() / (1024 * 1024)
        val base = if (tas < 100) 1024 else if (tas < 200) 1280 else 1600
        return if (niveau >= 2) Math.min(base, 1024) else base
    }

    /** Appelée à chaque image dessinée. */
    @Synchronized fun image() { images++ }

    @Synchronized private fun mesurerFps(): Int {
        val now = SystemClock.elapsedRealtime()
        val dt = now - depuis
        if (dt >= 1500) { dernierFps = Math.round(images * 1000f / dt); images = 0; depuis = now }
        return dernierFps
    }

    /** Qualité du Wi-Fi de 0 à 100 (d'après le niveau de signal). */
    @Suppress("DEPRECATION")
    fun qualiteReseau(c: Context): Int = try {
        val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val rssi = wm.connectionInfo?.rssi ?: -127
        if (rssi <= -100 || rssi >= 0) 100 else WifiManager.calculateSignalLevel(rssi, 101)
    } catch (e: Throwable) { 100 }

    fun rapport(c: Context, m: MurMoteur, rtt: Long): JSONObject {
        val o = JSONObject()
        val anim = m.bureau?.let { it.fond || it.parType("flux") != null || it.parType("photos") != null || it.parType("musique") != null || it.parType("video") != null } ?: false
        o.put("f", mesurerFps()).put("a", anim).put("l", rtt).put("q", m.qualiteEffets).put("w", qualiteReseau(c))
        try {
            val mi = ActivityManager.MemoryInfo()
            (c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
            o.put("m", mi.availMem / (1024 * 1024)).put("mt", mi.totalMem / (1024 * 1024)).put("bas", mi.lowMemory)
            val r = Runtime.getRuntime()
            o.put("tas", (r.totalMemory() - r.freeMemory()) / (1024 * 1024)).put("tasmax", r.maxMemory() / (1024 * 1024))
        } catch (e: Throwable) { }
        try {
            val b = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (b != null) {
                val niv = b.getIntExtra("level", -1); val ech = b.getIntExtra("scale", 100)
                o.put("b", if (niv >= 0 && ech > 0) niv * 100 / ech else -1).put("c", b.getIntExtra("plugged", 0) != 0)
            }
        } catch (e: Throwable) { }
        return o
    }

    /** Une ligne lisible pour les Réglages. */
    fun ligne(o: JSONObject?, vieux: Boolean): String {
        if (o == null) return "pas encore de mesure"
        val sb = StringBuilder()
        sb.append(o.optInt("f")).append(" images/s")
        if (!o.optBoolean("a", true)) sb.append(" (bureau calme)")
        sb.append(" — latence ").append(o.optLong("l")).append(" ms")
        sb.append(" — mémoire libre ").append(o.optLong("m")).append(" Mo")
        val b = o.optInt("b", -1)
        if (b >= 0) sb.append(" — batterie ").append(b).append(" %").append(if (o.optBoolean("c")) " (branchée)" else "")
        sb.append(" — Wi-Fi ").append(o.optInt("w", 100)).append(" %")
        val q = o.optInt("q")
        if (q > 0) sb.append(" — effets allégés (niveau ").append(q).append(")")
        if (vieux) sb.append(" — mesure ancienne")
        return sb.toString()
    }
}
