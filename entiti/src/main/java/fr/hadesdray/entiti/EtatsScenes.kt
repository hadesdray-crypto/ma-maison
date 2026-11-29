package fr.hadesdray.entiti

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/** Scènes que cette version laisse choisir (une étape de plus à chaque version publiée). */
object Scenes {
    val permises: Set<String> = setOf("bureau", "hublot", "circuit", "robot")
    fun ok(n: String) = permises.contains(n)
}

/** État partagé du mode Hublot (le chef décide, tout le monde reçoit). Les temps sont ceux de l'horloge commune du mur. */
class HublotEtat {
    @Volatile var theme = "sous-marin"      // « sous-marin » ou « espace »
    @Volatile var distance = 500.0          // distance du spectateur à l'écran, en mm
    @Volatile var profondeur = 0.3          // -1 : tout dans le ciel ; 0 : ligne d'eau au milieu ; 1 : tout au fond
    @Volatile var camId = ""                // tablette dont la caméra frontale suit la tête
    @Volatile var teteX = 0.0; @Volatile var teteY = 0.0; @Volatile var teteZ = 0.0
    @Volatile var teteT = 0L                // dernière position reçue (heure locale), 0 = pas de suivi
    val taps = ArrayList<DoubleArray>()     // touchers récents sur l'herbe : x, y (mm), instant commun (ms)
    // pêche
    @Volatile var pecheEtat = "repos"       // repos, lance, prise, rate
    @Volatile var pecheX0 = 0.0; @Volatile var pecheY0 = 0.0; @Volatile var pecheX1 = 0.0; @Volatile var pecheY1 = 0.0
    @Volatile var pecheT0 = 0L; @Volatile var pecheGraine = 0L; @Volatile var pecheEspece = 0; @Volatile var pecheT1 = 0L

    fun suiviActif(): Boolean = teteT != 0L && System.currentTimeMillis() - teteT < 1500

    fun versJson(): JSONObject = JSONObject().put("th", theme).put("d", distance).put("p", profondeur).put("cam", camId)
        .put("pe", pecheEtat).put("px0", pecheX0).put("py0", pecheY0).put("px1", pecheX1).put("py1", pecheY1)
        .put("pt0", pecheT0).put("pg", pecheGraine).put("pesp", pecheEspece).put("pt1", pecheT1)

    fun depuisJson(o: JSONObject?) {
        if (o == null) return
        theme = o.optString("th", theme); distance = o.optDouble("d", distance); profondeur = o.optDouble("p", profondeur); camId = o.optString("cam", camId)
        pecheEtat = o.optString("pe", pecheEtat)
        pecheX0 = o.optDouble("px0", pecheX0); pecheY0 = o.optDouble("py0", pecheY0); pecheX1 = o.optDouble("px1", pecheX1); pecheY1 = o.optDouble("py1", pecheY1)
        pecheT0 = o.optLong("pt0", pecheT0); pecheGraine = o.optLong("pg", pecheGraine); pecheEspece = o.optInt("pesp", pecheEspece); pecheT1 = o.optLong("pt1", pecheT1)
    }

    fun recevoir(o: JSONObject, m: MurMoteur) {
        when (o.optString("a")) {
            "etat" -> depuisJson(o)
            "tete" -> { teteX = o.optDouble("x"); teteY = o.optDouble("y"); teteZ = o.optDouble("z"); teteT = System.currentTimeMillis() }
            "tap" -> synchronized(taps) { taps.add(doubleArrayOf(o.optDouble("x"), o.optDouble("y"), o.optLong("ti").toDouble())); while (taps.size > 12) taps.removeAt(0) }
        }
    }

    companion object {
        /** Durée entre l'arrivée du flotteur et la touche (ms), et fenêtre pour ferrer (ms), d'après la graine du lancer. */
        fun delaiTouche(graine: Long): Long = 800L + 3000L + Math.floorMod(graine, 5000L)
        const val FENETRE_FERRAGE = 1600L
        val ESPECES = arrayOf("un gardon", "une perche", "une truite", "une carpe", "un brochet", "un poisson-chat", "une vieille botte", "un petit coffre", "une carpe koï")
        val TAILLES = intArrayOf(18, 24, 32, 55, 70, 40, 0, 0, 62)
    }
}

/** Mode Circuit : le chef est le cerveau au centre ; chaque autre tablette a un rôle (travail, mémoire, son) et des liens. */
class CircuitEtat {
    val roles = HashMap<String, String>()          // id -> « travail », « memoire » ou « son »
    val liens = ArrayList<Array<String>>()         // liaisons directes entre deux tablettes
    val travaux = HashMap<String, Long>()          // id -> nombres premiers comptés (travail partagé)
    @Volatile var totalPremiers = 0L
    @Volatile var tacheT0 = 0L
    val memoire = HashMap<String, String>()        // mémoire partagée (clé -> valeur)
    @Volatile var impulsion = 0L                   // dernier battement du circuit (instant commun)

    fun role(id: String) = roles[id] ?: "travail"

    fun versJson(): JSONObject {
        val r = JSONObject(); for ((k, v) in roles) r.put(k, v)
        val l = JSONArray(); for (x in liens) l.put(JSONArray().put(x[0]).put(x[1]))
        val t = JSONObject(); for ((k, v) in travaux) t.put(k, v)
        val me = JSONObject(); for ((k, v) in memoire) me.put(k, v)
        return JSONObject().put("r", r).put("l", l).put("t", t).put("tot", totalPremiers).put("t0", tacheT0).put("m", me).put("i", impulsion)
    }

    fun depuisJson(o: JSONObject?) {
        if (o == null) return
        roles.clear(); o.optJSONObject("r")?.let { r -> for (k in r.keys()) roles[k] = r.optString(k) }
        liens.clear(); o.optJSONArray("l")?.let { l -> for (i in 0 until l.length()) { val x = l.optJSONArray(i) ?: continue; liens.add(arrayOf(x.optString(0), x.optString(1))) } }
        travaux.clear(); o.optJSONObject("t")?.let { r -> for (k in r.keys()) travaux[k] = r.optLong(k) }
        totalPremiers = o.optLong("tot"); tacheT0 = o.optLong("t0")
        memoire.clear(); o.optJSONObject("m")?.let { r -> for (k in r.keys()) memoire[k] = r.optString(k) }
        impulsion = o.optLong("i")
    }

    fun recevoir(o: JSONObject, m: MurMoteur) {
        when (o.optString("a")) {
            "etat" -> depuisJson(o)
            "pouls" -> impulsion = o.optLong("ti")
            "tache" -> {
                // travail partagé : cette tablette compte les nombres premiers de sa tranche (si son rôle est « travail ») et répond au chef
                if (o.optString("id") != m.monId) return
                val a = o.optLong("a0"); val b = o.optLong("b0")
                Thread {
                    val n = Premiers.compter(a, b)
                    Log.i("EntitiCircuit", "travail fini sur cette tablette : " + n + " nombres premiers dans [" + a + ", " + b + "[")
                    val rep = JSONObject().put("t", "cir").put("a", "resultat").put("n", n).put("a0", a).put("b0", b)
                    val ch = Mur.chef
                    if (ch != null) ch.circuitResultat(m.monId, rep) else Mur.client?.envoyer(rep)
                }.apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
            }
        }
    }
}

/** Petit calcul réparti : compte les nombres premiers dans une tranche. */
object Premiers {
    fun compter(a: Long, b: Long): Long {
        var n = 0L
        var k = Math.max(2L, a)
        while (k < b) {
            var premier = true
            var d = 2L
            while (d * d <= k) { if (k % d == 0L) { premier = false; break }; d++ }
            if (premier) n++
            k++
        }
        return n
    }
}

/** Mode Robot : un personnage central ; certaines tablettes en sont un « morceau », les autres montrent l'environnement visuel. */
class RobotEtat {
    val roles = HashMap<String, String>()      // id -> « env » ou « morceau »
    @Volatile var regardX = 0.0; @Volatile var regardY = 0.0; @Volatile var regardT = 0L

    fun role(id: String) = roles[id] ?: ""

    fun versJson(): JSONObject { val r = JSONObject(); for ((k, v) in roles) r.put(k, v); return JSONObject().put("r", r) }
    fun depuisJson(o: JSONObject?) { if (o == null) return; roles.clear(); o.optJSONObject("r")?.let { r -> for (k in r.keys()) roles[k] = r.optString(k) } }

    fun recevoir(o: JSONObject, m: MurMoteur) {
        when (o.optString("a")) {
            "etat" -> depuisJson(o)
            "regard" -> { regardX = o.optDouble("x"); regardY = o.optDouble("y"); regardT = System.currentTimeMillis() }
            "propose" -> if (o.optString("id") == m.monId) Mur.proposerRole()
        }
    }
}
