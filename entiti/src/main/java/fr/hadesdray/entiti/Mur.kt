package fr.hadesdray.entiti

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
import kotlin.concurrent.thread

/** Point d'entrée du mur d'écrans : rôle de la tablette (chef / écran en plus), liaison, bascule Rassembler / Séparer. */
object Mur {
    private fun prefs(c: Context) = c.getSharedPreferences("entiti", Context.MODE_PRIVATE)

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

    /** Rôles : « auto » (la tablette trouve les autres et le chef est choisi tout seul), « chef » ou « ecran » (forcés), « » (hors du mur). */
    fun migrer(c: Context) {
        val p = prefs(c)
        if (p.getBoolean("mur_v12", false)) return
        val r = p.getString("mur_role", "") ?: ""
        val e = p.edit().putBoolean("mur_v12", true)
        if (r == "chef" || r == "ecran" || (r.isEmpty() && !p.getBoolean("mur_aucun", false))) e.putString("mur_role", "auto")
        e.apply()
    }

    /** Démarre ce qu'il faut selon le rôle (idempotent) : la réunion trouve les autres tablettes et désigne le chef. */
    @Synchronized fun demarrer(c: Context) {
        val app = c.applicationContext
        migrer(app)
        if (role(app).isNotEmpty()) Reunion.demarrer(app)
    }

    @Synchronized fun arreter() {
        Reunion.arreter()
        chef = null; client = null; moteur = null
    }

    /** Cette tablette est un écran en plus (pas le chef) du mur actuellement rassemblé. */
    fun estEcran(): Boolean = chef == null && client != null

    /** Le rôle réel a changé (chef <-> écran) : les pages ouvertes se mettent à jour. */
    @Volatile var surRole: (() -> Unit)? = null
    fun signalerRole() { ui.post { try { surRole?.invoke() } catch (e: Throwable) { } } }

    /** Choix du rôle : « auto », « chef », « ecran » ou « » (tablette hors du mur). */
    fun definirRole(c: Context, r: String) {
        val app = c.applicationContext
        if (role(app) == r && (r.isEmpty() || Reunion.enMarche)) return
        arreter()
        prefs(app).edit().putString("mur_role", r).putBoolean("mur_aucun", r.isEmpty()).putString("mur_mode", "rassembler").apply()
        if (r.isNotEmpty()) demarrer(app)
        LiaisonService.synchroniser(app)
        signalerRole()
    }

    // ----- écran en plus : ordres du chef -----

    fun gererMessageApp(c: Context, o: JSONObject) {
        when (o.optString("t")) {
            "ok", "mode" -> { appliquerMode(c, o.optString(if (o.optString("t") == "ok") "mode" else "m", "rassembler")); signalerRole() }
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
        val i = if (m == "separer") (c.packageManager.getLaunchIntentForPackage("fr.hadesdray.mamaison") ?: Intent(c, MainActivity::class.java).putExtra("separe", true))
        else Intent(c, EcranPlusActivity::class.java)
        try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)) } catch (e: Throwable) { }
    }

    /** L'écran en plus quitte son rôle (appui long caché ou ordre du chef) : retour à Ma Maison normale. */
    fun quitterRole(c: Context) {
        val app = c.applicationContext
        arreter()
        prefs(app).edit().putString("mur_role", "").putBoolean("mur_aucun", true).putString("mur_mode", "rassembler").apply()
        LiaisonService.synchroniser(app)
        try { app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("retourAccueil", true)) } catch (e: Throwable) { }
    }

    /** Demande au chef de basculer (depuis un écran en plus) ; le chef peut aussi l'appeler directement. */
    fun demander(m: String) {
        val ch = chef
        if (ch != null) { ui.post { ch.fixerMode(m) }; return }
        client?.envoyer(JSONObject().put("t", "demande").put("m", m))
    }

    /** Toucher sur n'importe quel écran : transmis au chef, qui tient l'état unique du bureau. */
    fun envoyerPointeur(o: JSONObject) {
        val ch = chef
        if (ch != null) { ch.pointeur(o); return }
        client?.envoyer(o)
    }
}

/**
 * Le chef : garde le plan et l'état unique du bureau (fenêtres, positions, lecture) ; tout ce qu'il décide est envoyé à tous (lui compris).
 * Les touchers de n'importe quel écran arrivent ici ; chaque tablette redessine le bureau localement.
 */
class MurChef(private val ctx: Context, val moteur: MurMoteur, private val srv: MurServeur) {
    private val prefs = ctx.getSharedPreferences("entiti", Context.MODE_PRIVATE)
    private val ui = Handler(Looper.getMainLooper())
    private val passerelle = Passerelle(ctx)
    val plan: MutableList<EcranMur> = ArrayList()
    var marge = prefs.getFloat("mur_marge", 8f).toDouble()
    var mode = moteur.mode
        private set
    var bureau: Bureau? = null
        private set
    /** Change à chaque ouverture du bureau (sert à savoir si l'affichage sur le chef a été masqué). */
    var numeroBureau = 0
        private set
    private val journal = ArrayList<JSONObject>()
    private val piles = HashMap<Int, ArrayList<String>>()
    private val avantPlein = HashMap<Int, DoubleArray>()
    var surChangement: (() -> Unit)? = null
    val monId: String = Mur.idAppareil(ctx)
    @Volatile private var vivant = false

    /** Le chef reprend le plan connu (le sien, ou le dernier reçu de l'ancien chef : chaque tablette en garde une copie). */
    fun demarrer() {
        vivant = true
        val sauve: MutableList<EcranMur> = if (moteur.plan.isNotEmpty()) ArrayList(moteur.plan)
            else try { MurGeo.planDepuisJson(JSONArray(prefs.getString("mur_plan", "[]"))) } catch (e: Exception) { ArrayList() }
        plan.clear(); plan.addAll(sauve.filter { it.id != "chef" })
        majTailleChef(false)
        for (e in plan) e.connecte = e.id == monId
        moteur.mode = mode
        srv.surMessage = { l, o -> ui.post { if (vivant) message(l, o) } }
        srv.surArrivee = { l, o -> ui.post { if (vivant) arrivee(l, o) } }
        srv.surDepart = { _ -> ui.post { if (vivant) diffuserPlan() } }
        srv.accepte = true
        diffuserPlan()
        if (mode == "rassembler") ouvrirBureau()
    }

    /** Le chef cède sa place (une tablette plus puissante arrive) : les écrans en plus se reconnectent au nouveau chef. */
    fun arreter() {
        vivant = false
        srv.accepte = false
        srv.surMessage = { _, _ -> }; srv.surArrivee = { _, _ -> }; srv.surDepart = { }
        srv.fermerLiaisons()
        surChangement = null
    }

    fun connectes(): Set<String> = srv.connectes()
    fun portTcp(): Int = srv.port

    /** La taille de l'écran du chef peut changer (rotation) : le plan est mis à jour. */
    fun majTailleChef(diffuser: Boolean = true) {
        val t = Mur.tailleReelle(ctx, false)
        val e = plan.firstOrNull { it.id == monId }
        if (e == null) {
            val droite = plan.maxOfOrNull { it.externe(marge)[2] }
            val n = EcranMur(monId, Mur.nomAppareil(ctx), t.first, t.second, t.third, 0.0, 0.0, 0, true)
            if (droite != null) { n.cx = droite + 20.0 + n.largeurMm / 2 + marge }
            plan.add(0, n)
        } else { e.nom = Mur.nomAppareil(ctx); e.wPx = t.first; e.hPx = t.second }
        if (diffuser) diffuserPlan()
    }

    private fun sauver() {
        prefs.edit().putString("mur_plan", MurGeo.planVersJson(plan).toString()).putFloat("mur_marge", marge.toFloat()).apply()
    }

    private fun marquer() { val c = srv.connectes(); for (e in plan) e.connecte = e.id == monId || c.contains(e.id) }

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
    private fun box(): DoubleArray = MurGeo.boite(plan)

    // ----- arrivées et départs -----

    private fun arrivee(l: LiaisonMur, s: JSONObject) {
        val id = s.optString("id")
        var e = plan.firstOrNull { it.id == id }
        if (e == null) {
            val droite = plan.maxOfOrNull { it.externe(marge)[2] } ?: 0.0
            e = EcranMur(id, s.optString("nom", "Tablette"), s.optInt("w", 1280), s.optInt("h", 800), s.optDouble("diag", 7.0), 0.0, 0.0, 0, true)
            e.cx = droite + 20.0 + e.largeurMm / 2 + marge
            e.cy = plan.firstOrNull { it.id == monId }?.cy ?: 0.0
            plan.add(e)
        } else {
            e.nom = s.optString("nom", e.nom); e.wPx = s.optInt("w", e.wPx); e.hPx = s.optInt("h", e.hPx)
        }
        e.connecte = true
        l.envoyer(JSONObject().put("t", "ok").put("chef", Mur.nomAppareil(ctx)).put("mode", mode).put("cid", monId))
        l.envoyer(messagePlan())
        bureau?.let { b ->
            l.envoyer(JSONObject().put("t", "bureau").put("b", b.versJson()))
            if (b.fond && journal.isNotEmpty()) {
                val a = JSONArray(); for (j in journal) a.put(j)
                l.envoyer(JSONObject().put("t", "evs").put("l", a))
            }
        }
        diffuserPlan()
    }

    private fun message(l: LiaisonMur, o: JSONObject) {
        when (o.optString("t")) {
            "toucher" -> pointeur(o)
            "demande" -> fixerMode(o.optString("m"))
        }
    }

    // ----- bascule Rassembler / Séparer -----

    fun fixerMode(m: String) {
        if (m != "rassembler" && m != "separer") return
        mode = m
        prefs.edit().putString("mur_mode_chef", m).apply()
        if (m == "separer") { fermerBureau(); ouvrirMaMaison() } else if (bureau == null) ouvrirBureau()
        tous(JSONObject().put("t", "mode").put("m", m))
        surChangement?.invoke()
    }

    // ----- le bureau -----

    private fun diffuserBureau() {
        val b = bureau ?: return
        tous(JSONObject().put("t", "bureau").put("b", b.versJson()))
        surChangement?.invoke()
    }

    /** Ouvre un bureau neuf : fond vivant et fenêtre d'accueil. */
    fun ouvrirBureau() {
        val b = Bureau()
        b.graine = System.currentTimeMillis() % 100000
        b.t0 = moteur.maintenant()
        bureau = b
        numeroBureau++
        journal.clear(); piles.clear(); avantPlein.clear()
        creer("accueil")
        diffuserBureau()
    }

    fun reinitialiserBureau() { if (mode == "rassembler") { ouvrirBureau() } }

    private fun fermerBureau() {
        bureau = null
        journal.clear()
        tous(JSONObject().put("t", "bureau").put("vide", true))
        surChangement?.invoke()
    }

    private fun titreDe(type: String) = when (type) {
        "accueil" -> "Ma Maison"; "nav" -> "Fichiers du PC"; "video" -> "Vidéo"; "photos" -> "Photos"; "musique" -> "Musique"; "flux" -> "Écran distant"
        "horloge" -> "Horloge"; else -> "Aide"
    }

    /** Crée la fenêtre (ou la ramène devant s'il y en a déjà une de ce type). */
    private fun creer(type: String): Fenetre {
        val b = bureau!!
        b.parType(type)?.let { b.surLeDessus(it); return it }
        val g = MurBureau.gabarit(type, box())
        val f = Fenetre(b.suivant++, type, g[0], g[1], g[2], g[3], b.zMax() + 1)
        f.titre = titreDe(type)
        b.fenetres.add(f)
        return f
    }

    private fun fermerFenetre(f: Fenetre) {
        bureau?.fenetres?.remove(f)
        piles.remove(f.id); avantPlein.remove(f.id)
    }

    fun ouvrirFenetre(type: String) { if (bureau == null) return; creer(type); diffuserBureau() }

    fun basculerFond() { bureau?.let { it.fond = !it.fond; diffuserBureau() } }

    fun lancerEco() { bureau?.let { it.fond = true; diffuserBureau() } }

    fun fermerMedias() {
        val b = bureau ?: return
        b.fenetres.removeAll { it.type == "video" || it.type == "photos" || it.type == "musique" }
        diffuserBureau()
    }

    fun lancerVideo(url: String, nom: String, sonTous: Boolean, remplir: Boolean) {
        if (bureau == null) return
        bureau!!.fenetres.removeAll { it.type == "video" }
        val f = creer("video")
        f.titre = "Vidéo : $nom"; f.url = url; f.pos0 = 0L; f.t0 = moteur.maintenant() + 2500; f.lecture = true; f.sonTous = sonTous; f.remplir = remplir
        diffuserBureau()
    }

    fun lancerMusique(url: String, nom: String, sonTous: Boolean) {
        if (bureau == null) return
        bureau!!.fenetres.removeAll { it.type == "musique" }
        val f = creer("musique")
        f.titre = "Musique : $nom"; f.url = url; f.pos0 = 0L; f.t0 = moteur.maintenant() + 2500; f.lecture = true; f.sonTous = sonTous
        diffuserBureau()
    }

    /** Écran d'un PC (ou caméra, flux d'images sur le réseau) : une fenêtre de plus ; chaque tablette lit le flux elle-même. */
    fun ouvrirFlux(url: String, nom: String) {
        val b = bureau ?: return
        b.parType2("flux", url)?.let { b.surLeDessus(it); diffuserBureau(); return }
        val g = MurBureau.gabarit("flux", box())
        val f = Fenetre(b.suivant++, "flux", g[0], g[1], g[2], g[3], b.zMax() + 1)
        f.titre = nom; f.url = url; f.remplir = false
        b.fenetres.add(f)
        diffuserBureau()
    }

    fun lancerPhotos(urls: List<String>, remplir: Boolean) {
        if (bureau == null) return
        bureau!!.fenetres.removeAll { it.type == "photos" }
        val f = creer("photos")
        f.titre = "Photos"; f.urls = urls.take(60); f.t0 = moteur.maintenant() + 1500; f.iv = 10000L; f.remplir = remplir
        diffuserBureau()
    }

    private fun mediaLecture(): Fenetre? = bureau?.let { b -> b.parType("video") ?: b.parType("musique") }

    fun posActuelle(): Long {
        val f = mediaLecture() ?: return 0
        return Math.max(0L, MurSynchro.posAttendue(f.pos0, f.t0, moteur.maintenant(), f.lecture))
    }

    fun enLecture(): Boolean = mediaLecture()?.lecture ?: false
    fun typeMedia(): String = mediaLecture()?.type ?: ""
    fun titreMedia(): String = mediaLecture()?.titre ?: ""

    fun basculerPause() {
        val f = mediaLecture() ?: return
        val pos = posActuelle()
        val lecture = f.lecture
        f.pos0 = pos; f.lecture = !lecture; f.t0 = moteur.maintenant() + (if (lecture) 0 else 400)
        diffuserBureau()
    }

    fun deplacerLecture(deltaMs: Long) {
        val f = mediaLecture() ?: return
        f.pos0 = Math.max(0L, posActuelle() + deltaMs)
        f.t0 = moteur.maintenant() + (if (f.lecture) 600 else 0)
        diffuserBureau()
    }

    fun photoSuivante(delta: Int) {
        val f = bureau?.parType("photos") ?: return
        val k = Math.floorDiv(moteur.maintenant() - f.t0, f.iv)
        f.t0 = moteur.maintenant() - (k + delta) * f.iv
        diffuserBureau()
    }

    fun identifier() { tous(JSONObject().put("t", "id").put("on", true)) }

    fun spectre(b: FloatArray) {
        val a = JSONArray(); for (v in b) a.put((Math.round(v * 100) / 100.0))
        val m = JSONObject().put("t", "spectre").put("b", a)
        srv.diffuser(m)
        moteur.recevoir(m)
    }

    // ----- toucher : n'importe quel écran, un seul état -----

    private var glisse: Fenetre? = null
    private var zoneG = ""
    private var offX = 0.0
    private var offY = 0.0
    private var dep0x = 0.0
    private var dep0y = 0.0
    private var bouge = false
    private var dernierEnvoi = 0L
    private val echant = ArrayList<DoubleArray>()

    private fun deplacable(f: Fenetre) = f.type == "video" || f.type == "photos" || f.type == "musique" || f.type == "aide" || f.type == "horloge" || f.type == "flux"

    private fun envoyerGeom(f: Fenetre) {
        val m = JSONObject().put("t", "fen").put("l", JSONArray().put(f.geometrieJson()))
        srv.diffuser(m); moteur.recevoir(m)
    }

    private fun evenement(genre: String, x: Double, y: Double, vx: Double, vy: Double) {
        val b = bureau ?: return
        if (!b.fond) return
        val pas = Math.max(0L, (moteur.maintenant() - b.t0) * SimEco.PAS_PAR_S / 1000) + 8
        val ev = JSONObject().put("t", "ev").put("s", pas).put("k", genre).put("x", x).put("y", y).put("vx", vx).put("vy", vy)
        journal.add(ev)
        if (journal.size > 400) journal.removeAt(0)
        tous(ev)
    }

    /** Un toucher : « d » (appui), « m » (déplacement), « u » (relâché), en mm dans le repère du mur. */
    fun pointeur(o: JSONObject) {
        val b = bureau ?: return
        val x = o.optDouble("x"); val y = o.optDouble("y")
        val now = moteur.maintenant()
        when (o.optString("k")) {
            "d" -> {
                echant.clear(); echant.add(doubleArrayOf(x, y, now.toDouble()))
                dep0x = x; dep0y = y; bouge = false
                val h = b.toucher(x, y)
                if (h == null) { glisse = null; zoneG = "fond" }
                else {
                    val f = h.first
                    if (f.z != b.zMax()) b.surLeDessus(f)
                    glisse = f; zoneG = h.second
                    if (zoneG == "redim") { offX = f.x + f.w - x; offY = f.y + f.h - y } else { offX = x - f.x; offY = y - f.y }
                    diffuserBureau()
                }
            }
            "m" -> {
                echant.add(doubleArrayOf(x, y, now.toDouble())); if (echant.size > 6) echant.removeAt(0)
                if (!bouge && Math.hypot(x - dep0x, y - dep0y) > 8.0) bouge = true
                val f = glisse ?: return
                if (!bouge) return
                var change = false
                if (zoneG == "titre" || (zoneG == "corps" && deplacable(f))) { f.x = x - offX; f.y = y - offY; MurBureau.limiter(f, box()); change = true }
                else if (zoneG == "redim") { f.w = x + offX - f.x; f.h = y + offY - f.y; MurBureau.limiter(f, box()); change = true }
                if (change && now - dernierEnvoi > 25) { dernierEnvoi = now; envoyerGeom(f) }
            }
            "u" -> {
                val f = glisse
                glisse = null
                if (f == null) {
                    if (!bouge) evenement("toucher", x, y, 0.0, 0.0)
                    else if (echant.size >= 2) {
                        val a = echant.first(); val c = echant.last()
                        val dt = (c[2] - a[2]) / 1000.0
                        if (dt > 0.005) {
                            val vx = (c[0] - a[0]) / dt; val vy = (c[1] - a[1]) / dt
                            if (Math.hypot(vx, vy) > 150) evenement("lancer", c[0], c[1], vx.coerceIn(-900.0, 900.0), vy.coerceIn(-900.0, 900.0))
                        }
                    }
                } else if (bouge) {
                    if (zoneG == "titre" || zoneG == "redim" || (zoneG == "corps" && deplacable(f))) diffuserBureau()
                } else action(f, zoneG, x, y)
            }
        }
    }

    private fun action(f: Fenetre, zone: String, x: Double, y: Double) {
        when (zone) {
            "fermer" -> { fermerFenetre(f); diffuserBureau() }
            "aide" -> { creer("aide"); diffuserBureau() }
            "plein" -> {
                val avant = avantPlein.remove(f.id)
                if (avant != null) { f.x = avant[0]; f.y = avant[1]; f.w = avant[2]; f.h = avant[3] }
                else {
                    avantPlein[f.id] = doubleArrayOf(f.x, f.y, f.w, f.h)
                    val bx = box(); f.x = bx[0]; f.y = bx[1]; f.w = bx[2] - bx[0]; f.h = bx[3] - bx[1]
                }
                diffuserBureau()
            }
            "corps" -> when (f.type) {
                "accueil" -> tuile(MurBureau.tuile(f, x, y))
                "nav" -> nav(f, MurBureau.cibleNav(f, x, y))
                "video", "musique" -> basculerPause()
                "photos" -> photoSuivante(1)
                else -> diffuserBureau()
            }
        }
    }

    private fun tuile(n: Int) {
        when (n) {
            0 -> ouvrirNav("videos")
            1 -> ouvrirNav("photos")
            2 -> ouvrirNav("musique")
            3 -> basculerFond()
            4 -> ouvrirFenetre("horloge")
            5 -> ouvrirMaMaison()
            6 -> fixerMode("separer")
            7 -> identifier()
            8 -> ouvrirFenetre("aide")
        }
    }

    /** « Ma Maison complète » : l'appli Ma Maison (autonome) s'ouvre sur cette tablette ; Entiti reste relié au mur. */
    fun ouvrirMaMaison() {
        val i = ctx.packageManager.getLaunchIntentForPackage("fr.hadesdray.mamaison")
        if (i == null) { ui.post { android.widget.Toast.makeText(ctx, "Ma Maison n'est pas installée sur cette tablette.", android.widget.Toast.LENGTH_LONG).show() }; return }
        try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Throwable) { }
    }

    // ----- navigateur de fichiers du PC (disques, dossiers, fichiers) -----

    fun ouvrirNav(rubrique: String) {
        if (bureau == null) return
        val f = creer("nav")
        f.rubrique = rubrique
        f.titre = when (rubrique) { "videos" -> "Vidéos du PC"; "photos" -> "Photos du PC"; else -> "Musique du PC" }
        piles[f.id] = ArrayList()
        charger(f, null)
    }

    private fun nav(f: Fenetre, cible: String?) {
        val pile = piles.getOrPut(f.id) { ArrayList() }
        when {
            cible == null -> diffuserBureau()
            cible == "retour" -> { if (pile.isNotEmpty()) pile.removeAt(pile.size - 1); charger(f, pile.lastOrNull()) }
            cible == "prec" -> { if (f.page > 0) f.page--; diffuserBureau() }
            cible == "suiv" -> { if ((f.page + 1) * MurBureau.lignesParPage(f) < f.entrees.size) f.page++; diffuserBureau() }
            cible.startsWith("ligne:") -> {
                val e = f.entrees.getOrNull(cible.substring(6).toIntOrNull() ?: -1) ?: return
                if (e.dossier && e.chemin.isNotEmpty()) { pile.add(e.chemin); charger(f, e.chemin) }
                else if (!e.dossier && e.lien.isNotEmpty()) ouvrirFichier(f, e)
            }
        }
    }

    private fun ouvrirFichier(f: Fenetre, e: Entree) {
        val sonTous = prefs.getBoolean("mur_son_tous", false)
        when (f.rubrique) {
            "videos" -> lancerVideo(e.lien, e.nom, sonTous, prefs.getBoolean("mur_remplir", false))
            "musique" -> lancerMusique(e.lien, e.nom, sonTous)
            else -> {
                val fichiers = f.entrees.filter { !it.dossier && it.lien.isNotEmpty() }
                val i = fichiers.indexOf(e).coerceAtLeast(0)
                lancerPhotos((fichiers.drop(i) + fichiers.take(i)).map { it.lien }, prefs.getBoolean("mur_remplir_photos", true))
            }
        }
    }

    private fun charger(f: Fenetre, chemin: String?) {
        f.attente = true; f.info = ""; f.page = 0; f.chemin = chemin ?: ""
        diffuserBureau()
        val rubrique = f.rubrique
        thread {
            val liste = ArrayList<Entree>()
            var info = ""
            try {
                val base = passerelle.trouver()
                if (base == null) info = "PC de la maison introuvable (allumé ? même Wi-Fi ?)"
                else if (chemin == null) {
                    val t = Reseau.lire("$base/racines?type=$rubrique", 25000)
                    val tab = JSONObject(t ?: "{}").optJSONArray("racines")
                    if (tab != null) for (i in 0 until tab.length()) {
                        val o = tab.getJSONObject(i)
                        val ok = o.optBoolean("connecte", true)
                        liste.add(Entree(o.optString("nom") + (if (ok) "" else " (non connecté)"), ok, if (ok) o.optString("chemin") else "", ""))
                    }
                } else {
                    val t = Reseau.lire("$base/liste?type=$rubrique&chemin=" + Reseau.encode(chemin), 20000)
                    val o = JSONObject(t ?: "{}")
                    val ds = o.optJSONArray("dossiers"); val fs = o.optJSONArray("fichiers")
                    if (ds != null) for (i in 0 until ds.length()) { val d = ds.getJSONObject(i); liste.add(Entree(d.optString("nom"), true, d.optString("chemin"), "")) }
                    if (fs != null) for (i in 0 until fs.length()) { val d = fs.getJSONObject(i); liste.add(Entree(d.optString("nom"), false, d.optString("chemin"), passerelle.lienFichier(base, d.optString("chemin")))) }
                }
            } catch (e: Throwable) { info = "Lecture impossible" }
            ui.post {
                f.entrees = liste; f.attente = false; f.info = info
                if (bureau?.parId(f.id) != null) diffuserBureau()
            }
        }
    }

    // ----- plan -----

    fun deplacer(id: String, cx: Double, cy: Double) { plan.firstOrNull { it.id == id }?.let { it.cx = cx; it.cy = cy } }
    fun tourner(id: String) { plan.firstOrNull { it.id == id }?.let { it.rot = (it.rot + 90) % 360 }; diffuserPlan() }
    fun tailleReelle(id: String, diag: Double) { plan.firstOrNull { it.id == id }?.let { it.diag = diag.coerceIn(3.0, 32.0) }; diffuserPlan() }
    fun changerMarge(m: Double) { marge = m.coerceIn(0.0, 40.0); diffuserPlan() }
    fun retirer(id: String) { if (id != monId) { plan.removeAll { it.id == id }; diffuserPlan() } }
    fun liberer(id: String) { if (id != monId) { srv.envoyerA(id, JSONObject().put("t", "quitter")); plan.removeAll { it.id == id }; diffuserPlan() } }
}
