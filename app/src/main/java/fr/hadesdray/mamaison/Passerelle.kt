package fr.hadesdray.mamaison

import android.content.Context
import android.net.wifi.WifiManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * La passerelle tourne sur le PC de la maison (port 8790).
 * On la cherche en cascade : adresse retenue, puis tout le réseau de la maison.
 */
class Passerelle(private val ctx: Context) {

    /** [connecte] : le PC répond (par la passerelle, ou par une autre voie : partage Windows, nom Windows…). [passerelleOk] : sa passerelle répond aussi. */
    class Pc(val base: String, val nom: String, val version: Int, val connecte: Boolean, val passerelleOk: Boolean = connecte)

    companion object {
        const val PORT = 8790
        @Volatile var adresse: String? = null
        /** Version de la passerelle du PC (la fonction « Transférer » demande 4 ou plus). */
        @Volatile var version = 0
        /** Version de chaque passerelle vue, par adresse. */
        val versions = java.util.concurrent.ConcurrentHashMap<String, Int>()
        private val noms = java.util.concurrent.ConcurrentHashMap<String, String>()
        /** Adresses matérielles (MAC) de chaque PC, par adresse de passerelle. */
        val macs = java.util.concurrent.ConcurrentHashMap<String, String>()
        @Volatile private var dernierBalayage = 0L
        @Volatile private var dernierReseau = 0L
        /** Portes d'un PC Windows allumé : partage de fichiers, bureau à distance, découverte. */
        private val PORTS_PC = intArrayOf(445, 139, 135, 3389, 5357, 7680)

        fun versionDe(base: String): Int = versions[base] ?: 0

        /** « PC portable (LAPTOP-…) » / « PC fixe (DESKTOP-…) » ; sinon le nom tel quel. */
        fun etiquette(nom: String): String {
            val n = nom.trim()
            if (n.isEmpty()) return "PC de la maison"
            val m = n.uppercase()
            return when {
                m.startsWith("LAPTOP") -> "PC portable ($n)"
                m.startsWith("DESKTOP") -> "PC fixe ($n)"
                else -> n
            }
        }
    }

    private val prefs = ctx.getSharedPreferences("maison", Context.MODE_PRIVATE)

    init {
        if (macs.isEmpty()) try {
            val o = JSONObject(prefs.getString("macs_pc", "{}") ?: "{}")
            for (k in o.keys()) macs[k] = o.getString(k)
        } catch (e: Exception) { }
    }

    /** Répond-elle ? Retient son nom de PC et sa version. */
    private fun repond(base: String, delai: Int): Boolean {
        val t = Reseau.lire("$base/ping", delai) ?: return false
        return try {
            val o = JSONObject(t)
            val bonne = o.optString("nom") == "passerelle-maison"
            if (bonne) {
                val v = o.optInt("version", 0)
                versions[base] = v
                val pc = o.optString("pc", "")
                if (pc.isNotEmpty()) noms[base] = pc
                // adresses matérielles de la carte réseau du PC : gardées pour pouvoir le réveiller quand il est éteint
                val ms = o.optJSONArray("macs")
                if (ms != null && ms.length() > 0) {
                    val l = (0 until ms.length()).map { ms.optString(it) }.filter { it.isNotEmpty() }
                    if (l.isNotEmpty() && macs[base] != l.joinToString(",")) {
                        macs[base] = l.joinToString(",")
                        prefs.edit().putString("macs_pc", JSONObject(macs as Map<*, *>).toString()).apply()
                    }
                }
                if (base == adresse || adresse == null) version = v
            }
            bonne
        } catch (e: Exception) { false }
    }

    private fun hoteDe(base: String) = base.removePrefix("http://").substringBefore(":")

    private fun ouvert(hote: String, port: Int, delai: Int): Boolean = try {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress(hote, port), delai); true }
    } catch (e: Exception) { false }

    /** Le PC répond-il sur une autre porte que celle de la passerelle (partage Windows, bureau à distance…) ? Il est alors allumé. */
    private fun repondAutrement(hote: String): Boolean {
        if (hote.isEmpty()) return false
        val pool = Executors.newFixedThreadPool(PORTS_PC.size)
        val fin = java.util.concurrent.ExecutorCompletionService<Boolean>(pool)
        try {
            for (p in PORTS_PC) fin.submit { ouvert(hote, p, 900) }
            for (i in PORTS_PC.indices) { if (fin.poll(2, TimeUnit.SECONDS)?.get() == true) return true }
            return false
        } catch (e: Exception) { return false } finally { pool.shutdownNow() }
    }

    private fun memeSlot(a: String, b: String): Boolean {
        val x = a.uppercase(); val y = b.uppercase()
        if (x.isEmpty() || y.isEmpty()) return false
        return x == y || (x.startsWith("DESKTOP") && y.startsWith("DESKTOP")) || (x.startsWith("LAPTOP") && y.startsWith("LAPTOP"))
    }

    private fun retenues(): LinkedHashMap<String, String> {
        val r = LinkedHashMap<String, String>()
        try {
            val a = JSONArray(prefs.getString("passerelles", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                r[o.getString("base")] = o.optString("pc", "")
            }
        } catch (e: Exception) { }
        prefs.getString("passerelle", null)?.let { if (!r.containsKey(it)) r[it] = "" }
        return r
    }

    private fun ecrireRetenues(m: Map<String, String>) {
        val a = JSONArray()
        for ((b, n) in m) a.put(JSONObject().put("base", b).put("pc", n))
        prefs.edit().putString("passerelles", a.toString()).apply()
    }

    /**
     * Toutes les passerelles de la maison (une par PC), connectées ou non : adresses retenues d'abord,
     * puis (si besoin) balayage du réseau. Un PC éteint reste dans la liste, « non connecté ».
     * À appeler hors du fil de l'écran.
     */
    fun toutes(forcer: Boolean = false): List<Pc> {
        val connues = retenues()
        val manuelle = prefs.getString("passerelle_manuelle", null)
        if (!manuelle.isNullOrBlank()) {
            val b = if (manuelle.startsWith("http")) manuelle.trimEnd('/') else "http://$manuelle:$PORT"
            if (!connues.containsKey(b)) connues[b] = ""
        }
        val vivantes = LinkedHashMap<String, Boolean>()
        val pool0 = Executors.newFixedThreadPool(8)
        val futurs = connues.keys.map { b -> b to pool0.submit<Boolean> { repond(b, 2000) } }
        for ((b, f) in futurs) vivantes[b] = try { f.get() } catch (e: Exception) { false }
        pool0.shutdown()
        val maintenant = System.currentTimeMillis()
        val besoinBalayage = forcer || (vivantes.values.count { it } < 2 && maintenant - dernierBalayage > 45_000)
        if (besoinBalayage) {
            dernierBalayage = maintenant
            val prefixe = prefixeReseau()
            if (prefixe != null) {
                val trouvees = java.util.Collections.synchronizedList(ArrayList<String>())
                val pool = Executors.newFixedThreadPool(48)
                for (i in 1..254) {
                    val b = "http://$prefixe.$i:$PORT"
                    if (vivantes.containsKey(b)) continue
                    pool.execute { if (repond(b, 700)) trouvees.add(b) }
                }
                pool.shutdown()
                try { pool.awaitTermination(12, TimeUnit.SECONDS) } catch (e: Exception) { }
                pool.shutdownNow()
                for (b in trouvees) { vivantes[b] = true; if (!connues.containsKey(b)) connues[b] = "" }
            }
        }
        // PC dont la passerelle ne répond pas : on essaie les autres voies (portes Windows, puis nom Windows et balayage du réseau comme la page Réseau)
        val autres = HashMap<String, String>()   // ancienne adresse -> adresse où le PC répond
        val mortes = vivantes.filter { !it.value }.keys.toList()
        if (mortes.isNotEmpty()) {
            for (b in mortes) if (repondAutrement(hoteDe(b))) autres[b] = b
            val restes = mortes.filter { it !in autres }
            if (restes.isNotEmpty()) {
                val reseau = ReseauMaison(ctx)
                if (forcer || maintenant - dernierReseau > 600_000) { dernierReseau = maintenant; try { reseau.chercher() } catch (e: Throwable) { } }
                val hotesVivants = (vivantes.filter { it.value }.keys + autres.values).map { hoteDe(it) }.toSet()
                val candidats = try { reseau.connus().filter { it.genre == "pc" && it.ip !in hotesVivants && reseau.repond(it) } } catch (e: Throwable) { emptyList() }
                val pris = HashSet<String>()
                for (b in restes) {
                    val nom = noms[b] ?: connues[b] ?: ""
                    val a = candidats.firstOrNull { it.ip !in pris && memeSlot(nom, it.nom) } ?: continue
                    pris.add(a.ip)
                    autres[b] = "http://${a.ip}:$PORT"
                    if (nom.isEmpty()) noms[autres[b]!!] = a.nom
                }
            }
        }
        val liste = ArrayList<Pc>()
        val aGarder = LinkedHashMap<String, String>()
        for ((b, ok) in vivantes) {
            val nom = noms[b] ?: connues[b] ?: ""
            if (ok) { aGarder[b] = nom; liste.add(Pc(b, nom, versionDe(b), true, true)); continue }
            val ailleurs = autres[b]
            if (ailleurs != null) {
                // il répond sans passerelle : allumé (la passerelle n'est peut-être pas lancée, ou est une ancienne version)
                // on retient quand même l'adresse retrouvée : le PC a pu changer d'adresse
                aGarder[ailleurs] = nom
                if (ailleurs != b) noms[ailleurs] = nom
                liste.add(Pc(ailleurs, nom, versionDe(b), true, false))
            } else { aGarder[b] = nom; liste.add(Pc(b, nom, versionDe(b), false, false)) }
        }
        ecrireRetenues(aGarder)
        // connectées d'abord (ordre stable), puis les éteintes
        liste.sortBy { if (it.connecte) 0 else 1 }
        liste.firstOrNull { it.connecte && it.passerelleOk }?.let { adresse = it.base; version = it.version; prefs.edit().putString("passerelle", it.base).apply() }
        return liste
    }

    /** Passerelles déjà connues seulement, sans balayage du réseau (pour la veille en arrière-plan). Hors du fil de l'écran. */
    fun rapide(): List<Pc> {
        val connues = retenues()
        val manuelle = prefs.getString("passerelle_manuelle", null)
        if (!manuelle.isNullOrBlank()) {
            val b = if (manuelle.startsWith("http")) manuelle.trimEnd('/') else "http://$manuelle:$PORT"
            if (!connues.containsKey(b)) connues[b] = ""
        }
        val pool = Executors.newFixedThreadPool(4)
        val futurs = connues.keys.map { b -> b to pool.submit<Boolean> { repond(b, 2000) } }
        val liste = ArrayList<Pc>()
        for ((b, f) in futurs) {
            val ok = try { f.get() } catch (e: Exception) { false }
            val autrement = !ok && repondAutrement(hoteDe(b))
            liste.add(Pc(b, noms[b] ?: connues[b] ?: "", versionDe(b), ok || autrement, ok))
        }
        pool.shutdown()
        return liste
    }

    /** À appeler hors du fil de l'écran. Première passerelle qui répond (comme avant). */
    fun trouver(): String? {
        adresse?.let { if (repond(it, 1500)) return it }
        return toutes().firstOrNull { it.connecte }?.base
    }

    private fun prefixeReseau(): String? {
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION") val ip = wm.connectionInfo?.ipAddress ?: 0
            if (ip != 0) return "${ip and 0xff}.${ip shr 8 and 0xff}.${ip shr 16 and 0xff}"
        } catch (e: Exception) { }
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in ni.inetAddresses) {
                    if (a is Inet4Address && a.isSiteLocalAddress) {
                        val p = a.hostAddress?.split(".") ?: continue
                        if (p.size == 4) return "${p[0]}.${p[1]}.${p[2]}"
                    }
                }
            }
        } catch (e: Exception) { }
        return null
    }

    fun lienFichier(base: String, chemin: String) = "$base/fichier?chemin=" + Reseau.encode(chemin)
}
