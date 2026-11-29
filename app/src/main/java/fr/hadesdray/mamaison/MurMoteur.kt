package fr.hadesdray.mamaison

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * État du mur d'écrans vu d'une tablette (le chef comme un écran en plus) : plan, mode, contenu en cours, horloge commune.
 * Tout est modifié sur le fil de l'écran ; les messages arrivent de n'importe quel fil par recevoir().
 */
class MurMoteur(val ctx: Context, var monId: String, val estChef: Boolean) {
    private val ui = Handler(Looper.getMainLooper())
    val horloge = EstimHorloge()
    var plan: MutableList<EcranMur> = ArrayList()
    var marge = 8.0
    var mode = "rassembler"
    var scene: JSONObject? = null
    var sid = 0
    var sim: SimEco? = null
    var identifierJusqua = 0L
    var spectre: FloatArray? = null
    var spectreT = 0L
    @Volatile var lie = false          // écran en plus : liaison avec le chef établie
    var nomChef = ""

    // abonnés (la vue) : scène nouvelle ou mise à jour, plan changé
    var surScene: (() -> Unit)? = null
    var surMaj: (() -> Unit)? = null
    var surPlan: (() -> Unit)? = null
    // messages « de l'appli » (mode, quitter) traités par Mur
    var surApp: ((JSONObject) -> Unit)? = null

    fun maintenant(): Long = MurProto.maintenant() + (if (estChef) 0L else horloge.decalage)
    fun moi(): EcranMur? = plan.firstOrNull { it.id == monId }
    fun boite(): DoubleArray = MurGeo.boite(plan)
    fun genre(): String = scene?.optString("k", "") ?: ""
    fun pasCourant(): Long {
        val t0 = scene?.optLong("t0", 0L) ?: 0L
        return Math.max(0L, (maintenant() - t0) * SimEco.PAS_PAR_S / 1000)
    }

    fun recevoir(o: JSONObject) { ui.post { try { traiter(o) } catch (e: Throwable) { } } }

    private fun traiter(o: JSONObject) {
        when (o.optString("t")) {
            "ok" -> { Log.i("MaisonMur", "relie au chef, mode " + o.optString("mode")); nomChef = o.optString("chef", ""); mode = o.optString("mode", mode); surApp?.invoke(o) }
            "mode" -> { Log.i("MaisonMur", "mode " + o.optString("m")); mode = o.optString("m", mode); surApp?.invoke(o) }
            "quitter" -> surApp?.invoke(o)
            "plan" -> {
                Log.i("MaisonMur", "plan : " + (o.optJSONArray("ecrans")?.length() ?: 0) + " ecran(s)")
                val avant = boite()
                marge = o.optDouble("marge", marge)
                plan = MurGeo.planDepuisJson(o.optJSONArray("ecrans"))
                val apres = boite()
                if (genre() == "eco" && (Math.abs(avant[0] - apres[0]) > 0.5 || Math.abs(avant[2] - apres[2]) > 0.5 || Math.abs(avant[1] - apres[1]) > 0.5 || Math.abs(avant[3] - apres[3]) > 0.5)) sim = creerSim()
                surPlan?.invoke()
            }
            "scene" -> {
                val nouveau = o.optInt("sid") != sid
                if (o.optString("k") == "vide") { scene = null; sim = null; sid = o.optInt("sid"); surScene?.invoke(); return }
                scene = o
                if (nouveau) {
                    sid = o.optInt("sid")
                    sim = if (o.optString("k") == "eco") creerSim() else null
                    surScene?.invoke()
                } else surMaj?.invoke()
            }
            "ev" -> sim?.ajouter(EvenementEco(o.optLong("s"), o.optString("k"), o.optDouble("x"), o.optDouble("y"), o.optDouble("vx"), o.optDouble("vy")))
            "evs" -> {
                val l = o.optJSONArray("l") ?: JSONArray()
                for (i in 0 until l.length()) {
                    val e = l.getJSONObject(i)
                    sim?.ajouter(EvenementEco(e.optLong("s"), e.optString("k"), e.optDouble("x"), e.optDouble("y"), e.optDouble("vx"), e.optDouble("vy")))
                }
            }
            "spectre" -> {
                val a = o.optJSONArray("b") ?: return
                spectre = FloatArray(a.length()) { a.optDouble(it).toFloat() }
                spectreT = maintenant()
            }
            "id" -> identifierJusqua = if (o.optBoolean("on", true)) System.currentTimeMillis() + 6000 else 0
        }
    }

    private fun creerSim(): SimEco {
        val b = boite()
        val aire = (b[2] - b[0]) * (b[3] - b[1])
        val n = (8 + aire / 6000.0).toInt().coerceIn(8, 28)
        return SimEco(scene?.optLong("graine", 7L) ?: 7L, b[0], b[1], b[2], b[3], n)
    }

    /** Fait avancer l'écosystème jusqu'à l'instant commun. */
    fun avancerEco() { sim?.avancerJusque(pasCourant()) }
}
