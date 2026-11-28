package fr.hadesdray.mamaison

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Mesures vers une cible (un PC de la maison, ou internet). */
class MesureCible(
    val nom: String,
    val ip: String,
    val joignable: Boolean,
    val rttMs: Double,
    val gigueMs: Double,
    val pertePct: Double,
    /** Mb/s, -1 si non mesuré */
    val debitMbps: Double
)

class InfoWifi(val cable: Boolean, val connecte: Boolean, val bandeGhz: Int, val rssi: Int, val niveau: Int, val lienMbps: Int) {
    fun texteBande(): String = when {
        cable -> "câble réseau (Ethernet)"
        !connecte -> "pas de Wi-Fi"
        bandeGhz == 5 -> "Wi-Fi 5 GHz"
        bandeGhz == 6 -> "Wi-Fi 6 GHz"
        bandeGhz == 2 -> "Wi-Fi 2,4 GHz"
        else -> "Wi-Fi"
    }

    fun texteSignal(): String = when {
        cable || !connecte -> ""
        else -> when (niveau) { 4 -> "signal excellent"; 3 -> "signal bon"; 2 -> "signal moyen"; 1 -> "signal faible"; else -> "signal très faible" } + " ($rssi dBm)"
    }
}

/** Réglages conseillés pour le streaming (Moonlight). */
class Reglage(val resolution: String, val images: Int, val debitMbps: Int) {
    fun texte() = "$resolution, $images images par seconde, débit $debitMbps Mb/s"
}

class ResultatTest(
    val date: Long,
    val appareil: String,
    val wifi: InfoWifi,
    val pcs: List<MesureCible>,
    val internet: MesureCible?,
    /** 2 = bon pour jouer, 1 = jouable en qualité réduite, 0 = trop faible */
    val verdict: Int,
    val raison: String,
    val reglage: Reglage,
    val conseils: List<String>
) {
    companion object {
        fun libelle(v: Int) = when (v) { 2 -> "Bon pour jouer"; 1 -> "Jouable en qualité réduite"; else -> "Trop faible" }
    }
}

/**
 * Test de la connexion pour jouer : temps de réponse, gigue et pertes (une dizaine de secondes) puis débit réel
 * (lecture d'un fichier du partage du PC) vers chaque PC de la maison, et temps de réponse + débit vers internet.
 */
class Connexion(private val ctx: Context, private val partages: Partages) {

    companion object {
        const val ETIQUETTE = "MaisonConnexion"
        private const val DUREE_LATENCE = 10000L
        private const val PAS = 250L
        private const val DUREE_DEBIT = 4000L
    }

    private val prefs = ctx.getSharedPreferences("maison", Context.MODE_PRIVATE)

    // ---------- Wi-Fi ----------

    fun wifi(): InfoWifi {
        var cable = false
        var surWifi = false
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            @Suppress("DEPRECATION") val t = cm.activeNetworkInfo?.type
            cable = t == ConnectivityManager.TYPE_ETHERNET
            surWifi = t == ConnectivityManager.TYPE_WIFI
        } catch (e: Throwable) { }
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION") val i = wm.connectionInfo
            if (i != null && (surWifi || (i.rssi > -127 && i.linkSpeed > 0))) {
                val f = if (Build.VERSION.SDK_INT >= 21) i.frequency else 0
                val bande = when { f in 2400..2500 -> 2; f in 4900..5900 -> 5; f >= 5925 -> 6; else -> 0 }
                val rssi = i.rssi
                val niveau = when { rssi >= -55 -> 4; rssi >= -65 -> 3; rssi >= -75 -> 2; rssi >= -85 -> 1; else -> 0 }
                return InfoWifi(cable, true, bande, rssi, niveau, i.linkSpeed)
            }
        } catch (e: Throwable) { }
        return InfoWifi(cable, false, 0, 0, 0, 0)
    }

    // ---------- mesures ----------

    private fun mesurerLatence(ip: String, port: Int, duree: Long): Triple<Double, Double, Double> {
        val temps = ArrayList<Double>()
        var essais = 0
        val fin = System.currentTimeMillis() + duree
        while (System.currentTimeMillis() < fin) {
            val debut = System.nanoTime()
            essais++
            try {
                Socket().use { it.connect(InetSocketAddress(ip, port), 1000) }
                temps.add((System.nanoTime() - debut) / 1e6)
            } catch (e: Exception) { }
            val reste = PAS - (System.nanoTime() - debut) / 1_000_000
            if (reste > 0) try { Thread.sleep(reste) } catch (e: InterruptedException) { break }
        }
        if (essais == 0) return Triple(-1.0, 0.0, 100.0)
        if (temps.isEmpty()) return Triple(-1.0, 0.0, 100.0)
        val moy = temps.average()
        var gigue = 0.0
        for (k in 1 until temps.size) gigue += Math.abs(temps[k] - temps[k - 1])
        if (temps.size > 1) gigue /= (temps.size - 1)
        return Triple(moy, gigue, (essais - temps.size) * 100.0 / essais)
    }

    private fun debitFlux(lire: (ByteArray) -> Int): Double {
        val tampon = ByteArray(64 * 1024)
        var total = 0L
        val debut = System.nanoTime()
        while (System.nanoTime() - debut < DUREE_DEBIT * 1_000_000L) {
            val n = lire(tampon)
            if (n < 0) break
            total += n
        }
        val s = (System.nanoTime() - debut) / 1e9
        if (total < 200_000 || s <= 0.0) return -1.0
        return total * 8.0 / s / 1e6
    }

    /** Débit réel : lecture d'un fichier du partage Windows du PC (4 secondes au plus). */
    private fun debitPartage(chemin: String): Double = try {
        partages.fichier(chemin).inputStream.use { e -> debitFlux { e.read(it) } }
    } catch (e: Throwable) { Log.i(ETIQUETTE, "débit partage : $e"); -1.0 }

    private fun debitWeb(): Double {
        for (adresse in listOf("https://speed.cloudflare.com/__down?bytes=6000000",
            "https://github.com/hadesdray-crypto/ma-maison/raw/main/ma-maison-arm32.apk")) {
            try {
                val c = URL(adresse).openConnection() as HttpURLConnection
                c.connectTimeout = 6000; c.readTimeout = 6000; c.instanceFollowRedirects = true
                val d = c.inputStream.use { e -> debitFlux { e.read(it) } }
                c.disconnect()
                if (d > 0) return d
            } catch (e: Throwable) { Log.i(ETIQUETTE, "débit web $adresse : $e") }
        }
        return -1.0
    }

    /** Un petit fichier du partage pour mesurer le débit : celui qu'on connaît déjà, sinon un fichier à la racine d'un partage. */
    private fun fichierEssai(ip: String, connu: String?): String? {
        if (connu != null) return connu
        try {
            for (p in partages.partages(ip)) {
                val f = partages.lister(p.chemin, emptySet()).filter { !it.dossier && it.taille >= 1_000_000 }.maxByOrNull { it.taille }
                if (f != null) return f.chemin
            }
        } catch (e: Throwable) { }
        return null
    }

    private fun portDe(a: AppareilReseau): Int = when {
        445 in a.ports -> 445
        139 in a.ports -> 139
        8790 in a.ports -> 8790
        a.ports.isNotEmpty() -> a.ports.first()
        else -> 445
    }

    /**
     * Lance le test (environ 10 secondes de temps de réponse, puis 4 secondes de débit par cible).
     * fichiers : un fichier connu du partage de chaque PC (adresse du PC -> chemin), pour mesurer le débit.
     * À appeler hors du fil de l'écran.
     */
    fun tester(pcs: List<AppareilReseau>, fichiers: Map<String, String>, progres: (String) -> Unit): ResultatTest {
        val w = wifi()
        progres("Mesure du temps de réponse et des pertes (environ 10 secondes)…")
        val pool = Executors.newFixedThreadPool(pcs.size + 1)
        val latences = pcs.map { a -> pool.submit(Callable { mesurerLatence(a.ip, portDe(a), DUREE_LATENCE) }) }
        val web = pool.submit(Callable {
            // temps de réponse vers internet : connexions vers deux serveurs publics
            var r = mesurerLatence("1.1.1.1", 443, DUREE_LATENCE)
            if (r.first < 0) r = mesurerLatence("8.8.8.8", 443, 2000)
            r
        })
        val lat = latences.map { it.get() }
        val latWeb = web.get()
        pool.shutdown()

        val mesures = ArrayList<MesureCible>()
        for ((k, a) in pcs.withIndex()) {
            val (rtt, gigue, perte) = lat[k]
            var debit = -1.0
            if (rtt >= 0) {
                progres("Débit vers ${a.nom}…")
                val f = fichierEssai(a.ip, fichiers[a.ip])
                if (f != null) debit = debitPartage(f)
            }
            mesures.add(MesureCible(a.nom, a.ip, rtt >= 0, rtt, gigue, perte, debit))
            Log.i(ETIQUETTE, "PC ${a.nom} (${a.ip}) : réponse ${"%.1f".format(rtt)} ms, gigue ${"%.1f".format(gigue)} ms, pertes ${"%.0f".format(perte)} %, débit ${"%.1f".format(debit)} Mb/s")
        }
        progres("Débit vers internet…")
        val debitInternet = if (latWeb.first >= 0) debitWeb() else -1.0
        val internet = MesureCible("Internet", "", latWeb.first >= 0, latWeb.first, latWeb.second, latWeb.third, debitInternet)
        Log.i(ETIQUETTE, "Internet : réponse ${"%.1f".format(latWeb.first)} ms, débit ${"%.1f".format(debitInternet)} Mb/s")

        val r = conclure(w, mesures, internet)
        Log.i(ETIQUETTE, "verdict : ${ResultatTest.libelle(r.verdict)} — ${r.raison} — réglage ${r.reglage.texte()} — ${w.texteBande()}")
        enregistrer(r)
        return r
    }

    // ---------- verdict ----------

    private fun jugerCible(m: MesureCible, w: InfoWifi): Pair<Int, String> {
        val d = m.debitMbps
        return when {
            !m.joignable -> 0 to "${m.nom} ne répond pas."
            m.pertePct > 5 -> 0 to "Trop de pertes vers ${m.nom} (${"%.0f".format(m.pertePct)} %)."
            m.rttMs > 60 || m.gigueMs > 30 -> 0 to "Le temps de réponse est trop long ou trop irrégulier (${"%.0f".format(m.rttMs)} ms, gigue ${"%.0f".format(m.gigueMs)} ms)."
            d in 0.0..5.0 -> 0 to "Le débit est trop faible (${"%.1f".format(d)} Mb/s)."
            m.pertePct > 1 -> 1 to "Quelques paquets se perdent (${"%.1f".format(m.pertePct)} %)."
            m.rttMs > 25 || m.gigueMs > 10 -> 1 to "Le temps de réponse est irrégulier (${"%.0f".format(m.rttMs)} ms, gigue ${"%.0f".format(m.gigueMs)} ms)."
            d >= 0 && d < 20 -> 1 to "Le débit est limité (${"%.1f".format(d)} Mb/s)."
            d < 0 && !w.cable && w.lienMbps in 1..29 -> 1 to "La liaison Wi-Fi est lente (${w.lienMbps} Mb/s)."
            d >= 0 -> 2 to "Connexion rapide et stable : ${"%.0f".format(d)} Mb/s, ${"%.0f".format(m.rttMs)} ms de réponse, aucune perte."
            else -> 2 to "Réponse rapide (${"%.0f".format(m.rttMs)} ms) et sans perte (débit non mesuré : aucun fichier d'essai trouvé)."
        }
    }

    private fun appareilFaible(): Boolean {
        val ram = Consoles.ramMo(ctx)
        val v64 = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" || Build.SUPPORTED_ABIS.firstOrNull()?.startsWith("x86_64") == true
        return ram < 1800 || (!v64 && ram < 3000)
    }

    private fun conclure(w: InfoWifi, pcs: List<MesureCible>, internet: MesureCible): ResultatTest {
        val bases = if (pcs.any { it.joignable }) pcs.filter { it.joignable } else pcs
        val jugees = bases.map { it to jugerCible(it, w) }
        val meilleur = jugees.maxWithOrNull(compareBy<Pair<MesureCible, Pair<Int, String>>>({ it.second.first }, { it.first.debitMbps }))
        val verdict: Int
        val raison: String
        val ref: MesureCible?
        if (meilleur != null) {
            verdict = meilleur.second.first
            raison = (if (pcs.size > 1) "${meilleur.first.nom} : " else "") + meilleur.second.second
            ref = meilleur.first
        } else {
            // aucun PC allumé : on juge internet, pour les jeux dans le nuage
            val j = jugerCible(internet, w)
            verdict = j.first
            raison = "Aucun PC ne répond. " + j.second.replace("Internet ne répond pas.", "Internet ne répond pas non plus.")
            ref = if (internet.joignable) internet else null
        }

        // réglages conseillés
        val d = ref?.debitMbps ?: -1.0
        val dispo = (if (d > 0) d else if (w.lienMbps > 0) w.lienMbps * 0.4 else 10.0) * 0.5
        var idx = when { dispo >= 30 -> 3; dispo >= 18 -> 2; dispo >= 9 -> 1; else -> 0 }
        if (verdict <= 1) idx = Math.min(idx, 1)
        if (verdict == 0) idx = 0
        if (ref != null && (ref.gigueMs > 15 || ref.pertePct > 1)) idx = Math.max(0, idx - 1)
        val faible = appareilFaible()
        if (faible) idx = 0
        val reglage = when (idx) {
            0 -> Reglage("720p", 30, if (verdict == 0) 3 else 5)
            1 -> Reglage("720p", 60, 10)
            2 -> Reglage("1080p", 60, 20)
            else -> Reglage("1080p", 60, 30)
        }

        // conseils concrets
        val conseils = ArrayList<String>()
        if (!w.cable && w.connecte && w.bandeGhz == 2) conseils.add("Passe en 5 GHz : dans les réglages Wi-Fi de cet appareil, choisis le réseau de la box qui porte « 5G » ou « 5 GHz » dans son nom.")
        if (!w.cable && w.connecte && w.niveau <= 1) conseils.add("Le signal Wi-Fi est faible : rapproche-toi de la box, ou enlève un mur entre elle et toi.")
        if (!w.cable && !w.connecte) conseils.add("Cet appareil n'est pas sur le Wi-Fi de la maison : connecte-le d'abord.")
        if (ref != null && (ref.pertePct > 1 || ref.gigueMs > 10 || ref.rttMs > 25)) conseils.add("Branche le PC à la box avec un câble réseau : c'est le meilleur moyen de supprimer les saccades.")
        if (ref != null && ref.debitMbps in 0.0..20.0) conseils.add("Coupe les téléchargements, les vidéos et les mises à jour en cours sur les autres appareils de la maison.")
        if (pcs.none { it.joignable } ) conseils.add("Allume un PC de la maison (même Wi-Fi que cet appareil), puis relance le test.")
        if (faible) conseils.add("Cet appareil est modeste : garde 720p et 30 images par seconde, c'est le bon choix pour lui.")
        if (internet.joignable && internet.debitMbps in 0.0..10.0) conseils.add("Internet est lent (${"%.1f".format(internet.debitMbps)} Mb/s) : les jeux dans le nuage (GeForce Now, Xbox…) seront de mauvaise qualité.")
        if (conseils.isEmpty()) conseils.add("Tout est bon. Pour que ça dure : garde le PC en câble sur la box si possible.")

        return ResultatTest(System.currentTimeMillis(), Build.MODEL ?: "Appareil", w, pcs, internet, verdict, raison, reglage, conseils)
    }

    // ---------- historique ----------

    private fun enregistrer(r: ResultatTest) {
        val l = historique().toMutableList()
        val best = r.pcs.filter { it.joignable }.maxByOrNull { it.debitMbps }
        l.add(0, Historique(r.date, r.appareil, r.verdict, r.raison, best?.debitMbps ?: r.internet?.debitMbps ?: -1.0,
            best?.rttMs ?: r.internet?.rttMs ?: -1.0, r.wifi.texteBande()))
        val a = JSONArray()
        for (h in l.take(30)) a.put(JSONObject().put("t", h.date).put("a", h.appareil).put("v", h.verdict).put("r", h.raison)
            .put("d", h.debit).put("p", h.rtt).put("b", h.bande))
        prefs.edit().putString("conn_histo", a.toString()).putLong("conn_dernier", r.date).putInt("conn_dernier_verdict", r.verdict).apply()
    }

    class Historique(val date: Long, val appareil: String, val verdict: Int, val raison: String, val debit: Double, val rtt: Double, val bande: String)

    fun historique(): List<Historique> = try {
        val a = JSONArray(prefs.getString("conn_histo", "[]"))
        (0 until a.length()).map { val o = a.getJSONObject(it)
            Historique(o.optLong("t"), o.optString("a"), o.optInt("v"), o.optString("r"), o.optDouble("d", -1.0), o.optDouble("p", -1.0), o.optString("b")) }
    } catch (e: Throwable) { emptyList() }

    /** Dernier test d'il y a moins de 10 minutes et concluant : inutile de redemander. */
    fun testRecentBon(): Boolean = System.currentTimeMillis() - prefs.getLong("conn_dernier", 0) < 10 * 60 * 1000 && prefs.getInt("conn_dernier_verdict", 0) >= 1
}
