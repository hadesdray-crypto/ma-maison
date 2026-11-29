package fr.hadesdray.entiti

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * État du mur d'écrans vu d'une tablette (le chef comme un écran en plus) : plan, mode, bureau partagé, horloge commune.
 * Le chef tient l'état unique du bureau ; chaque tablette le dessine localement (pas de flux vidéo d'écran).
 * Tout est modifié sur le fil de l'écran ; les messages arrivent de n'importe quel fil par recevoir().
 */
class Effet(val genre: String, val x: Double, val y: Double, val t0: Long, val vx: Double = 0.0, val vy: Double = 0.0)

class MurMoteur(val ctx: Context, var monId: String, @Volatile var estChef: Boolean) {
    private val ui = Handler(Looper.getMainLooper())
    val horloge = EstimHorloge()
    var plan: MutableList<EcranMur> = ArrayList()
    var marge = 8.0
    var mode = "rassembler"
    var bureau: Bureau? = null
    var sim: SimEco? = null
    private var simGraine = -1L
    var identifierJusqua = 0L
    var spectre: FloatArray? = null
    var spectreT = 0L
    @Volatile var lie = false          // écran en plus : liaison avec le chef établie
    var nomChef = ""
    /** Cette tablette est une bulle : reliée au chef mais pas encore glissée dans le grand écran. */
    @Volatile var estBulle = false
    /** Effets passagers du mur (vague d'intégration, détachement), datés avec l'horloge commune. */
    val effets = ArrayList<Effet>()
    /** Niveau d'allègement des effets sur cette tablette : 0 tout, 1 moins d'effets, 2 sans écosystème, 3 minimal. */
    @Volatile var qualiteEffets = 0
    /** Zoom partagé : échelle (1 = réel), tablette-ancre. */
    @Volatile var zoom = 1.0
    @Volatile var zoomAx = 0.0
    @Volatile var zoomAy = 0.0
    /** Tant que le doigt pince ici, les réponses du chef n'écrasent pas le zoom local (retour visuel immédiat). */
    @Volatile var zoomLocalJusqua = 0L
    /** Scène montrée sur tout le mur : « bureau » (fenêtres), « hublot », « circuit » ou « robot ». Décidée par le chef. */
    @Volatile var scene = "bureau"
    val hub = HublotEtat()
    val cir = CircuitEtat()
    val rob = RobotEtat()
    var surScene2: (() -> Unit)? = null
    fun zoomMin(): Double = VueMur.smin(plan)
    fun zoomCentre(): DoubleArray = VueMur.centre(boite(), zoom, zoomMin(), zoomAx, zoomAy)

    // abonnés (la vue) : fenêtres ouvertes/fermées/changées, fenêtres déplacées, plan changé
    var surScene: (() -> Unit)? = null
    var surGeom: (() -> Unit)? = null
    var surPlan: (() -> Unit)? = null
    // messages « de l'appli » (mode, quitter) traités par Mur
    var surApp: ((JSONObject) -> Unit)? = null

    fun maintenant(): Long = MurProto.maintenant() + (if (estChef) 0L else horloge.decalage)
    fun moi(): EcranMur? = plan.firstOrNull { it.id == monId }
    fun boite(): DoubleArray = MurGeo.boite(plan)
    fun pasCourant(): Long = Math.max(0L, (maintenant() - (bureau?.t0 ?: 0L)) * SimEco.PAS_PAR_S / 1000)

    fun recevoir(o: JSONObject) { ui.post { try { traiter(o) } catch (e: Throwable) { Log.i("MaisonMur", "message ignore : " + e) } } }

    private fun traiter(o: JSONObject) {
        when (o.optString("t")) {
            "ok" -> {
                Log.i("MaisonMur", "relie au chef, mode " + o.optString("mode") + (if (o.optBoolean("b")) ", en bulle" else ""))
                nomChef = o.optString("chef", ""); mode = o.optString("mode", mode); estBulle = o.optBoolean("b", false)
                surApp?.invoke(JSONObject().put("t", "ok").put("mode", if (estBulle) "bulle" else mode))
            }
            "mode" -> { Log.i("MaisonMur", "mode " + o.optString("m")); mode = o.optString("m", mode); surApp?.invoke(JSONObject().put("t", "mode").put("m", if (estBulle) "bulle" else mode)) }
            "quitter" -> surApp?.invoke(o)
            "reveil" -> surApp?.invoke(o)
            "maj" -> surApp?.invoke(o)
            "appli" -> surApp?.invoke(o)
            "plan" -> {
                Log.i("MaisonMur", "plan : " + (o.optJSONArray("ecrans")?.length() ?: 0) + " ecran(s)")
                val avant = boite()
                marge = o.optDouble("marge", marge)
                plan = MurGeo.planDepuisJson(o.optJSONArray("ecrans"))
                // chaque tablette garde une copie du plan : si le chef disparaît, le suivant reprend la même disposition
                try { ctx.getSharedPreferences("entiti", Context.MODE_PRIVATE).edit().putString("mur_plan", MurGeo.planVersJson(plan).toString()).putFloat("mur_marge", marge.toFloat()).apply() } catch (e: Throwable) { }
                val apres = boite()
                if (sim != null && (Math.abs(avant[0] - apres[0]) > 0.5 || Math.abs(avant[2] - apres[2]) > 0.5 || Math.abs(avant[1] - apres[1]) > 0.5 || Math.abs(avant[3] - apres[3]) > 0.5)) sim = creerSim()
                val moiE = moi()
                if (moiE != null && !estChef && moiE.detache != estBulle) {
                    estBulle = moiE.detache
                    Log.i("MaisonMur", if (estBulle) "cette tablette redevient une bulle" else "cette tablette est integree au grand ecran")
                    surApp?.invoke(JSONObject().put("t", "mode").put("m", if (estBulle) "bulle" else mode))
                }
                surPlan?.invoke()
            }
            "bl" -> {
                val e = plan.firstOrNull { it.id == o.optString("id") }
                if (e != null) { e.cx = o.optDouble("x", e.cx); e.cy = o.optDouble("y", e.cy) }
                surGeom?.invoke()
            }
            "fx" -> {
                effets.add(Effet(o.optString("k"), o.optDouble("x"), o.optDouble("y"), o.optLong("t0"), o.optDouble("vx"), o.optDouble("vy")))
                val now = maintenant()
                effets.removeAll { now - it.t0 > 5000 }
                surGeom?.invoke()
            }
            "vue" -> if (estChef || System.currentTimeMillis() >= zoomLocalJusqua) { Log.i("EntitiZoom", "vue reçue du chef : échelle " + String.format("%.2f", o.optDouble("s"))); zoom = o.optDouble("s", 1.0).coerceIn(0.03, 1.0); zoomAx = o.optDouble("ax"); zoomAy = o.optDouble("ay"); surGeom?.invoke() }
            "scene" -> {
                val n = o.optString("s", "bureau")
                Log.i("EntitiScene", "scène : " + n)
                scene = n; hub.depuisJson(o.optJSONObject("hub")); cir.depuisJson(o.optJSONObject("cir")); rob.depuisJson(o.optJSONObject("rob"))
                surScene2?.invoke()
            }
            "hub" -> { hub.recevoir(o, this); surGeom?.invoke() }
            "cir" -> { cir.recevoir(o, this); surGeom?.invoke() }
            "rob" -> { rob.recevoir(o, this); surGeom?.invoke() }
            "qualite" -> { qualiteEffets = o.optInt("niv", 0).coerceIn(0, 3); Log.i("MaisonMur", "qualite des effets : niveau " + qualiteEffets) }
            "bureau" -> {
                if (o.optBoolean("vide", false) || o.optJSONObject("b") == null) {
                    Log.i("MaisonMur", "bureau ferme")
                    bureau = null; sim = null; simGraine = -1
                } else {
                    val b = Bureau.depuisJson(o.getJSONObject("b"))
                    Log.i("MaisonMur", "bureau : " + b.fenetres.joinToString(",") { it.type + "#" + it.id })
                    bureau = b
                    if (!b.fond) { sim = null; simGraine = -1 }
                    else if (sim == null || simGraine != b.graine + b.t0) { sim = creerSim(); simGraine = b.graine + b.t0 }
                }
                surScene?.invoke()
            }
            "fen" -> {
                val b = bureau ?: return
                val l = o.optJSONArray("l") ?: return
                for (i in 0 until l.length()) {
                    val a = l.getJSONArray(i)
                    val f = b.parId(a.getInt(0)) ?: continue
                    f.x = a.getDouble(1); f.y = a.getDouble(2); f.w = a.getDouble(3); f.h = a.getDouble(4); f.z = a.getInt(5)
                }
                surGeom?.invoke()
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
        val g = bureau?.graine ?: 7L
        return SimEco(g, b[0], b[1], b[2], b[3], n)
    }

    /** Fait avancer l'écosystème jusqu'à l'instant commun. */
    fun avancerEco() { sim?.avancerJusque(pasCourant()) }
}
