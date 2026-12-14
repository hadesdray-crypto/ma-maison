package fr.hadesdray.mamaison

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import org.json.JSONObject
import java.util.Calendar
import kotlin.concurrent.thread

/**
 * Veille de la maison en arrière-plan (petite notification discrète) : exécute les automatismes « si… alors… »,
 * envoie les alertes (appareil ou disque qui se coupe ou revient), garde les cadres de l'écran d'accueil à jour.
 * Elle ne tourne que s'il y a quelque chose à surveiller.
 */
class Surveillance : Service() {

    companion object {
        private const val ID = 2

        private fun prefs(c: Context) = c.getSharedPreferences("maison", Context.MODE_PRIVATE)

        fun cadresPresents(c: Context): Boolean = try {
            val am = AppWidgetManager.getInstance(c)
            am.getAppWidgetIds(ComponentName(c, CadrePc::class.java)).isNotEmpty() || am.getAppWidgetIds(ComponentName(c, CadreAmbiance::class.java)).isNotEmpty()
        } catch (e: Throwable) { false }

        fun alerteActive(c: Context, cle: String) = prefs(c).getBoolean("alerte|$cle", false)

        fun besoin(c: Context): Boolean {
            val p = prefs(c)
            if (Autos.lire(p).any { it.actif }) return true
            if (p.all.any { it.key.startsWith("alerte|") && it.value == true }) return true
            if (VerifVideos.autoActive(c)) return true
            return p.getBoolean("veille_cadres", cadresPresents(c))
        }

        /** Démarre ou arrête la veille selon ce qu'il y a à surveiller. À appeler depuis l'appli ouverte. */
        fun assurer(c: Context) {
            try {
                val i = Intent(c, Surveillance::class.java)
                if (besoin(c)) { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i) }
                else c.stopService(i)
            } catch (e: Throwable) { }
        }
    }

    @Volatile private var marche = false
    private var fil: Thread? = null
    private val precedent = HashMap<String, String>()
    private var dernierAppareils: List<Appareil>? = null
    private var absentsWifi = 0
    private val derniereMinute = HashMap<String, Int>()
    private val dernierDeclenchement = HashMap<String, Long>()
    private lateinit var pilote: PiloteMaison

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("veille", "Veille de la maison", NotificationManager.IMPORTANCE_LOW))
        val ouvrir = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "veille") else Notification.Builder(this)
        val n = b.setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentTitle("Ma Maison veille")
            .setContentText("Automatismes, alertes, cadres de l'écran d'accueil et contrôle des vidéos.")
            .setContentIntent(ouvrir).setOngoing(true).build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n)
        } catch (e: Throwable) { stopSelf(); return START_NOT_STICKY }
        if (!besoin(this)) { stopSelf(); return START_NOT_STICKY }
        if (fil?.isAlive != true) {
            marche = true
            pilote = PiloteMaison(this)
            fil = thread(name = "veille-maison") { boucle() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        marche = false
        fil?.interrupt()
        super.onDestroy()
    }

    private fun boucle() {
        var tour = 0
        while (marche) {
            val rapide = prefs(this).getBoolean("veille_rapide", false)
            try { verifierHeure() } catch (e: Throwable) { }
            if (tour % (if (rapide) 1 else 3) == 0) try { lireReseau() } catch (e: Throwable) { }
            if (tour % (if (rapide) 1 else 9) == 0) try { lireAppareils() } catch (e: Throwable) { }
            if (tour % 6 == 0) try { verifierVideos() } catch (e: Throwable) { }
            tour++
            try { Thread.sleep(if (rapide) 3000L else 10000L) } catch (e: InterruptedException) { }
        }
    }

    // ---------- vérification des vidéos (une fois par jour) ----------

    private fun verifierVideos() {
        if (!VerifVideos.due(this) || VerifVideos.enCours) return
        if (WifiMaison.surLaMaison(this) != true) return   // les disques de la maison ne se voient que depuis le Wi-Fi de la maison
        thread(name = "verif-videos") { try { VerifVideos.verifier(this, true, { }, { !marche }) } catch (e: Throwable) { } }
    }

    // ---------- lecture de l'état ----------

    private fun maj(cle: String, v: String) {
        val avant = precedent.put(cle, v)
        if (avant != null && avant != v) try { evenement(cle, avant, v) } catch (e: Throwable) { }
    }

    private fun lireAppareils() {
        val l = pilote.appareils() ?: return
        dernierAppareils = l
        for (a in l) {
            if (a.domaine !in setOf("light", "switch", "cover", "lock", "fan", "media_player", "climate")) continue
            maj("app:" + a.id, if (a.etat == "unavailable") "inj" else if (a.allume) "on" else "off")
        }
    }

    private fun lireReseau() {
        val maison = WifiMaison.surLaMaison(this)
        if (WifiMaison.reglee(this)) {
            if (maison == true) { absentsWifi = 0; maj("wifi", "on") }
            else { absentsWifi++; if (absentsWifi >= 2) maj("wifi", "off") }
        }
        // Hors du Wi-Fi de la maison, les PC ne sont pas joignables : on ne conclut rien
        if (maison != true) return
        val pcs = pilote.passerelle.rapide()
        for (pc in pcs) maj("pc:" + Autos.slotPc(pc.nom), if (pc.connecte) "on" else "off")
        Cadres.majTous(this, pcs)
        val p = prefs(this)
        if (p.all.any { it.key.startsWith("alerte|disque:") && it.value == true }) {
            val base = pcs.firstOrNull { it.connecte && it.passerelleOk }?.base ?: return
            val t = Reseau.lire("$base/racines?type=videos", 20000) ?: return
            val arr = JSONObject(t).optJSONArray("racines") ?: return
            val m = LinkedHashMap<String, Boolean>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val l = o.optString("disque")
                if (l.isEmpty()) continue
                m[l] = (m[l] ?: false) || (o.optBoolean("entier", false) && o.optBoolean("connecte"))
            }
            for ((l, ok) in m) maj("disque:$l", if (ok) "on" else "off")
        }
    }

    // ---------- événements : alertes et automatismes ----------

    private fun nomDe(cle: String): String = when {
        cle.startsWith("app:") -> dernierAppareils?.firstOrNull { it.id == cle.removePrefix("app:") }?.nom ?: cle.removePrefix("app:")
        cle.startsWith("pc:") -> Autos.nomSlot(cle.removePrefix("pc:"))
        cle.startsWith("disque:") -> "Disque " + cle.removePrefix("disque:")
        else -> cle
    }

    private fun evenement(cle: String, avant: String, v: String) {
        if (cle != "wifi" && alerteActive(this, cle)) {
            val nom = nomDe(cle)
            if (cle.startsWith("app:")) {
                if (v == "inj") Notifs.envoyer(this, "$nom ne répond plus", "Il est coupé ou hors du Wi-Fi.")
                else if (avant == "inj") Notifs.envoyer(this, "$nom est de retour", "Il répond de nouveau.")
            } else {
                if (v == "off") Notifs.envoyer(this, "$nom s'est coupé", "Il n'est plus connecté à la maison.")
                else Notifs.envoyer(this, "$nom est de retour", "Il est de nouveau connecté.")
            }
        }
        for (x in Autos.lire(prefs(this))) {
            if (!x.actif) continue
            val d = x.decl
            val ok = when (d.optString("t")) {
                "app_on" -> cle == "app:" + d.optString("ref") && v == "on"
                "app_off" -> cle == "app:" + d.optString("ref") && v == "off"
                "pc_on" -> cle == "pc:" + d.optString("ref") && v == "on"
                "pc_off" -> cle == "pc:" + d.optString("ref") && v == "off"
                "part" -> cle == "wifi" && v == "off"
                "arrive" -> cle == "wifi" && v == "on"
                else -> false
            }
            if (ok) declencher(x)
        }
    }

    private fun verifierHeure() {
        val n = Calendar.getInstance()
        val cleMin = n.get(Calendar.DAY_OF_YEAR) * 10000 + n.get(Calendar.HOUR_OF_DAY) * 100 + n.get(Calendar.MINUTE)
        for (x in Autos.lire(prefs(this))) {
            val d = x.decl
            if (!x.actif || d.optString("t") != "heure") continue
            if (d.optInt("h") != n.get(Calendar.HOUR_OF_DAY) || d.optInt("m") != n.get(Calendar.MINUTE)) continue
            if ((d.optInt("jours", 127) and Autos.aujourdhuiBit()) == 0) continue
            if (derniereMinute[x.id] == cleMin) continue
            derniereMinute[x.id] = cleMin
            declencher(x)
        }
    }

    private fun declencher(x: Auto) {
        val maintenant = System.currentTimeMillis()
        if (maintenant - (dernierDeclenchement[x.id] ?: 0L) < 15_000) return
        dernierDeclenchement[x.id] = maintenant
        prefs(this).edit().putLong("auto_dernier|" + x.id, maintenant).apply()
        Actions.executer(this, pilote, x.act, dernierAppareils, Autos.titre(x))
    }
}

/** Au redémarrage du téléphone, la veille repart toute seule si elle a quelque chose à surveiller. */
class DemarrageVeille : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { Surveillance.assurer(c) }
}
