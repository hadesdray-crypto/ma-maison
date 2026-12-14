package fr.hadesdray.mamaison

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.wifi.WifiManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/** Pilotage des appareils hors de l'écran (veille, cadres) : mêmes systèmes que l'appli (moteur du PC, Smart Life). */
class PiloteMaison(private val ctx: Context) {
    val passerelle = Passerelle(ctx)
    val moteur = Moteur(ctx)
    val smartLife = SmartLife(ctx)
    private var dernierEssaiMoteur = 0L

    fun appareils(): List<Appareil>? {
        if (!moteur.pret && System.currentTimeMillis() - dernierEssaiMoteur > 300_000) {
            dernierEssaiMoteur = System.currentTimeMillis()
            try { moteur.recupererDepuisPasserelle(passerelle.rapide().firstOrNull { it.connecte && it.passerelleOk }?.base) } catch (e: Exception) { }
        }
        val l = ArrayList<Appareil>()
        var unOk = false
        if (moteur.pret) moteur.appareils()?.let { l.addAll(it); unOk = true }
        if (smartLife.pret) smartLife.appareils()?.let { l.addAll(it); unOk = true }
        return if (unOk) l.sortedBy { it.nom.lowercase() } else null
    }

    fun agir(a: Appareil, allumer: Boolean?): Boolean {
        if (smartLife.estSmartLife(a)) return smartLife.agir(a, allumer)
        if (a.domaine in setOf("scene", "script", "button")) return moteur.basculer(a)
        val d = JSONObject().put("entity_id", a.id)
        return when (allumer) {
            null -> moteur.basculer(a)
            true -> if (a.domaine == "cover") moteur.service("cover", "open_cover", d) else moteur.service("homeassistant", "turn_on", d)
            false -> if (a.domaine == "cover") moteur.service("cover", "close_cover", d) else moteur.service("homeassistant", "turn_off", d)
        }
    }
}

/** Wi-Fi de la maison : retenu une fois (réseau + nom si Android le donne) ; sert à « je pars » / « j'arrive ». */
object WifiMaison {
    private fun prefs(c: Context) = c.getSharedPreferences("maison", Context.MODE_PRIVATE)

    /** Réseau Wi-Fi actuel : (début de l'adresse, nom) ou null si pas de Wi-Fi. */
    fun actuel(c: Context): Pair<String, String>? = try {
        val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION") val info = wm.connectionInfo
        val ip = info?.ipAddress ?: 0
        if (ip == 0) null else {
            val ssid = (info.ssid ?: "").trim('"')
            Pair("${ip and 0xff}.${ip shr 8 and 0xff}.${ip shr 16 and 0xff}", if (ssid.startsWith("<unknown") || ssid == "0x") "" else ssid)
        }
    } catch (e: Exception) { null }

    fun reglee(c: Context) = !prefs(c).getString("wifi_maison_prefixe", "").isNullOrEmpty()

    /** true = sur le Wi-Fi de la maison, false = ailleurs, null = pas de Wi-Fi du tout. */
    fun surLaMaison(c: Context): Boolean? {
        val a = actuel(c) ?: return null
        val p = prefs(c)
        val pref = p.getString("wifi_maison_prefixe", "") ?: ""
        if (pref.isEmpty()) return true
        val ssid = p.getString("wifi_maison_nom", "") ?: ""
        if (a.first != pref) return false
        return ssid.isEmpty() || a.second.isEmpty() || a.second == ssid
    }

    fun enregistrer(c: Context): Boolean {
        val a = actuel(c) ?: return false
        prefs(c).edit().putString("wifi_maison_prefixe", a.first).putString("wifi_maison_nom", a.second).apply()
        return true
    }

    fun libelle(c: Context): String {
        val p = prefs(c)
        val pref = p.getString("wifi_maison_prefixe", "") ?: ""
        if (pref.isEmpty()) return "pas encore choisi"
        val n = p.getString("wifi_maison_nom", "") ?: ""
        return if (n.isNotEmpty()) n else "réseau $pref.x"
    }
}

object Notifs {
    fun envoyer(c: Context, titre: String, texte: String) {
        try {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("alertes", "Alertes de la maison", NotificationManager.IMPORTANCE_DEFAULT))
            val pi = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
            @Suppress("DEPRECATION")
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, "alertes") else Notification.Builder(c)
            b.setSmallIcon(android.graphics.drawable.Icon.createWithResource(c, R.mipmap.ic_launcher))
                .setContentTitle(titre).setContentText(texte).setContentIntent(pi).setAutoCancel(true)
            nm.notify((titre + texte + System.currentTimeMillis()).hashCode(), b.build())
        } catch (e: Throwable) { }
    }
}

/** Un automatisme « si… alors… ». decl = déclencheur, act = action (JSON, avec le nom affiché de la cible). */
class Auto(val id: String, val actif: Boolean, val decl: JSONObject, val act: JSONObject)

object Autos {
    val JOURS = listOf("Dim", "Lun", "Mar", "Mer", "Jeu", "Ven", "Sam")

    fun lire(p: SharedPreferences): List<Auto> = try {
        val a = JSONArray(p.getString("automatismes", "[]") ?: "[]")
        (0 until a.length()).map { val o = a.getJSONObject(it); Auto(o.getString("id"), o.optBoolean("actif", true), o.getJSONObject("decl"), o.getJSONObject("act")) }
    } catch (e: Exception) { emptyList() }

    fun ecrire(p: SharedPreferences, l: List<Auto>) {
        val a = JSONArray()
        for (x in l) a.put(JSONObject().put("id", x.id).put("actif", x.actif).put("decl", x.decl).put("act", x.act))
        p.edit().putString("automatismes", a.toString()).apply()
    }

    fun slotPc(nom: String): String = when {
        nom.uppercase(Locale.ROOT).startsWith("LAPTOP") -> "rog"
        nom.uppercase(Locale.ROOT).startsWith("DESKTOP") -> "fixe"
        else -> nom.lowercase(Locale.ROOT)
    }

    fun nomSlot(slot: String): String = when (slot) { "fixe" -> "PC fixe"; "rog" -> "PC portable"; else -> slot }

    fun libelleDecl(d: JSONObject): String = when (d.optString("t")) {
        "app_on" -> d.optString("nom") + " s'allume"
        "app_off" -> d.optString("nom") + " s'éteint"
        "pc_on" -> d.optString("nom") + " se connecte"
        "pc_off" -> d.optString("nom") + " se déconnecte"
        "heure" -> "il est " + "%02d:%02d".format(d.optInt("h"), d.optInt("m")) + joursTexte(d.optInt("jours", 127))
        "part" -> "je pars de la maison"
        "arrive" -> "j'arrive à la maison"
        else -> "?"
    }

    fun libelleAct(a: JSONObject): String = when (a.optString("t")) {
        "allumer" -> "allumer " + a.optString("nom")
        "eteindre" -> "éteindre " + a.optString("nom")
        "reveiller" -> "réveiller " + a.optString("nom")
        "ambiance" -> "lancer l'ambiance " + a.optString("nom")
        "notifier" -> "m'envoyer une notification"
        else -> "?"
    }

    fun joursTexte(m: Int): String = if ((m and 127) == 127) "" else " (" + JOURS.filterIndexed { i, _ -> (m and (1 shl i)) != 0 }.joinToString(" ") + ")"

    fun titre(x: Auto): String = ("Si " + libelleDecl(x.decl) + ", alors " + libelleAct(x.act))

    fun aujourdhuiBit(): Int = 1 shl (Calendar.getInstance().get(Calendar.DAY_OF_WEEK) - 1)
}

object Actions {
    fun executer(c: Context, pilote: PiloteMaison, act: JSONObject, connus: List<Appareil>?, titre: String) {
        when (act.optString("t")) {
            "allumer", "eteindre", "ambiance" -> {
                val id = act.optString("ref")
                val a = connus?.firstOrNull { it.id == id } ?: pilote.appareils()?.firstOrNull { it.id == id } ?: return
                val t = act.optString("t")
                pilote.agir(a, if (t == "ambiance") null else t == "allumer")
            }
            "reveiller" -> reveiller(c, pilote.passerelle, act.optString("ref"))
            "notifier" -> Notifs.envoyer(c, "Ma Maison", titre)
        }
    }

    /** Paquet de réveil réseau vers le PC (« fixe », « rog »…). Renvoie vrai si un paquet est parti. */
    fun reveiller(c: Context, pass: Passerelle, slot: String): Boolean {
        val pc = pass.rapide().firstOrNull { Autos.slotPc(it.nom) == slot } ?: return false
        val macs = Passerelle.macs[pc.base] ?: return false
        return PcDistant.reveiller(c, macs, PcDistant.hoteDe(pc.base)) > 0
    }
}
