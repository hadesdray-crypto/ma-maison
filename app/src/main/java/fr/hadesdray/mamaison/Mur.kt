package fr.hadesdray.mamaison

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Point d'entrée du mur d'écrans : rôle de la tablette (chef / écran en plus), liaison, bascule Rassembler / Séparer. */
object Mur {
    private fun prefs(c: Context) = c.getSharedPreferences("maison", Context.MODE_PRIVATE)

    fun role(c: Context): String = prefs(c).getString("mur_role", "") ?: ""
    /** « rassembler » : un seul grand écran ; « separer » : chaque tablette est une interface Ma Maison indépendante. */
    fun mode(c: Context): String = prefs(c).getString("mur_mode", "rassembler") ?: "rassembler"
    /** Cette tablette est un écran en plus actuellement séparé du mur : Ma Maison complète, mode salon. */
    fun separeIci(c: Context): Boolean = role(c) == "ecran" && mode(c) == "separer"

    @Volatile var moteur: MurMoteur? = null
    @Volatile var chef: MurChef? = null
    @Volatile var client: MurClient? = null
    private val ui = Handler(Looper.getMainLooper())

    fun idAppareil(c: Context): String {
        val p = prefs(c)
        p.getString("mur_id", null)?.let { return it }
        val id = UUID.randomUUID().toString().take(8)
        p.edit().putString("mur_id", id).apply()
        return id
    }

    fun nomAppareil(c: Context): String = prefs(c).getString("mur_nom", null) ?: (Build.MODEL ?: "Tablette")

    /** Taille réelle de l'écran en pixels et diagonale en pouces (xdpi si crédible, sinon la densité). */
    @Suppress("DEPRECATION")
    fun tailleReelle(c: Context, paysage: Boolean): Triple<Int, Int, Double> {
        val m = DisplayMetrics()
        val wm = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm.defaultDisplay.getRealMetrics(m)
        var w = m.widthPixels; var h = m.heightPixels
        if (paysage && w < h) { val t = w; w = h; h = t }
        var diag = Math.hypot(m.widthPixels / Math.max(1f, m.xdpi).toDouble(), m.heightPixels / Math.max(1f, m.ydpi).toDouble())
        if (diag < 3.0 || diag > 24.0) diag = Math.hypot(m.widthPixels.toDouble(), m.heightPixels.toDouble()) / (160.0 * m.density)
        diag = Math.round(diag * 10) / 10.0
        return Triple(w, h, diag)
    }

    /** Démarre ce qu'il faut selon le rôle (idempotent). */
    @Synchronized fun demarrer(c: Context) {
        val app = c.applicationContext
        when (role(app)) {
            "chef" -> if (chef == null) {
                val m = MurMoteur(app, "chef", true)
                moteur = m
                chef = MurChef(app, m).also { it.demarrer() }
            }
            "ecran" -> if (client == null) {
                val m = MurMoteur(app, idAppareil(app), false)
                moteur = m
                m.surApp = { o -> gererMessageApp(app, o) }
                val cl = MurClient(app, {
                    val t = tailleReelle(app, true)
                    JSONObject().put("t", "salut").put("id", idAppareil(app)).put("nom", nomAppareil(app))
                        .put("w", t.first).put("h", t.second).put("diag", t.third).put("v", 1)
                }, { o -> m.recevoir(o) }, { ok -> m.lie = ok }, m.horloge)
                client = cl
                cl.demarrer()
            }
        }
    }

    @Synchronized fun arreter() {
        try { chef?.arreter() } catch (e: Throwable) { }
        try { client?.arreter() } catch (e: Throwable) { }
        chef = null; client = null; moteur = null
    }

    /** Choix du rôle dans Réglages > Mur d'écrans : "chef", "ecran" ou "" (tablette hors du mur). */
    fun definirRole(c: Context, r: String) {
        val app = c.applicationContext
        arreter()
        prefs(app).edit().putString("mur_role", r).putString("mur_mode", "rassembler").apply()
        if (r.isNotEmpty()) demarrer(app)
    }

    // ----- écran en plus : ordres du chef -----

    private fun gererMessageApp(c: Context, o: JSONObject) {
        when (o.optString("t")) {
            "ok", "mode" -> appliquerMode(c, o.optString(if (o.optString("t") == "ok") "mode" else "m", "rassembler"))
            "quitter" -> quitterRole(c)
        }
    }

    fun appliquerMode(c: Context, m: String) {
        val p = prefs(c)
        val avant = p.getString("mur_mode", "rassembler")
        p.edit().putString("mur_mode", m).apply()
        if (m != avant) lancerSelonMode(c, m)
    }

    fun lancerSelonMode(c: Context, m: String) {
        val i = if (m == "separer") Intent(c, MainActivity::class.java).putExtra("separe", true)
        else Intent(c, EcranPlusActivity::class.java)
        try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)) } catch (e: Throwable) { }
    }

    /** L'écran en plus quitte son rôle (appui long caché ou ordre du chef) : retour à Ma Maison normale. */
    fun quitterRole(c: Context) {
        val app = c.applicationContext
        arreter()
        prefs(app).edit().putString("mur_role", "").putString("mur_mode", "rassembler").apply()
        try { app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("retourAccueil", true)) } catch (e: Throwable) { }
    }

    /** Demande au chef de basculer (depuis un écran en plus) ; le chef peut aussi l'appeler directement. */
    fun demander(m: String) {
        val ch = chef
        if (ch != null) { ui.post { ch.fixerMode(m) }; return }
        client?.envoyer(JSONObject().put("t", "demande").put("m", m))
    }

    /** Toucher ou lancer sur un écran : transmis au chef, qui décide pour tout le grand écran. */
    fun envoyerToucher(o: JSONObject) {
        val ch = chef
        if (ch != null) { ui.post { ch.toucher(o) }; return }
        client?.envoyer(o)
    }
}

/** Le chef : garde le plan, l'état des écrans, le contenu en cours ; tout ce qu'il décide est envoyé à tous (lui compris). */
class MurChef(private val ctx: Context, val moteur: MurMoteur) {
    private val prefs = ctx.getSharedPreferences("maison", Context.MODE_PRIVATE)
    private val ui = Handler(Looper.getMainLooper())
    val plan: MutableList<EcranMur> = ArrayList()
    var marge = prefs.getDouble("mur_marge", 8.0)
    var mode = prefs.getString("mur_mode_chef", "rassembler") ?: "rassembler"
        private set
    var scene: JSONObject? = null
        private set
    private var sidSuivant = 1
    private val journal = ArrayList<JSONObject>()
    var surChangement: (() -> Unit)? = null
    private val srv = MurServeur(ctx, Mur.nomAppareil(ctx),
        { l, o -> ui.post { message(l, o) } }, { l, o -> ui.post { arrivee(l, o) } }, { l -> ui.post { depart(l) } })

    private fun android.content.SharedPreferences.getDouble(k: String, d: Double): Double = getFloat(k, d.toFloat()).toDouble()

    fun demarrer() {
        val sauve = try { MurGeo.planDepuisJson(JSONArray(prefs.getString("mur_plan", "[]"))) } catch (e: Exception) { ArrayList() }
        plan.clear(); plan.addAll(sauve)
        majTailleChef(false)
        for (e in plan) e.connecte = e.id == "chef"
        moteur.mode = mode
        srv.demarrer()
        diffuserPlan()
    }

    fun arreter() { srv.arreter() }

    fun connectes(): Set<String> = srv.connectes()
    fun portTcp(): Int = srv.port

    fun ecranChef(): EcranMur = plan.first { it.id == "chef" }

    /** La taille de l'écran du chef peut changer (rotation) : le plan est mis à jour. */
    fun majTailleChef(diffuser: Boolean = true) {
        val t = Mur.tailleReelle(ctx, false)
        val e = plan.firstOrNull { it.id == "chef" }
        if (e == null) plan.add(0, EcranMur("chef", "Chef (" + Mur.nomAppareil(ctx) + ")", t.first, t.second, t.third, 0.0, 0.0, 0, true))
        else { e.wPx = t.first; e.hPx = t.second }
        if (diffuser) diffuserPlan()
    }

    private fun sauver() {
        prefs.edit().putString("mur_plan", MurGeo.planVersJson(plan).toString()).putFloat("mur_marge", marge.toFloat()).apply()
    }

    private fun marquer() { val c = srv.connectes(); for (e in plan) e.connecte = e.id == "chef" || c.contains(e.id) }

    private fun messagePlan(): JSONObject {
        marquer()
        return JSONObject().put("t", "plan").put("marge", marge).put("ecrans", MurGeo.planVersJson(plan))
    }

    fun diffuserPlan() {
        val m = messagePlan()
        moteur.recevoir(m)
        srv.diffuser(m)
        sauver()
        surChangement?.invoke()
    }

    private fun tous(o: JSONObject) { moteur.recevoir(o); srv.diffuser(o) }

    // ----- arrivées et départs -----

    private fun arrivee(l: LiaisonMur, s: JSONObject) {
        val id = s.optString("id")
        var e = plan.firstOrNull { it.id == id }
        if (e == null) {
            val droite = plan.maxOfOrNull { it.externe(marge)[2] } ?: 0.0
            e = EcranMur(id, s.optString("nom", "Tablette"), s.optInt("w", 1280), s.optInt("h", 800), s.optDouble("diag", 7.0), 0.0, 0.0, 0, true)
            e.cx = droite + 20.0 + e.largeurMm / 2 + marge
            e.cy = plan.firstOrNull { it.id == "chef" }?.cy ?: 0.0
            plan.add(e)
        } else {
            e.nom = s.optString("nom", e.nom); e.wPx = s.optInt("w", e.wPx); e.hPx = s.optInt("h", e.hPx)
        }
        e.connecte = true
        l.envoyer(JSONObject().put("t", "ok").put("chef", Mur.nomAppareil(ctx)).put("mode", mode))
        l.envoyer(messagePlan())
        scene?.let { sc ->
            l.envoyer(sc)
            if (sc.optString("k") == "eco" && journal.isNotEmpty()) {
                val a = JSONArray(); for (j in journal) a.put(j)
                l.envoyer(JSONObject().put("t", "evs").put("l", a))
            }
        }
        diffuserPlan()
    }

    private fun depart(l: LiaisonMur) { diffuserPlan() }

    private fun message(l: LiaisonMur, o: JSONObject) {
        when (o.optString("t")) {
            "toucher" -> toucher(o)
            "demande" -> fixerMode(o.optString("m"))
        }
    }

    // ----- bascule Rassembler / Séparer -----

    fun fixerMode(m: String) {
        if (m != "rassembler" && m != "separer") return
        mode = m
        prefs.edit().putString("mur_mode_chef", m).apply()
        if (m == "separer") arreterContenu()
        tous(JSONObject().put("t", "mode").put("m", m))
        surChangement?.invoke()
    }

    // ----- contenus -----

    private fun nouvelleScene(o: JSONObject) {
        o.put("t", "scene").put("sid", sidSuivant++)
        scene = o
        journal.clear()
        tous(o)
        surChangement?.invoke()
    }

    fun arreterContenu() {
        scene = null
        journal.clear()
        tous(JSONObject().put("t", "scene").put("k", "vide").put("sid", sidSuivant++))
        surChangement?.invoke()
    }

    fun lancerVideo(url: String, nom: String, sonTous: Boolean, remplir: Boolean) {
        nouvelleScene(JSONObject().put("k", "video").put("url", url).put("nom", nom).put("pos0", 0L)
            .put("t0", moteur.maintenant() + 2500).put("lecture", true).put("sonTous", sonTous).put("remplir", remplir))
    }

    fun lancerMusique(url: String, nom: String, sonTous: Boolean) {
        nouvelleScene(JSONObject().put("k", "musique").put("url", url).put("nom", nom).put("pos0", 0L)
            .put("t0", moteur.maintenant() + 2500).put("lecture", true).put("sonTous", sonTous))
    }

    fun lancerPhotos(urls: List<String>, remplir: Boolean) {
        val a = JSONArray(); for (u in urls.take(60)) a.put(u)
        nouvelleScene(JSONObject().put("k", "photos").put("urls", a).put("t0", moteur.maintenant() + 1500).put("iv", 10000L).put("remplir", remplir))
    }

    fun lancerEco() {
        nouvelleScene(JSONObject().put("k", "eco").put("t0", moteur.maintenant()).put("graine", System.currentTimeMillis() % 100000))
    }

    private fun majScene(f: (JSONObject) -> Unit) {
        val s = scene ?: return
        f(s)
        tous(s)
        surChangement?.invoke()
    }

    fun posActuelle(): Long {
        val s = scene ?: return 0
        val p = MurSynchro.posAttendue(s.optLong("pos0"), s.optLong("t0"), moteur.maintenant(), s.optBoolean("lecture", true))
        return Math.max(0L, p)
    }

    fun enLecture(): Boolean = scene?.optBoolean("lecture", true) ?: false

    fun basculerPause() {
        val k = scene?.optString("k") ?: return
        if (k != "video" && k != "musique") return
        val pos = posActuelle()
        val lecture = enLecture()
        majScene { it.put("pos0", pos).put("lecture", !lecture).put("t0", moteur.maintenant() + if (lecture) 0 else 400) }
    }

    fun deplacerLecture(deltaMs: Long) {
        val k = scene?.optString("k") ?: return
        if (k != "video" && k != "musique") return
        val pos = Math.max(0L, posActuelle() + deltaMs)
        val lecture = enLecture()
        majScene { it.put("pos0", pos).put("t0", moteur.maintenant() + if (lecture) 600 else 0) }
    }

    fun photoSuivante(delta: Int) {
        val s = scene ?: return
        if (s.optString("k") != "photos") return
        val iv = s.optLong("iv", 10000L)
        val k = Math.floorDiv(moteur.maintenant() - s.optLong("t0"), iv)
        majScene { it.put("t0", moteur.maintenant() - (k + delta) * iv) }
    }

    fun identifier() { tous(JSONObject().put("t", "id").put("on", true)) }

    fun spectre(b: FloatArray) {
        val a = JSONArray(); for (v in b) a.put((Math.round(v * 100) / 100.0))
        srv.diffuser(JSONObject().put("t", "spectre").put("b", a))
        moteur.recevoir(JSONObject().put("t", "spectre").put("b", a))
    }

    /** Un toucher sur un écran : « tap » (pause, photo suivante, remous) ou « lancer » (objet lancé dans l'écosystème). */
    fun toucher(o: JSONObject) {
        val s = scene ?: return
        when (s.optString("k")) {
            "eco" -> {
                val t0 = s.optLong("t0")
                val pas = Math.max(0L, (moteur.maintenant() - t0) * SimEco.PAS_PAR_S / 1000) + 8
                val ev = JSONObject().put("t", "ev").put("s", pas).put("k", if (o.optString("k") == "lancer") "lancer" else "toucher")
                    .put("x", o.optDouble("x")).put("y", o.optDouble("y")).put("vx", o.optDouble("vx", 0.0)).put("vy", o.optDouble("vy", 0.0))
                journal.add(ev)
                if (journal.size > 400) journal.removeAt(0)
                tous(ev)
            }
            "video", "musique" -> basculerPause()
            "photos" -> photoSuivante(1)
        }
    }

    // ----- plan -----

    fun deplacer(id: String, cx: Double, cy: Double) { plan.firstOrNull { it.id == id }?.let { it.cx = cx; it.cy = cy } }
    fun tourner(id: String) { plan.firstOrNull { it.id == id }?.let { it.rot = (it.rot + 90) % 360 }; diffuserPlan() }
    fun tailleReelle(id: String, diag: Double) { plan.firstOrNull { it.id == id }?.let { it.diag = diag.coerceIn(3.0, 32.0) }; diffuserPlan() }
    fun changerMarge(m: Double) { marge = m.coerceIn(0.0, 40.0); diffuserPlan() }
    fun retirer(id: String) { if (id != "chef") { plan.removeAll { it.id == id }; diffuserPlan() } }
    fun liberer(id: String) { if (id != "chef") { srv.envoyerA(id, JSONObject().put("t", "quitter")); plan.removeAll { it.id == id }; diffuserPlan() } }
}
