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
import java.util.concurrent.ConcurrentHashMap
import android.util.Log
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
        // 1.5.1 : une tablette déjà « Toujours chef » commande sans place sur le mur (une seule fois ; réglable ensuite)
        if (!p.getBoolean("mur_v151", false)) {
            val e0 = p.edit().putBoolean("mur_v151", true)
            if (p.getString("mur_role", "") == "chef" && !p.contains("mur_chef_sans_place")) e0.putBoolean("mur_chef_sans_place", true)
            e0.apply()
        }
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
            "reveil" -> reveiller(c)
            "appli" -> AppliHote.ordre(c, o)
        }
    }

    fun appliquerMode(c: Context, m: String) {
        val p = prefs(c)
        val avant = p.getString("mur_mode", "rassembler")
        p.edit().putString("mur_mode", m).apply()
        if (m != avant) lancerSelonMode(c, m)
    }

    fun lancerSelonMode(c: Context, m: String) {
        val i = if (m == "bulle") Intent(c, MainActivity::class.java)
        else if (m == "separer") (c.packageManager.getLaunchIntentForPackage("fr.hadesdray.mamaison") ?: Intent(c, MainActivity::class.java).putExtra("separe", true))
        else Intent(c, EcranPlusActivity::class.java)
        ouvrirDepuisFond(c, i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    /**
     * Ouvre une page même si Entiti est en veille. Depuis Android 10, une appli en fond ne peut plus ouvrir une page directement :
     * une notification « plein écran » prend alors le relais (elle allume l'écran et ouvre la page).
     */
    fun ouvrirDepuisFond(c: Context, i: Intent) {
        try { c.startActivity(i) } catch (e: Throwable) { }
        if (Build.VERSION.SDK_INT >= 29) try {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            nm.createNotificationChannel(android.app.NotificationChannel("reveil", "Ouverture du grand écran", android.app.NotificationManager.IMPORTANCE_HIGH))
            val pi = android.app.PendingIntent.getActivity(c, 7, i, android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
            val n = android.app.Notification.Builder(c, "reveil").setContentTitle("Entiti").setContentText("Ouverture du grand écran")
                .setSmallIcon(R.mipmap.ic_launcher).setContentIntent(pi).setFullScreenIntent(pi, true).setAutoCancel(true).build()
            nm.notify(8, n)
            ui.postDelayed({ try { nm.cancel(8) } catch (e: Throwable) { } }, 8000)
        } catch (e: Throwable) { }
    }

    // ----- réveil : ouvrir Entiti sur une tablette l'ouvre sur toutes -----

    @Volatile var dernierReveil = 0L
    @Volatile var reveilSuspenduJusqua = 0L
    fun reveilSuspendu(): Boolean = System.currentTimeMillis() < reveilSuspenduJusqua
    fun suspendreReveil(ms: Long) { reveilSuspenduJusqua = System.currentTimeMillis() + ms }

    /** Appelée quand Entiti s'ouvre ici : le chef prévient toutes les tablettes (pas plus d'une fois toutes les 20 secondes). */
    fun annoncerOuverture(c: Context) {
        val app = c.applicationContext
        if (role(app).isEmpty() || !prefs(app).getBoolean("mur_reveil", true) || reveilSuspendu()) return
        val now = System.currentTimeMillis()
        if (now - dernierReveil < 20000) return
        dernierReveil = now
        val ch = chef
        if (ch != null) ui.post { ch.reveil() } else client?.envoyer(JSONObject().put("t", "reveil"))
    }

    /** Une tablette en veille reçoit « réveil » du chef : elle ouvre la page qui correspond à son état (grand écran, Ma Maison, bulle). */
    private fun reveiller(c: Context) {
        if (!prefs(c).getBoolean("mur_reveil", true) || reveilSuspendu()) return
        val m = moteur
        Journal.ajouter("Réveil demandé par le chef")
        lancerSelonMode(c, if (m?.estBulle == true) "bulle" else mode(c))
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
        if (ch != null) { o.put("src", ch.monId); ch.pointeur(o); return }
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
        srv.surDepart = { l -> ui.post { if (vivant) { diffuserPlan(); appliHoteParti(l.id) } } }
        srv.accepte = true
        diffuserPlan()
        if (mode == "rassembler") ouvrirBureau()
        ui.removeCallbacks(veille)
        ui.postDelayed(veille, 2000)
        Journal.ajouter("Cette tablette est le chef du grand écran")
    }

    /** Le chef cède sa place (une tablette plus puissante arrive) : les écrans en plus se reconnectent au nouveau chef. */
    fun arreter() {
        vivant = false
        ui.removeCallbacks(veille)
        srv.accepte = false
        srv.surMessage = { _, _ -> }; srv.surArrivee = { _, _ -> }; srv.surDepart = { }
        srv.fermerLiaisons()
        surChangement = null
    }

    fun connectes(): Set<String> = srv.connectes()
    fun portTcp(): Int = srv.port

    /** La taille de l'écran du chef peut changer (rotation) : le plan est mis à jour. */
    fun majTailleChef(diffuser: Boolean = true) {
        // chef « pilote » : sans place sur le mur (écran cassé ou éteint), il commande seulement
        if (prefs.getBoolean("mur_chef_sans_place", false)) {
            plan.removeAll { it.id == monId }
            if (diffuser) diffuserPlan()
            return
        }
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

    private fun marquer() {
        val c = srv.connectes()
        for (e in plan) e.connecte = e.id == monId || c.contains(e.id)
        plan.removeAll { it.detache && !it.connecte }   // une bulle qui n'est plus là disparaît
    }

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
            // tablette jamais vue : elle rejoint tout de suite le grand écran, à droite de la dernière, sans rien toucher
            val bx = box()
            e = EcranMur(id, s.optString("nom", "Tablette"), s.optInt("w", 1280), s.optInt("h", 800), s.optDouble("diag", 7.0), 0.0, 0.0, 0, true)
            e.detache = true
            plan.add(e)
            integrerArrivee(e, bx)
            Journal.ajouter("Nouvelle tablette : " + e.nom + " (intégrée au grand écran, à droite)")
        } else {
            e.nom = s.optString("nom", e.nom); e.wPx = s.optInt("w", e.wPx); e.hPx = s.optInt("h", e.hPx)
            if (e.detache) { integrerArrivee(e, box()); Journal.ajouter("Tablette revenue : " + e.nom + " (intégrée au grand écran)") }
            else Journal.ajouter("Tablette revenue : " + e.nom + " (reprend sa place)")
        }
        e.connecte = true
        l.envoyer(JSONObject().put("t", "ok").put("chef", Mur.nomAppareil(ctx)).put("mode", mode).put("cid", monId).put("b", e.detache))
        l.envoyer(messagePlan())
        l.envoyer(JSONObject().put("t", "vue").put("s", moteur.zoom).put("ax", moteur.zoomAx).put("ay", moteur.zoomAy))
        bureau?.let { b ->
            l.envoyer(JSONObject().put("t", "bureau").put("b", b.versJson()))
            if (b.fond && journal.isNotEmpty()) {
                val a = JSONArray(); for (j in journal) a.put(j)
                l.envoyer(JSONObject().put("t", "evs").put("l", a))
            }
        }
        // une tablette faible (puissance basse) ou qui a déjà peiné démarre avec des effets allégés
        if (niveaux[id] == null) niveaux[id] = Math.max(prefs.getInt("mur_niv_$id", 0), if ((Reunion.voisins[id]?.score ?: 9999) < 900) 1 else 0)
        l.envoyer(JSONObject().put("t", "qualite").put("niv", niveau(id)))
        diffuserPlan()
    }

    /** Toute tablette qui arrive rejoint le mur toute seule : placée à droite du dernier écran, l'écosystème s'étend aussitôt. */
    private fun integrerArrivee(e: EcranMur, bx: DoubleArray) {
        MurGeo.integrer(e, plan, bx[2] + 1.0, (bx[1] + bx[3]) / 2, marge)
        fx("vague", e.cx, e.cy)
    }

    /** La bulle attend près du bord droit du grand écran, sous les autres bulles. */
    private fun placerBulle(e: EcranMur) {
        val rang = plan.count { it.detache && it.connecte && it.id != e.id }
        val p = MurGeo.placeBulle(box(), rang, e.rayonBulle())
        e.cx = p[0]; e.cy = p[1]
    }

    private fun message(l: LiaisonMur, o: JSONObject) {
        when (o.optString("t")) {
            "toucher" -> { o.put("src", l.id); pointeur(o) }
            "zoom" -> { Log.i("EntitiZoom", "zoom demandé par " + l.id + (if (o.optBoolean("f")) " (final)" else "")); fixerZoom(o.optDouble("s", 1.0), o.optDouble("ax"), o.optDouble("ay")) }
            "menu" -> menuSur(l.id)
            "appli" -> appliMessage(l.id, o)
            "demande" -> fixerMode(o.optString("m"))
            "sante" -> { o.put("_t", moteur.maintenant()); sante[l.id] = o }
            "reveil" -> reveil()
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
        fixerZoom(1.0, 0.0, 0.0)
        creer("accueil")
        diffuserBureau()
    }

    /** Essais : pose la fenêtre d'appli à une place précise du mur (x, y en mm ; w = largeur, 0 = inchangée). */
    fun poserAppliEssai(x: Double, y: Double, w: Double) {
        val f = bureau?.parType("appli") ?: return
        if (w > 0) { val a = MurAppli.aspect(f); f.w = w; f.h = w / a + MurBureau.BARRE }
        f.x = x; f.y = y
        diffuserBureau()
        verifierProposition(f)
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
        "horloge" -> "Horloge"; "appli" -> "Appli"; "applis" -> "Applis"; else -> "Aide"
    }

    /** Crée la fenêtre (ou la ramène devant s'il y en a déjà une de ce type). */
    private fun creer(type: String): Fenetre {
        val b = bureau!!
        b.parType(type)?.let { b.surLeDessus(it); return it }
        val g = MurBureau.gabarit(type, box())
        val f = Fenetre(b.suivant++, type, g[0], g[1], g[2], g[3], b.zMax() + 1)
        f.titre = titreDe(type)
        b.fenetres.add(f)
        // ce qui s'ouvre reste entièrement visible : centré sur une tablette, loin des bords et des jointures
        if (type == "accueil" || type == "nav" || type == "applis" || type == "aide" || type == "horloge") tabletteCentrale()?.let { poserEntier(f, it) }
        return f
    }

    /** La tablette connectée la plus proche du centre du mur. */
    fun tabletteCentrale(): EcranMur? {
        val bx = box(); val cx = (bx[0] + bx[2]) / 2; val cy = (bx[1] + bx[3]) / 2
        return plan.filter { !it.detache && it.connecte }.minByOrNull { Math.hypot(it.cx - cx, it.cy - cy) }
    }

    /** Pose la fenêtre entière au centre d'une tablette (part de la tablette occupée au plus), sans jamais toucher les bords ni les jointures. */
    fun poserEntier(f: Fenetre, t: EcranMur, part: Double = 0.84) {
        val a = t.actif()
        val aw = a[2] - a[0]; val ah = a[3] - a[1]
        val k = Math.min(1.0, Math.min(aw * part / Math.max(1.0, f.w), ah * part / Math.max(1.0, f.h)))
        f.w = f.w * k; f.h = f.h * k
        f.x = (a[0] + a[2]) / 2 - f.w / 2; f.y = (a[1] + a[3]) / 2 - f.h / 2
    }

    /** Demande « menu » depuis le bouton ≡ d'une tablette : l'accueil Ma Maison vient entier sur cette tablette. */
    fun menuSur(id: String) {
        val b = bureau ?: return
        val t = plan.firstOrNull { it.id == id && !it.detache } ?: tabletteCentrale() ?: return
        val f = creer("accueil")
        poserEntier(f, t)
        b.surLeDessus(f)
        Log.i("EntitiGeste", "menu ≡ de " + t.nom + " : l'accueil vient sur cette tablette")
        fixerZoom(1.0, 0.0, 0.0)
        diffuserBureau()
    }

    private fun fermerFenetre(f: Fenetre) {
        bureau?.fenetres?.remove(f)
        piles.remove(f.id); avantPlein.remove(f.id); propose.remove(f.id)
        if (f.type == "appli") versTablette(f.hote, JSONObject().put("t", "appli").put("a", "arreter").put("retour", false))
    }

    fun ouvrirFenetre(type: String) { if (bureau == null) return; creer(type); diffuserBureau() }

    fun basculerFond() { bureau?.let { it.fond = !it.fond; diffuserBureau() } }

    fun lancerEco() { bureau?.let { it.fond = true; diffuserBureau() } }

    fun fermerMedias() {
        val b = bureau ?: return
        b.fenetres.removeAll { it.type == "video" || it.type == "photos" || it.type == "musique" }
        diffuserBureau()
    }

    /** Le chef montre aussi sa part du mur : si Entiti n'est pas devant sur cette tablette, il passe devant (au plus une fois toutes les 15 s). */
    private var dernierMontrer = 0L
    fun montrerSurChef() {
        if (!prefs.getBoolean("mur_chef_affiche", true) || prefs.getBoolean("mur_chef_sans_place", false) || mode != "rassembler") return
        if (PremierPlan.compte > 0 || AppliHote.fenCourante >= 0) return
        val t = System.currentTimeMillis()
        if (t - dernierMontrer < 15000) return
        dernierMontrer = t
        Log.i("MaisonMur", "le chef passe devant pour montrer sa part du mur")
        Mur.ouvrirDepuisFond(ctx, Intent(ctx, MainActivity::class.java).putExtra("montrer", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    fun lancerVideo(url: String, nom: String, sonTous: Boolean, remplir: Boolean) {
        if (bureau == null) return
        montrerSurChef()
        bureau!!.fenetres.removeAll { it.type == "video" }
        val f = creer("video")
        f.titre = "Vidéo : $nom"; f.url = url; f.pos0 = 0L; f.t0 = moteur.maintenant() + 2500; f.lecture = true; f.sonTous = sonTous; f.remplir = remplir
        diffuserBureau()
    }

    fun lancerMusique(url: String, nom: String, sonTous: Boolean) {
        if (bureau == null) return
        montrerSurChef()
        bureau!!.fenetres.removeAll { it.type == "musique" }
        val f = creer("musique")
        f.titre = "Musique : $nom"; f.url = url; f.pos0 = 0L; f.t0 = moteur.maintenant() + 2500; f.lecture = true; f.sonTous = sonTous
        diffuserBureau()
    }

    /** Écran d'un PC (ou caméra, flux d'images sur le réseau) : une fenêtre de plus ; chaque tablette lit le flux elle-même. */
    fun ouvrirFlux(url: String, nom: String) {
        val b = bureau ?: return
        montrerSurChef()
        b.parType2("flux", url)?.let { b.surLeDessus(it); diffuserBureau(); return }
        val g = MurBureau.gabarit("flux", box())
        val f = Fenetre(b.suivant++, "flux", g[0], g[1], g[2], g[3], b.zMax() + 1)
        f.titre = nom; f.url = url; f.remplir = false
        b.fenetres.add(f)
        diffuserBureau()
    }

    fun lancerPhotos(urls: List<String>, remplir: Boolean) {
        if (bureau == null) return
        montrerSurChef()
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

    /** Réveil à distance : toutes les tablettes reliées ouvrent Entiti (grand écran, Ma Maison ou bulle selon leur état). */
    fun reveil() {
        srv.diffuser(JSONObject().put("t", "reveil"))
        Journal.ajouter("Réveil envoyé à toutes les tablettes")
    }

    fun spectre(b: FloatArray) {
        val a = JSONArray(); for (v in b) a.put((Math.round(v * 100) / 100.0))
        val m = JSONObject().put("t", "spectre").put("b", a)
        srv.diffuser(m)
        moteur.recevoir(m)
    }

    // ----- toucher : n'importe quel écran, un seul état -----

    private var glisse: Fenetre? = null
    private var bulleG: EcranMur? = null
    private var zoneG = ""
    private var offX = 0.0
    private var offY = 0.0
    private var dep0x = 0.0
    private var dep0y = 0.0
    private var bouge = false
    private var dernierEnvoi = 0L
    private val echant = ArrayList<DoubleArray>()
    // fenêtre d'appli : geste en cours (envoyé à la tablette hôte au relâchement), saisie par appui long, relais d'une tablette à l'autre
    private var appliG: Fenetre? = null
    private var saisie = false
    private val gestePts = ArrayList<DoubleArray>()
    private var srcG = ""
    private var tsG = 0L
    private var arriveeG = 0L
    private var dernierX = 0.0
    private var dernierY = 0.0
    private var srcCourant = ""
    private var relaisJusqua = 0L
    private var relaisSrc = ""
    private var relaisX = 0.0
    private var relaisY = 0.0
    private var inertie: Runnable? = null
    private val doubleTap = DetecteurDoubleTap()
    private var tapEnAttente: Runnable? = null
    private val propose = HashMap<Int, String>()
    private val appuiLong = Runnable { saisirAppli() }
    private val finRelais = Runnable { val f = glisse; if (f != null && relaisJusqua > 0) finirGlisse(f) }

    private fun deplacable(f: Fenetre) = f.type == "video" || f.type == "photos" || f.type == "musique" || f.type == "aide" || f.type == "horloge" || f.type == "flux"

    /** Le toucher en cours déplace-t-il (ou redimensionne-t-il) cette fenêtre ? */
    private fun peutBouger(f: Fenetre) = zoneG == "titre" || zoneG == "redim" || (zoneG == "corps" && (deplacable(f) || saisie))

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

    /** Vitesse du doigt (mm/s) d'après les derniers points ; nulle si le doigt s'est arrêté avant de se lever. */
    private fun vitesse(now: Long): DoubleArray? {
        if (echant.size < 2) return null
        val a = echant.first(); val c = echant.last()
        if (now - c[2] > 120) return null
        val dt = Math.max(0.03, (c[2] - a[2]) / 1000.0)   // messages groupés par un réseau lent : on ne perd pas le geste
        return doubleArrayOf((c[0] - a[0]) / dt, (c[1] - a[1]) / dt)
    }

    private fun dtGeste(src: String, ts: Long, now: Long): Double =
        (if (ts > 0 && src == srcG && tsG > 0) ts - tsG else now - arriveeG).toDouble()

    /** Zoom partagé : le chef garde l'échelle et l'ancre, tout le monde les reçoit. */
    fun fixerZoom(s: Double, ax: Double, ay: Double) {
        val mn = moteur.zoomMin()
        val v = VueMur.aimanter((if (s.isNaN()) 1.0 else s).coerceIn(mn, 1.0))
        Log.i("EntitiZoom", "chef : échelle " + String.format("%.2f", v) + " diffusée à tous (minimum " + String.format("%.2f", mn) + ")")
        val m = JSONObject().put("t", "vue").put("s", v).put("ax", if (ax.isNaN()) 0.0 else ax).put("ay", if (ay.isNaN()) 0.0 else ay)
        moteur.recevoir(m); srv.diffuser(m)
    }

    /** Un toucher : « d » (appui), « m » (déplacement), « u » (relâché), en mm dans le repère du mur. */
    fun pointeur(o: JSONObject) {
        val b = bureau ?: return
        val x = o.optDouble("x"); val y = o.optDouble("y")
        val now = moteur.maintenant()
        val src = o.optString("src", monId)
        val ts = o.optLong("ts", 0L)
        dernierX = x; dernierY = y
        srcCourant = src
        // pincement : le doigt posé d'abord est annulé sans rien déclencher
        if (o.optString("k") == "c") {
            ui.removeCallbacks(appuiLong)
            glisse = null; bulleG = null; appliG = null; saisie = false; gestePts.clear(); relaisJusqua = 0L
            return
        }
        // zoom arrière : l'extérieur du mur est noir et inerte
        if (moteur.zoom < 0.999 && !VueMur.dansLeMur(box(), x, y) && glisse == null && bulleG == null && appliG == null && o.optString("k") == "d") return
        when (o.optString("k")) {
            "d" -> {
                inertie?.let { ui.removeCallbacks(it); inertie = null; envoyerBureauSansTrace() }
                ui.removeCallbacks(appuiLong)
                // relais : un doigt qui passe d'une tablette à l'autre reprend la fenêtre qu'il tenait
                val tenue = glisse
                if (tenue != null && relaisJusqua > 0) {
                    ui.removeCallbacks(finRelais)
                    if (relaisJusqua > now && src != relaisSrc && Math.hypot(x - relaisX, y - relaisY) < 90.0) {
                        relaisJusqua = 0L
                        bouge = true; srcG = src; tsG = ts; arriveeG = now
                        echant.clear(); echant.add(doubleArrayOf(x, y, now.toDouble()))
                        return
                    }
                    finirGlisse(tenue)
                }
                echant.clear(); echant.add(doubleArrayOf(x, y, now.toDouble()))
                dep0x = x; dep0y = y; bouge = false; saisie = false; appliG = null; gestePts.clear()
                srcG = src; tsG = ts; arriveeG = now
                val bu = plan.lastOrNull { it.detache && it.connecte && Math.hypot(x - it.cx, y - it.cy) <= it.rayonBulle() * 1.4 + 4 }
                if (bu != null) { bulleG = bu; offX = bu.cx - x; offY = bu.cy - y; glisse = null; zoneG = "bulle"; return }
                bulleG = null
                val h = b.toucher(x, y)
                if (h == null) { glisse = null; zoneG = "fond" }
                else {
                    val f = h.first
                    if (f.z != b.zMax()) b.surLeDessus(f)
                    glisse = f; zoneG = h.second
                    if (zoneG == "redim") { offX = f.x + f.w - x; offY = f.y + f.h - y } else { offX = x - f.x; offY = y - f.y }
                    if (f.type == "appli" && zoneG == "corps") {
                        val uv = MurAppli.versImage(f, x, y)
                        if (uv == null) saisie = true   // bandes noires autour de l'image : on attrape la fenêtre
                        else { appliG = f; gestePts.add(doubleArrayOf(uv[0], uv[1], 0.0)); ui.postDelayed(appuiLong, 450) }
                    }
                    diffuserBureau()
                }
            }
            "m" -> {
                echant.add(doubleArrayOf(x, y, now.toDouble())); if (echant.size > 6) echant.removeAt(0)
                if (!bouge && Math.hypot(x - dep0x, y - dep0y) > 8.0) { bouge = true; ui.removeCallbacks(appuiLong) }
                val bg = bulleG
                if (bg != null) {
                    if (bouge) {
                        val bx = box()
                        bg.cx = (x + offX).coerceIn(bx[0], bx[2]); bg.cy = (y + offY).coerceIn(bx[1], bx[3])
                        if (now - dernierEnvoi > 25) { dernierEnvoi = now; tous(JSONObject().put("t", "bl").put("id", bg.id).put("x", bg.cx).put("y", bg.cy)) }
                    }
                    return
                }
                val ag = appliG
                if (ag != null) {
                    if (gestePts.size < 600) { val uv = MurAppli.versImageBorne(ag, x, y); gestePts.add(doubleArrayOf(uv[0], uv[1], dtGeste(src, ts, now))) }
                    return
                }
                val f = glisse ?: return
                if (!bouge) return
                var change = false
                if (zoneG == "titre" || (zoneG == "corps" && (deplacable(f) || saisie))) { f.x = x - offX; f.y = y - offY; MurBureau.limiter(f, box()); change = true }
                else if (zoneG == "redim") { f.w = x + offX - f.x; f.h = y + offY - f.y; MurBureau.limiter(f, box()); change = true }
                if (change && now - dernierEnvoi > 25) { dernierEnvoi = now; envoyerGeom(f) }
            }
            "u" -> {
                ui.removeCallbacks(appuiLong)
                val bg = bulleG
                if (bg != null) {
                    bulleG = null
                    // lâchée : la bulle fusionne avec le bord le plus proche ; un simple toucher l'envoie sur le bord droit
                    if (bouge) integrer(bg, bg.cx, bg.cy) else integrer(bg, box()[2] + 1.0, bg.cy)
                    return
                }
                val ag = appliG
                if (ag != null) {
                    appliG = null; glisse = null
                    val uv = MurAppli.versImageBorne(ag, x, y)
                    gestePts.add(doubleArrayOf(uv[0], uv[1], dtGeste(src, ts, now)))
                    val pts = ArrayList(gestePts); gestePts.clear()
                    if (!bouge) tapAppli(ag, x, y, pts) else envoyerGeste(ag, pts)
                    return
                }
                val f = glisse
                if (f == null) {
                    if (!bouge && doubleTap.tapote(-2, x, y, now)) {
                        Log.i("EntitiZoom", "double toucher sur le fond : retour à la vue normale")
                        Journal.ajouter("Double toucher sur le fond : zoom remis à 1")
                        fixerZoom(1.0, 0.0, 0.0)
                    } else if (!bouge) evenement("toucher", x, y, 0.0, 0.0)
                    else if (echant.size >= 2) {
                        val a = echant.first(); val c = echant.last()
                        val dt = Math.max(0.03, (c[2] - a[2]) / 1000.0)
                        val vx = (c[0] - a[0]) / dt; val vy = (c[1] - a[1]) / dt
                        if (Math.hypot(vx, vy) > 150) evenement("lancer", c[0], c[1], vx.coerceIn(-900.0, 900.0), vy.coerceIn(-900.0, 900.0))
                    }
                } else if (bouge) {
                    if (peutBouger(f)) {
                        val v = vitesse(now)
                        if (v != null && Math.hypot(v[0], v[1]) > 250.0) finirGlisse(f)
                        else {
                            // doigt lent : il traverse peut-être le cadre vers la tablette voisine, on attend son arrivée un instant
                            relaisJusqua = now + 500L; relaisSrc = src; relaisX = x; relaisY = y
                            ui.postDelayed(finRelais, 500L)
                        }
                    } else glisse = null
                } else {
                    glisse = null
                    if (saisie) saisie = false
                    else if (zoneG != "fermer" && zoneG != "plein" && zoneG != "aide" && doubleTap.tapote(f.id, x, y, now)) doubleToucherFenetre(f)
                    else action(f, zoneG, x, y)
                }
            }
        }
    }

    /** Fin d'un glisser de fenêtre : position finale pour tous, puis lancer si le geste était rapide, sinon proposition « Ouvrir ici ». */
    private fun finirGlisse(f: Fenetre) {
        val v = vitesse(moteur.maintenant())
        val rapide = relaisJusqua == 0L && v != null && Math.hypot(v[0], v[1]) > 250.0 && zoneG != "redim"
        relaisJusqua = 0L
        glisse = null; saisie = false
        diffuserBureau()
        if (rapide && v != null) lancerInertie(f, v[0].coerceIn(-1600.0, 1600.0), v[1].coerceIn(-1600.0, 1600.0)) else verifierProposition(f)
    }

    private fun envoyerBureauSansTrace() { if (bureau != null) diffuserBureau() }

    /** Lancer d'un geste rapide : la fenêtre continue sur sa lancée, ralentit, s'arrête contre le bord du mur. */
    private fun lancerInertie(f: Fenetre, vx: Double, vy: Double) {
        val etat = Inertie(vx, vy)
        var dernier = moteur.maintenant()
        val r = object : Runnable {
            override fun run() {
                if (!vivant || bureau?.parId(f.id) == null) { inertie = null; return }
                val t = moteur.maintenant()
                val dt = Math.min(0.1, Math.max(0.0, (t - dernier) / 1000.0)); dernier = t
                val d = etat.pas(dt)
                val vise = doubleArrayOf(f.x + d[0], f.y + d[1])
                f.x = vise[0]; f.y = vise[1]
                MurBureau.limiter(f, box())
                if (Math.abs(f.x - vise[0]) > 0.01) etat.vx = 0.0
                if (Math.abs(f.y - vise[1]) > 0.01) etat.vy = 0.0
                envoyerGeom(f)
                if (etat.fini) { inertie = null; diffuserBureau(); verifierProposition(f) } else ui.postDelayed(this, 33)
            }
        }
        inertie = r
        ui.post(r)
    }

    /** Fenêtre d'appli posée entièrement sur une autre tablette que son hôte : cette tablette propose « Ouvrir l'appli ici » (si elle l'a). */
    private fun verifierProposition(f: Fenetre) {
        if (f.type != "appli") return
        val t = MurAppli.tabletteEntiere(f, plan)
        if (t == null) { propose.remove(f.id); return }
        if (t == f.hote || propose[f.id] == t) return
        propose[f.id] = t
        Journal.ajouter("Appli « " + f.titre + " » glissée sur une autre tablette : proposition « Ouvrir ici »")
        versTablette(t, JSONObject().put("t", "appli").put("a", "proposer").put("pkg", f.pkg).put("nom", f.titre).put("fen", f.id))
    }

    // ----- fenêtre d'appli : saisie, tapotements, gestes, messages -----

    private fun saisirAppli() {
        val f = appliG ?: return
        if (bouge) return
        appliG = null; gestePts.clear(); saisie = true
        offX = dernierX - f.x; offY = dernierY - f.y
        dep0x = dernierX; dep0y = dernierY; bouge = false
        fx("saisie", dernierX, dernierY)
    }

    /** Un tapotement n'est transmis à l'appli qu'après un court délai : un deuxième tapotement veut dire « plein écran natif ». */
    private fun tapAppli(f: Fenetre, x: Double, y: Double, pts: List<DoubleArray>) {
        val now = moteur.maintenant()
        if (doubleTap.tapote(f.id, x, y, now)) {
            tapEnAttente?.let { ui.removeCallbacks(it) }
            tapEnAttente = null
            versTabletteTouchee(f)
            return
        }
        tapEnAttente?.let { ui.removeCallbacks(it); it.run() }
        val r = object : Runnable { override fun run() { if (tapEnAttente === this) tapEnAttente = null; envoyerGeste(f, pts) } }
        tapEnAttente = r
        ui.postDelayed(r, 280L)
    }

    private fun envoyerGeste(f: Fenetre, pts: List<DoubleArray>) {
        val a = JSONArray()
        for (p in pts) a.put(JSONArray().put(p[0]).put(p[1]).put(p[2].toLong()))
        versTablette(f.hote, JSONObject().put("t", "appli").put("a", "geste").put("fen", f.id).put("p", a))
    }

    /** Ordre à une tablette (ou à soi-même si c'est le chef). */
    fun versTablette(id: String, o: JSONObject) {
        if (id == monId) ui.post { AppliHote.ordre(ctx, o) } else srv.envoyerA(id, o)
    }

    /**
     * Double toucher sur une appli : elle vient sur la tablette touchée, au format de cette tablette. Si l'appli est installée là,
     * elle y tourne en natif (la tablette répond « ici ») ; sinon la fenêtre reste, ajustée à l'écran de la tablette.
     */
    /** Double toucher sur une fenêtre autre qu'une appli : elle se pose, entière, sur la tablette touchée. */
    private fun doubleToucherFenetre(f: Fenetre) {
        val t = plan.firstOrNull { it.id == srcCourant && !it.detache } ?: return
        Log.i("EntitiZoom", "double toucher sur « " + f.titre + " » : posée sur " + t.nom)
        fixerZoom(1.0, 0.0, 0.0)
        val a = t.actif()
        f.w = Math.max(60.0, (a[2] - a[0]) * 0.96); f.h = Math.max(45.0, (a[3] - a[1]) * 0.96)
        f.x = (a[0] + a[2]) / 2 - f.w / 2; f.y = (a[1] + a[3]) / 2 - f.h / 2
        bureau?.surLeDessus(f)
        Journal.ajouter("Fenêtre « " + f.titre + " » posée sur " + t.nom + " (double toucher)")
        diffuserBureau()
    }

    private fun versTabletteTouchee(f: Fenetre) {
        Log.i("EntitiZoom", "double toucher sur l'appli « " + f.titre + " » depuis " + srcCourant)
        val t = plan.firstOrNull { it.id == srcCourant && !it.detache }
        if (t == null || t.id == f.hote) { pleinNatif(f); return }
        fixerZoom(1.0, 0.0, 0.0)
        val a = t.actif()
        val aw = a[2] - a[0]; val ah = a[3] - a[1]
        val asp = MurAppli.aspect(f)
        var cw = Math.min(aw, (ah - MurBureau.BARRE) * asp)
        val ch = cw / asp
        f.w = cw; f.h = ch + MurBureau.BARRE
        f.x = (a[0] + a[2]) / 2 - f.w / 2; f.y = (a[1] + a[3]) / 2 - f.h / 2
        bureau?.surLeDessus(f)
        propose.remove(f.id)
        diffuserBureau()
        Journal.ajouter("Appli « " + f.titre + " » amenée sur " + t.nom + " (double toucher)")
        versTablette(t.id, JSONObject().put("t", "appli").put("a", "proposer").put("auto", true).put("pkg", f.pkg).put("nom", f.titre).put("fen", f.id))
    }

    private fun pleinNatif(f: Fenetre) {
        versTablette(f.hote, JSONObject().put("t", "appli").put("a", "natif").put("pkg", f.pkg))
        Journal.ajouter("Appli « " + f.titre + " » : retour au plein écran natif")
        fermerFenetre(f)
        diffuserBureau()
    }

    /** Lance une appli installée sur la tablette `hote` : sa fenêtre apparaît sur le mur (une seule fenêtre d'appli à la fois). */
    fun lancerAppli(hote: String, pkg: String, nom: String) {
        val b = bureau ?: return
        b.parType("appli")?.let { fermerFenetre(it) }
        val h = plan.firstOrNull { it.id == hote }
        val aspect = if (h != null && h.hPx > 0) h.wPx.toDouble() / h.hPx else 1.6
        val g = MurAppli.gabarit(box(), aspect)
        val f = Fenetre(b.suivant++, "appli", g[0], g[1], g[2], g[3], b.zMax() + 1)
        f.titre = nom; f.hote = hote; f.pkg = pkg
        f.vw = h?.wPx ?: 0; f.vh = h?.hPx ?: 0
        b.fenetres.add(f)
        Journal.ajouter("Appli « $nom » ouverte dans une fenêtre du mur (tourne sur " + (h?.nom ?: "une tablette") + ")")
        diffuserBureau()
        versTablette(hote, JSONObject().put("t", "appli").put("a", "lancer").put("pkg", pkg).put("nom", nom).put("fen", f.id))
    }

    /** Liste des applis installées sur la tablette `hote`, dans une fenêtre du mur. */
    fun ouvrirApplis(hote: String) {
        val b = bureau ?: return
        b.parType("applis")?.let { fermerFenetre(it) }
        val g = MurBureau.gabarit("applis", box())
        val f = Fenetre(b.suivant++, "applis", g[0], g[1], g[2], g[3], b.zMax() + 1)
        f.hote = hote
        f.titre = "Applis de " + (plan.firstOrNull { it.id == hote }?.nom ?: "cette tablette")
        f.attente = true
        b.fenetres.add(f)
        piles[f.id] = ArrayList()
        diffuserBureau()
        versTablette(hote, JSONObject().put("t", "appli").put("a", "lister"))
    }

    private fun applisAction(f: Fenetre, cible: String?) {
        when {
            cible == null || cible == "retour" -> diffuserBureau()
            cible == "prec" -> { if (f.page > 0) f.page--; diffuserBureau() }
            cible == "suiv" -> { if ((f.page + 1) * MurBureau.lignesParPage(f) < f.entrees.size) f.page++; diffuserBureau() }
            cible.startsWith("ligne:") -> {
                val e = f.entrees.getOrNull(cible.substring(6).toIntOrNull() ?: -1) ?: return
                val hote = f.hote
                fermerFenetre(f)
                lancerAppli(hote, e.chemin, e.nom)
            }
        }
    }

    /** Messages des tablettes à propos des applis : liste, taille de l'image, refus, « Ouvrir ici » accepté. */
    fun appliMessage(idSrc: String, o: JSONObject) {
        val b = bureau
        when (o.optString("a")) {
            "liste" -> {
                val f = b?.fenetres?.firstOrNull { it.type == "applis" && it.hote == idSrc } ?: return
                val l = o.optJSONArray("l")
                val r = ArrayList<Entree>()
                if (l != null) for (i in 0 until l.length()) { val j = l.optJSONObject(i) ?: continue; r.add(Entree(j.optString("n"), false, j.optString("p"), "")) }
                f.entrees = r; f.attente = false; f.page = 0
                f.info = if (r.isEmpty()) "Aucune appli trouvée sur cette tablette." else ""
                diffuserBureau()
            }
            "dim" -> {
                val f = b?.parId(o.optInt("fen", -1)) ?: return
                if (f.type == "appli" && (f.vw != o.optInt("w") || f.vh != o.optInt("h"))) { f.vw = o.optInt("w"); f.vh = o.optInt("h"); diffuserBureau() }
            }
            "refus" -> {
                Journal.ajouter("Partage d'appli impossible (" + o.optString("raison") + ")")
                val f = b?.parId(o.optInt("fen", -1)) ?: return
                if (f.type == "appli") { fermerFenetre(f); diffuserBureau() }
            }
            "ici" -> {
                val f = b?.parId(o.optInt("fen", -1)) ?: return
                if (f.type != "appli") return
                versTablette(f.hote, JSONObject().put("t", "appli").put("a", "arreter").put("retour", true))
                Journal.ajouter("Appli « " + f.titre + " » ouverte ici : la fenêtre du mur est fermée")
                fermerFenetre(f)
                diffuserBureau()
            }
        }
    }

    /** Une tablette a disparu : ses fenêtres d'appli ferment, personne ne reste bloqué. */
    private fun appliHoteParti(id: String) {
        val b = bureau ?: return
        val l = b.fenetres.filter { (it.type == "appli" || it.type == "applis") && it.hote == id }
        if (l.isEmpty()) return
        for (f in l) { Journal.ajouter("La tablette de « " + f.titre + " » a disparu : fenêtre fermée"); b.fenetres.remove(f); piles.remove(f.id); propose.remove(f.id) }
        diffuserBureau()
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
                verifierProposition(f)
            }
            "corps" -> when (f.type) {
                "accueil" -> tuile(MurBureau.tuile(f, x, y))
                "nav" -> nav(f, MurBureau.cibleNav(f, x, y))
                "applis" -> applisAction(f, MurBureau.cibleNav(f, x, y))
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
            9 -> ouvrirApplis(srcCourant.ifEmpty { monId })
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

    // ----- bulles : intégrer, détacher -----

    private fun fx(genre: String, x: Double, y: Double, vx: Double = 0.0, vy: Double = 0.0) {
        tous(JSONObject().put("t", "fx").put("k", genre).put("x", x).put("y", y).put("t0", moteur.maintenant()).put("vx", vx).put("vy", vy))
    }

    /** La bulle fusionne avec le grand écran : la tablette se place au bord le plus proche, une vague traverse le mur. */
    fun integrer(e: EcranMur, x: Double, y: Double) {
        if (!e.detache) return
        val cote = MurGeo.integrer(e, plan, x, y, marge)
        Journal.ajouter(e.nom + " glissée dans le grand écran, côté " + arrayOf("gauche", "haut", "droite", "bas")[cote])
        fx("vague", e.cx, e.cy)
        diffuserPlan()
    }

    /** La tablette redevient une bulle (elle s'éloigne, ou à la demande) : détachement doux, elle retrouve son interface. */
    fun detacher(id: String, raison: String) {
        val e = plan.firstOrNull { it.id == id } ?: return
        if (id == monId || e.detache) return
        fx("detache", e.cx, e.cy, 1.0, 0.0)
        e.detache = true
        placerBulle(e)
        Journal.ajouter(e.nom + " détachée du grand écran : " + raison)
        diffuserPlan()
    }

    fun integrerEcran(id: String) { plan.firstOrNull { it.id == id }?.let { integrer(it, box()[2] + 1.0, it.cy) } }

    /** Bord de la tablette (0 gauche, 1 haut, 2 droite, 3 bas, dans son repère) : si elle est collée à une voisine de ce côté, elle suit. */
    fun changerBord(id: String, cote: Int, delta: Double) {
        val e = plan.firstOrNull { it.id == id } ?: return
        val ex = e.externe(marge)   // cadre d'avant le changement
        val b = (e.bords ?: doubleArrayOf(marge, marge, marge, marge)).copyOf()
        val avant = b[cote]
        b[cote] = (avant + delta).coerceIn(0.0, 60.0)
        val reel = b[cote] - avant
        val mc = (cote + ((e.rot % 360) + 360) % 360 / 90) % 4
        e.bords = b
        var colle = false
        for (o in plan) {
            if (o.id == e.id || o.detache || o.couche != e.couche) continue
            val q = o.externe(marge)
            val recouvre = if (mc == 0 || mc == 2) ex[1] < q[3] - 1 && q[1] < ex[3] - 1 else ex[0] < q[2] - 1 && q[0] < ex[2] - 1
            val touche = when (mc) { 0 -> Math.abs(ex[0] - q[2]) < 1.5; 1 -> Math.abs(ex[1] - q[3]) < 1.5; 2 -> Math.abs(ex[2] - q[0]) < 1.5; else -> Math.abs(ex[3] - q[1]) < 1.5 }
            if (recouvre && touche) colle = true
        }
        if (colle) when (mc) { 0 -> e.cx += reel; 1 -> e.cy += reel; 2 -> e.cx -= reel; else -> e.cy -= reel }
        diffuserPlan()
    }

    /** Tablette sans bord posée par-dessus une autre : elle passe devant, ses bords sont à zéro, plus d'aimantation. */
    fun superposer(id: String) {
        val e = plan.firstOrNull { it.id == id } ?: return
        if (e.couche > 0) { e.couche = 0; e.bords = null }
        else { e.couche = (plan.maxOfOrNull { it.couche } ?: 0) + 1; e.bords = doubleArrayOf(0.0, 0.0, 0.0, 0.0) }
        Journal.ajouter(e.nom + (if (e.couche > 0) " posée par-dessus (sans bord)" else " remise à plat"))
        diffuserPlan()
    }

    // ----- santé, qualité, proximité (veille toutes les 2 secondes) -----

    val sante = ConcurrentHashMap<String, JSONObject>()
    private val niveaux = HashMap<String, Int>()
    private val lentes = HashMap<String, Int>()
    private val fluides = HashMap<String, Int>()
    private val loin = HashMap<String, Long>()
    private val proche = HashMap<String, Long>()

    /** Qualité choisie : « auto » (la veille ajuste tablette par tablette), « haute », « moyenne » ou « basse ». */
    fun qualiteChoisie(): String = prefs.getString("mur_qualite", "auto") ?: "auto"
    fun choisirQualite(q: String) {
        prefs.edit().putString("mur_qualite", q).apply()
        Journal.ajouter("Qualité réglée sur : $q")
        veilleQualite()
    }
    private fun nivFixe(): Int? = when (qualiteChoisie()) { "haute" -> 0; "moyenne" -> 1; "basse" -> 2; else -> null }
    fun niveau(id: String): Int = nivFixe() ?: niveaux[id] ?: 0

    private fun appliquerNiveau(id: String, niv: Int) {
        niveaux[id] = niv
        if (nivFixe() == null) prefs.edit().putInt("mur_niv_$id", niv).apply()   // la tablette s'en souvient pour la prochaine fois
        if (id == monId) moteur.qualiteEffets = niv else srv.envoyerA(id, JSONObject().put("t", "qualite").put("niv", niv))
    }

    private fun veilleQualite() {
        val now = moteur.maintenant()
        val fixe = nivFixe()
        for (e in plan) {
            if (!e.connecte) continue
            val id = e.id
            val r = sante[id]
            val avant = niveaux[id] ?: 0
            var niv = avant
            if (fixe != null) niv = fixe
            else if (r != null && r.optBoolean("a") && now - r.optLong("_t") < 8000) {
                val f = r.optInt("f")
                if (f in 1..11) { lentes[id] = (lentes[id] ?: 0) + 1; fluides[id] = 0 }
                else if (f >= 24) { fluides[id] = (fluides[id] ?: 0) + 1; lentes[id] = 0 }
                else { lentes[id] = 0; fluides[id] = 0 }
                if ((lentes[id] ?: 0) >= 3 && niv < 3) { niv++; lentes[id] = 0 }
                val plancher = if ((Reunion.voisins[id]?.score ?: 9999) < 900) 1 else 0   // une tablette faible garde des effets allégés
                if ((fluides[id] ?: 0) >= 8 && niv > plancher) { niv--; fluides[id] = 0 }
            }
            if (niv != avant || (fixe != null && (id == monId && moteur.qualiteEffets != niv))) {
                appliquerNiveau(id, niv)
                Journal.ajouter("Effets de " + e.nom + " : niveau " + niv + (if (fixe == null) " (réglé tout seul d'après la fluidité)" else ""))
            }
        }
    }

    private val veille = object : Runnable {
        override fun run() {
            if (!vivant) return
            try { surveiller() } catch (e: Throwable) { Log.i("MaisonMur", "veille : $e") }
            ui.postDelayed(this, 2000)
        }
    }

    private fun surveiller() {
        val now = moteur.maintenant()
        sante[monId] = Sante.rapport(ctx, moteur, 0).put("_t", now)
        var change = false
        val auto = prefs.getBoolean("mur_sep_auto", true)
        val seuil = prefs.getInt("mur_sep_seuil", 20)
        val delai = prefs.getInt("mur_sep_delai", 10) * 1000L
        for (e in ArrayList(plan)) {
            if (e.id == monId || !e.connecte) continue
            val p = Reunion.proximite(e.id)
            if (Math.abs(p - e.proximite) >= 5) { e.proximite = p; change = true }
            if (!e.detache) {
                if (auto && p < seuil) { val d = loin.getOrPut(e.id) { now }; if (now - d > delai) { loin.remove(e.id); detacher(e.id, "elle s'est éloignée (proximité $p %)"); change = false } }
                else loin.remove(e.id)
            } else {
                // rapprochement mesuré en Bluetooth : la bulle collée au chef s'intègre toute seule
                val reel = Proximite.reel(e.id)
                if (auto && reel != null && reel >= 90) { val d = proche.getOrPut(e.id) { now }; if (now - d > 4000) { proche.remove(e.id); integrer(e, e.cx, e.cy); change = false } }
                else proche.remove(e.id)
            }
        }
        veilleQualite()
        if (change) diffuserPlan()
    }

    // ----- plan -----

    fun deplacer(id: String, cx: Double, cy: Double) { plan.firstOrNull { it.id == id }?.let { it.cx = cx; it.cy = cy } }
    fun tourner(id: String) { plan.firstOrNull { it.id == id }?.let { it.rot = (it.rot + 90) % 360 }; diffuserPlan() }
    fun tailleReelle(id: String, diag: Double) { plan.firstOrNull { it.id == id }?.let { it.diag = diag.coerceIn(3.0, 32.0) }; diffuserPlan() }
    fun changerMarge(m: Double) { marge = m.coerceIn(0.0, 40.0); diffuserPlan() }
    fun retirer(id: String) { if (id != monId) { plan.removeAll { it.id == id }; diffuserPlan() } }
    fun liberer(id: String) { if (id != monId) { srv.envoyerA(id, JSONObject().put("t", "quitter")); plan.removeAll { it.id == id }; diffuserPlan() } }
}
