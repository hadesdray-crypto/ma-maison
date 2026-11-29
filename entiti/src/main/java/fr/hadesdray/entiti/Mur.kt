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
        if (role(app).isNotEmpty()) { Reunion.demarrer(app); Posture.demarrer(app) }
    }

    /** Mode Robot : une nouvelle tablette choisit « Environnement visuel » ou « Morceau du robot » (la page ouverte pose la question). */
    @Volatile var surProposition: (() -> Unit)? = null
    fun proposerRole() { ui.post { try { surProposition?.invoke() } catch (e: Throwable) { } } }
    fun choisirRole(r: String) {
        val ch = chef
        if (ch != null) ch.roleRobot(ch.monId, r) else client?.envoyer(JSONObject().put("t", "role").put("r", r))
    }

    /** La posture de cette tablette est transmise au chef (ou notée par lui si c'est lui). */
    fun annoncerPosture(o: JSONObject) {
        val ch = chef
        if (ch != null) { ui.post { ch.posture(ch.monId, o) }; return }
        client?.envoyer(o)
    }

    @Synchronized fun arreter() {
        Posture.arreter()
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
            "maj" -> { Log.i("EntitiMaj", "le chef signale une version plus récente"); AutoMaj.verifier(c, true) }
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
    fun rouvrirMur(c: Context) { lancerSelonMode(c, if (moteur?.estBulle == true) "bulle" else mode(c)) }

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
    fun envoyerPointeur(o: JSONObject, source: String? = null) {
        val ch = chef
        if (ch != null) { o.put("src", source ?: ch.monId); ch.pointeur(o); return }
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
        RenduChef.demarrer(ctx)
    }

    /** Le chef cède sa place (une tablette plus puissante arrive) : les écrans en plus se reconnectent au nouveau chef. */
    fun arreter() {
        vivant = false
        ui.removeCallbacks(veille)
        srv.accepte = false
        srv.surMessage = { _, _ -> }; srv.surArrivee = { _, _ -> }; srv.surDepart = { }
        srv.fermerLiaisons()
        RenduChef.arreter()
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
        if (s.optInt("vc", 0) in 1 until MiseAJour.installee(ctx)) l.envoyer(JSONObject().put("t", "maj"))
        l.envoyer(JSONObject().put("t", "vue").put("s", moteur.zoom).put("ax", moteur.zoomAx).put("ay", moteur.zoomAy))
        if (moteur.scene != "bureau") l.envoyer(messageScene())
        if (moteur.scene == "robot" && moteur.rob.role(id).isEmpty()) l.envoyer(JSONObject().put("t", "rob").put("a", "propose").put("id", id))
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

    /** Entiti 1.7.0 : l'état complet du mur (ce qu'une tablette qui arrive reçoit), pour le moteur « miroir » qui dessine à sa place sur le chef. */
    fun etatPour(id: String, sortie: (JSONObject) -> Unit) {
        sortie(messagePlan())
        sortie(JSONObject().put("t", "vue").put("s", moteur.zoom).put("ax", moteur.zoomAx).put("ay", moteur.zoomAy))
        if (moteur.scene != "bureau") sortie(messageScene())
        bureau?.let { b ->
            sortie(JSONObject().put("t", "bureau").put("b", b.versJson()))
            if (b.fond && journal.isNotEmpty()) { val a = JSONArray(); for (j in journal) a.put(j); sortie(JSONObject().put("t", "evs").put("l", a)) }
        }
        sortie(JSONObject().put("t", "qualite").put("niv", 0))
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
            "recalage" -> recalerParTrait()
            "posture" -> posture(l.id, o)
            "scene" -> fixerScene(o.optString("s"))
            "hub" -> hubClient(l.id, o)
            "cir" -> if (o.optString("a") == "resultat") circuitResultat(l.id, o)
            "role" -> roleRobot(l.id, o.optString("r"))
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

    /** Le chef a une version plus récente prête : il prévient les autres tablettes, qui la prennent sur lui (réseau local). */
    fun pousserMaj() { srv.diffuser(JSONObject().put("t", "maj")) }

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


    // ----- gestes à cheval sur plusieurs tablettes : pincement à deux tablettes, recalage par un trait, rectangles glissés en vue réduite -----

    private class Doigt(var px: Double, var py: Double, val t0: Long, val fond: Boolean)
    private class Trait(val src: String, val x: Double, val y: Double, val vx: Double, val vy: Double, val t: Long)
    private val doigts = HashMap<String, Doigt>()
    private val ignores = HashSet<String>()
    private var pinceA = ""
    private var pinceB = ""
    private var pinceD0 = 1.0
    private var pinceS0 = 1.0
    private var pinceAx = 0.0
    private var pinceAy = 0.0
    private var pinceDernier = 0L
    @Volatile var recalageJusqua = 0L
    private var dernierTrait: Trait? = null
    private val traitPts = ArrayList<DoubleArray>()
    private var tabG: EcranMur? = null
    private var tabSrc = ""
    private var tabMoved = false
    private var tabL0x = 0.0
    private var tabL0y = 0.0
    private var tabC0x = 0.0
    private var tabC0y = 0.0
    private var tabEnvoi = 0L



    // ----- scènes : hublot, circuit, robot (tout le mur montre la même scène, le chef décide) -----

    private fun messageScene(): JSONObject = JSONObject().put("t", "scene").put("s", moteur.scene)
        .put("hub", moteur.hub.versJson()).put("cir", moteur.cir.versJson()).put("rob", moteur.rob.versJson())

    fun fixerScene(sc: String) {
        if (!Scenes.ok(sc)) return
        Log.i("EntitiScene", "chef : scène " + sc)
        Journal.ajouter("Scène du mur : " + sc)
        glisse = null; bulleG = null; appliG = null
        moteur.scene = sc
        if (sc == "circuit") { for (e in plan) if (!moteur.cir.roles.containsKey(e.id)) moteur.cir.roles[e.id] = "travail" }
        tous(messageScene())
        if (sc == "circuit") lancerTravail()
        if (sc == "robot") for (e in plan) if (e.connecte && e.id != monId && moteur.rob.role(e.id).isEmpty()) srv.envoyerA(e.id, JSONObject().put("t", "rob").put("a", "propose").put("id", e.id))
        surChangement?.invoke()
    }

    private fun diffHub() { val m = JSONObject(moteur.hub.versJson().toString()).put("t", "hub").put("a", "etat"); tous(m) }
    private fun diffCir() { val m = JSONObject(moteur.cir.versJson().toString()).put("t", "cir").put("a", "etat"); tous(m) }
    private fun diffRob() { val m = JSONObject(moteur.rob.versJson().toString()).put("t", "rob").put("a", "etat"); tous(m) }

    /** Réglages du Hublot demandés par une tablette (ou le chef) : profondeur, distance du spectateur, thème, tablette-caméra, position de la tête. */
    fun hubClient(id: String, o: JSONObject) {
        val h = moteur.hub
        when (o.optString("a")) {
            "tete" -> { srv.diffuser(o); moteur.recevoir(o) }
            "prof" -> { h.profondeur = o.optDouble("v", h.profondeur).coerceIn(-1.0, 1.0); diffHub() }
            "dist" -> { h.distance = o.optDouble("v", h.distance).coerceIn(200.0, 1500.0); Log.i("EntitiScene", "hublot : spectateur à " + Math.round(h.distance) + " mm"); diffHub() }
            "theme" -> { h.theme = if (o.optString("v") == "espace") "espace" else "sous-marin"; diffHub() }
            "camera" -> { h.camId = if (o.optBoolean("on", true)) id else ""; Log.i("EntitiScene", "hublot : caméra de suivi = " + h.camId); diffHub() }
        }
    }

    private var hubY0 = 0.0
    private var hubP0 = 0.0
    private var hubEnvoi = 0L
    private var hubDep = doubleArrayOf(0.0, 0.0, 0.0)
    private var cirTrait: Trait? = null

    /** Un toucher pendant une scène : hublot (glissement vertical, herbe, pêche), circuit (rôles, liens), robot (regard). */
    private fun toucherScene(k: String, src: String, x: Double, y: Double, o: JSONObject) {
        val now = moteur.maintenant()
        val role = roleDe(src)
        val plat = role == "sol" || role == "sol-mobile"
        when (moteur.scene) {
            "hublot" -> {
                val h = moteur.hub
                if (!plat) {
                    // à la verticale : glisser vers le bas descend, vers le haut remonte
                    if (k == "d") { hubY0 = y; hubP0 = h.profondeur }
                    else if (k == "m" && now - hubEnvoi > 60) { hubEnvoi = now; h.profondeur = (hubP0 + (y - hubY0) / 300.0).coerceIn(-1.0, 1.0); diffHub() }
                    else if (k == "u") { Log.i("EntitiScene", "hublot : profondeur " + String.format("%.2f", h.profondeur)); diffHub() }
                } else if (h.theme == "sous-marin" && h.profondeur < 0.0) pecher(k, x, y, now)
                else if (k == "d") {
                    tous(JSONObject().put("t", "hub").put("a", "tap").put("x", x).put("y", y).put("ti", now))
                    Log.i("EntitiScene", "hublot : toucher sur l'herbe")
                }
            }
            "circuit" -> {
                val c = moteur.cir
                val tab = plan.firstOrNull { !it.detache && x >= it.actif()[0] && x <= it.actif()[2] && y >= it.actif()[1] && y <= it.actif()[3] }
                val tnow = System.currentTimeMillis()
                when (k) {
                    "d" -> {
                        val tr = cirTrait
                        if (tr != null && tab != null && tr.src != src && tnow - tr.t < 1600) {
                            val a = plan.firstOrNull { it.id == tr.src }
                            if (a != null && a.id != tab.id) {
                                val ex = c.liens.indexOfFirst { (it[0] == a.id && it[1] == tab.id) || (it[0] == tab.id && it[1] == a.id) }
                                if (ex >= 0) c.liens.removeAt(ex) else c.liens.add(arrayOf(a.id, tab.id))
                                Log.i("EntitiScene", "circuit : lien " + a.nom + " - " + tab.nom + (if (ex >= 0) " retiré" else " tracé"))
                                Journal.ajouter("Circuit : lien " + a.nom + " - " + tab.nom + (if (ex >= 0) " retiré" else " tracé"))
                                cirTrait = null; diffCir()
                            }
                        }
                        hubDep = doubleArrayOf(x, y, tnow.toDouble())
                    }
                    "u" -> {
                        val long = Math.hypot(x - hubDep[0], y - hubDep[1]) > 25.0
                        if (long) cirTrait = Trait(src, x, y, 0.0, 0.0, tnow)
                        else if (tab != null) {
                            // un simple toucher change le rôle de la tablette : travail, mémoire, son
                            val suivant = when (c.role(tab.id)) { "travail" -> "memoire"; "memoire" -> "son"; else -> "travail" }
                            c.roles[tab.id] = suivant
                            Log.i("EntitiScene", "circuit : " + tab.nom + " devient " + suivant)
                            c.impulsion = tnow
                            diffCir()
                            if (suivant == "travail") lancerTravail()
                        } else { c.impulsion = tnow; diffCir() }
                    }
                }
            }
            "robot" -> if (k == "d" || k == "m") {
                if (now - hubEnvoi > 80) { hubEnvoi = now; tous(JSONObject().put("t", "rob").put("a", "regard").put("x", x).put("y", y)) }
            }
        }
    }

    private fun pecher(k: String, x: Double, y: Double, now: Long) {
        val h = moteur.hub
        if (k == "d") { hubDep = doubleArrayOf(x, y, now.toDouble()); return }
        if (k != "u") return
        val d = Math.hypot(x - hubDep[0], y - hubDep[1])
        if (d > 40.0) {
            // lancer : le flotteur part du doigt et file dans le sens du geste
            val bx = box()
            h.pecheX0 = hubDep[0]; h.pecheY0 = hubDep[1]
            h.pecheX1 = (hubDep[0] + (x - hubDep[0]) * 1.8).coerceIn(bx[0] + 10, bx[2] - 10); h.pecheY1 = (hubDep[1] + (y - hubDep[1]) * 1.8).coerceIn(bx[1] + 10, bx[3] - 10)
            h.pecheT0 = now; h.pecheT1 = 0L
            h.pecheGraine = System.nanoTime() and 0xFFFFFFL
            h.pecheEspece = (Math.floorMod(h.pecheGraine / 7, HublotEtat.ESPECES.size.toLong())).toInt()
            h.pecheEtat = "lance"
            Log.i("EntitiScene", "pêche : lancer, touche dans " + HublotEtat.delaiTouche(h.pecheGraine) + " ms, prise : " + HublotEtat.ESPECES[h.pecheEspece])
            diffHub(); return
        }
        // toucher : ferrer (au bon moment) ou relancer
        when (h.pecheEtat) {
            "lance" -> {
                val tb = h.pecheT0 + HublotEtat.delaiTouche(h.pecheGraine)
                h.pecheT1 = now
                if (now >= tb && now <= tb + HublotEtat.FENETRE_FERRAGE) { h.pecheEtat = "prise"; Log.i("EntitiScene", "pêche : ferrage réussi, " + HublotEtat.ESPECES[h.pecheEspece]) }
                else { h.pecheEtat = "rate"; Log.i("EntitiScene", "pêche : ferrage raté (" + (if (now < tb) "trop tôt" else "trop tard") + ")") }
                diffHub()
            }
            "prise", "rate" -> { h.pecheEtat = "repos"; diffHub() }
        }
    }

    /** Travail partagé du circuit : chaque tablette « travail » compte les nombres premiers d'une tranche ; le chef totalise. */
    fun lancerTravail() {
        val c = moteur.cir
        val ids = ArrayList<String>()
        ids.add(monId)
        for (e in plan) if (e.connecte && !e.detache && e.id != monId && c.role(e.id) == "travail") ids.add(e.id)
        if (c.role(monId) != "travail" && !c.roles.containsKey(monId)) c.roles[monId] = "travail"
        c.travaux.clear(); c.totalPremiers = 0; c.tacheT0 = moteur.maintenant()
        val total = 400000L
        val part = total / ids.size
        for ((i, id) in ids.withIndex()) {
            val m = JSONObject().put("t", "cir").put("a", "tache").put("id", id).put("a0", i * part).put("b0", if (i == ids.size - 1) total else (i + 1) * part)
            if (id == monId) moteur.recevoir(m) else srv.envoyerA(id, m)
        }
        c.memoire["travail"] = ids.size.toString() + " tablette(s) au calcul"
        Log.i("EntitiCircuit", "travail partagé lancé sur " + ids.size + " tablette(s)")
        diffCir()
    }

    fun circuitResultat(id: String, o: JSONObject) {
        val c = moteur.cir
        c.travaux[id] = o.optLong("n")
        c.totalPremiers = c.travaux.values.sum()
        c.memoire["premiers"] = c.totalPremiers.toString()
        c.impulsion = moteur.maintenant()
        Log.i("EntitiCircuit", "résultat de " + id + " : " + o.optLong("n") + ", total " + c.totalPremiers + " (" + c.travaux.size + " tablette(s))")
        diffCir()
    }

    fun roleRobot(id: String, r: String) {
        if (r != "env" && r != "morceau") return
        moteur.rob.roles[id] = r
        Log.i("EntitiScene", "robot : " + (plan.firstOrNull { it.id == id }?.nom ?: id) + " = " + (if (r == "env") "environnement visuel" else "morceau du robot"))
        Journal.ajouter("Robot : " + (plan.firstOrNull { it.id == id }?.nom ?: id) + (if (r == "env") " montre l'environnement visuel" else " est un morceau du robot"))
        diffRob()
    }

    /** Essais automatiques : gestes simulés à cheval sur deux tablettes (sans doigts réels) pour vérifier la logique du chef. */
    fun essaiGestes(genre: String, autre: String) {
        val ta = plan.firstOrNull { it.id == monId && !it.detache } ?: plan.firstOrNull { !it.detache && it.id != autre }
        val tb = plan.firstOrNull { it.id == autre && !it.detache }
        if (ta == null || tb == null) { Log.i("EntitiGeste", "essai " + genre + " : tablettes introuvables"); return }
        val aA = ta.actif(); val aB = tb.actif()
        fun ev(src: String, k: String, x: Double, y: Double, lx: Double = 0.0, ly: Double = 0.0) =
            ui.post { pointeur(JSONObject().put("t", "toucher").put("k", k).put("x", x).put("y", y).put("px", x).put("py", y).put("lx", lx).put("ly", ly).put("src", src).put("ts", 0L)) }
        fun apres(ms: Long, f: () -> Unit) { ui.postDelayed({ f() }, ms) }
        when (genre) {
            "pince2" -> {
                val xa = aA[0] + 6; val ya = aA[1] + 6; val xb = aB[0] + 6; val yb = aB[1] + 6
                ev(monId, "d", xa, ya)
                apres(300) { ev(autre, "d", xb, yb) }
                for (i in 1..6) apres(600L + i * 100L) { ev(autre, "m", xb + (xa - xb) * 0.4 * i / 6, yb + (ya - yb) * 0.4 * i / 6) }
                apres(1500) { ev(autre, "u", xb, yb) }
                apres(1700) { ev(monId, "u", xa, ya) }
            }
            "trait" -> {
                recalerParTrait()
                val y = (aA[1] + aA[3]) / 2
                // un trait qui sort de A par la droite, puis arrive 10 mm plus bas sur le bord gauche de B (qui doit être recalée)
                for (i in 0..4) apres(i * 40L) { ev(monId, if (i == 0) "d" else "m", aA[2] - 60 + i * 12.0, y) }
                apres(240) { ev(monId, "u", aA[2] - 10, y) }
                apres(400) { ev(autre, "d", aB[0] + 9, y + 10) }
                apres(600) { ev(autre, "u", aB[0] + 9, y + 10) }
            }
            "peche" -> {
                // lancer (geste long) puis ferrage au bon moment : tout part de la tablette « autre » (posée à plat)
                val x0 = aB[0] + 40; val y0 = (aB[1] + aB[3]) / 2
                ev(autre, "d", x0, y0)
                apres(150) { ev(autre, "u", x0 + 70, y0) }
                apres(400) {
                    val d = HublotEtat.delaiTouche(moteur.hub.pecheGraine)
                    apres(d - 150L + 300L) { ev(autre, "d", x0 + 120, y0); ev(autre, "u", x0 + 120, y0) }
                }
            }
            "tap-circuit" -> { val x = (aB[0] + aB[2]) / 2; val y = (aB[1] + aB[3]) / 2; ev(autre, "d", x, y); apres(120) { ev(autre, "u", x, y) } }
            "glisser-rect" -> {
                val bx = aB[0] + 6; val by = aB[1] + 6
                // un doigt sur A pose et glisse le rectangle de B (vue réduite)
                ev(monId, "d", bx, by, 0.0, 0.0)
                for (i in 1..5) apres(i * 80L) { ev(monId, "m", bx, by, i * 6.0, 0.0) }
                apres(600) { ev(monId, "u", bx, by, 30.0, 0.0) }
            }
        }
    }

    private fun annulerGestesSimples() {
        ui.removeCallbacks(appuiLong)
        glisse = null; bulleG = null; appliG = null; saisie = false; gestePts.clear(); relaisJusqua = 0L
    }

    /** Postures (accéléromètre) de toutes les tablettes : à plat et immobile = sol, vertical = fenêtre. */
    val postures = ConcurrentHashMap<String, JSONObject>()
    fun posture(id: String, o: JSONObject) {
        val avant = postures[id]?.optString("p")
        postures[id] = o
        if (avant != o.optString("p")) {
            Log.i("EntitiGeste", "posture de " + (plan.firstOrNull { it.id == id }?.nom ?: id) + " : " + o.optString("p") + (if (o.optBoolean("i")) " (immobile)" else "") + " -> " + Posture.role(o.optString("p"), o.optBoolean("i")))
            surPosture?.invoke(id)
        }
    }
    fun roleDe(id: String): String = postures[id]?.let { Posture.role(it.optString("p"), it.optBoolean("i")) } ?: "inconnu"
    var surPosture: ((String) -> Unit)? = null

    /** Active le recalage par un trait pour une minute : tracer un trait du doigt d'une tablette à l'autre recale la deuxième. */
    fun recalerParTrait() {
        recalageJusqua = System.currentTimeMillis() + 60000
        dernierTrait = null
        Journal.ajouter("Recalage par un trait : trace un trait d'une tablette à l'autre (une minute)")
        Log.i("EntitiGeste", "recalage par un trait activé")
    }

    /** Renvoie vrai si le geste est pris en charge ici (il ne passe plus par le bureau). */
    private fun multiTablettes(k: String, src: String, x: Double, y: Double, ph: DoubleArray, lx: Double, ly: Double, b: Bureau, now: Long): Boolean {
        if (k == "c") return false
        if (src in ignores) { if (k == "u") { ignores.remove(src); doigts.remove(src) }; return true }
        // pincement à cheval : les deux doigts sont suivis jusqu'à ce que l'un se lève
        if (pinceA.isNotEmpty() && (src == pinceA || src == pinceB)) {
            if (k == "m") { doigts[src]?.let { it.px = ph[0]; it.py = ph[1] }; majPincementDouble(now) }
            else if (k == "u") finPincementDouble(src)
            return true
        }
        val tnow = System.currentTimeMillis()
        // recalage par un trait (mode actif, vue normale)
        if (tnow < recalageJusqua && moteur.zoom >= 0.999) {
            when (k) {
                "d" -> {
                    val tr = dernierTrait
                    val e = plan.firstOrNull { it.id == src && !it.detache }
                    traitPts.clear(); traitPts.add(doubleArrayOf(ph[0], ph[1], tnow.toDouble()))
                    if (tr != null && tr.src != src && e != null && tnow - tr.t < 1500) {
                        val dt = (tnow - tr.t) / 1000.0
                        val ex = tr.x + tr.vx * dt; val ey = tr.y + tr.vy * dt
                        val dx = ex - ph[0]; val dy = ey - ph[1]
                        e.cx += dx; e.cy += dy
                        Journal.ajouter("Recalage : " + e.nom + " déplacée de " + Math.round(dx) + " mm, " + Math.round(dy) + " mm")
                        Log.i("EntitiGeste", "recalage par un trait : " + e.nom + " déplacée de " + Math.round(dx) + ", " + Math.round(dy) + " mm")
                        dernierTrait = null; recalageJusqua = 0L
                        ignores.add(src)
                        fx("vague", e.cx, e.cy)
                        diffuserPlan()
                        return true
                    }
                }
                "m" -> { traitPts.add(doubleArrayOf(ph[0], ph[1], tnow.toDouble())); if (traitPts.size > 6) traitPts.removeAt(0) }
                "u" -> {
                    if (traitPts.size >= 2) {
                        val a = traitPts.first(); val c = traitPts.last()
                        val dt = Math.max(0.03, (c[2] - a[2]) / 1000.0)
                        dernierTrait = Trait(src, c[0], c[1], (c[0] - a[0]) / dt, (c[1] - a[1]) / dt, tnow)
                    }
                }
            }
        }
        // rectangles des tablettes glissés en vue réduite
        if (tabG != null && src == tabSrc) {
            val e = tabG!!
            when (k) {
                "m" -> {
                    val dx = lx - tabL0x; val dy = ly - tabL0y
                    if (!tabMoved && Math.hypot(dx, dy) < 8.0) return false
                    tabMoved = true
                    val s = Math.max(0.05, moteur.zoom)
                    val aim = MurGeo.aimanterTablette(e, plan, marge, tabC0x + dx / s, tabC0y + dy / s)
                    e.cx = aim[0]; e.cy = aim[1]
                    if (now - tabEnvoi > 80) { tabEnvoi = now; diffuserPlan() }
                    return true
                }
                "u" -> {
                    val fait = tabMoved
                    tabG = null; tabMoved = false
                    if (fait) {
                        Journal.ajouter("Recalage : rectangle de " + e.nom + " glissé dans la vue réduite")
                        Log.i("EntitiGeste", "recalage : rectangle de " + e.nom + " glissé")
                        diffuserPlan()
                        return true
                    }
                    return false
                }
            }
            return false
        }
        when (k) {
            "m" -> doigts[src]?.let { it.px = ph[0]; it.py = ph[1] }
            "u" -> doigts.remove(src)
            "d" -> {
                val fond = b.toucher(x, y) == null && plan.none { it.detache && it.connecte && Math.hypot(x - it.cx, y - it.cy) <= it.rayonBulle() * 1.4 + 4 }
                doigts[src] = Doigt(ph[0], ph[1], now, fond)
                if (fond && pinceA.isEmpty()) {
                    val autre = doigts.entries.firstOrNull { it.key != src && it.value.fond && now - it.value.t0 < 3000 && it.value.t0 <= now }
                    if (autre != null) { debutPincementDouble(autre.key, src); return true }
                }
                // vue réduite : un doigt posé dans un rectangle de tablette (autre que celle touchée) peut le glisser
                if (fond && moteur.zoom < 0.999) {
                    val e = plan.firstOrNull { !it.detache && it.id != src && x >= it.actif()[0] && x <= it.actif()[2] && y >= it.actif()[1] && y <= it.actif()[3] }
                    if (e != null) { tabG = e; tabSrc = src; tabMoved = false; tabL0x = lx; tabL0y = ly; tabC0x = e.cx; tabC0y = e.cy }
                }
            }
        }
        return false
    }

    private fun debutPincementDouble(a: String, b: String) {
        annulerGestesSimples()
        val da = doigts[a] ?: return; val db = doigts[b] ?: return
        pinceA = a; pinceB = b
        pinceD0 = Math.max(1.0, Math.hypot(da.px - db.px, da.py - db.py))
        pinceS0 = moteur.zoom
        val ta = plan.firstOrNull { it.id == a }?.actif()
        pinceAx = if (ta != null) (ta[0] + ta[2]) / 2 else 0.0; pinceAy = if (ta != null) (ta[1] + ta[3]) / 2 else 0.0
        Log.i("EntitiZoom", "pincement à cheval sur deux tablettes (un doigt sur chacune), échelle " + String.format("%.2f", pinceS0) + ", écart " + Math.round(pinceD0) + " mm")
        Journal.ajouter("Pincement à cheval sur deux tablettes")
    }

    private fun majPincementDouble(now: Long) {
        if (now - pinceDernier < 40) return
        pinceDernier = now
        val da = doigts[pinceA] ?: return; val db = doigts[pinceB] ?: return
        val d = Math.max(1.0, Math.hypot(da.px - db.px, da.py - db.py))
        fixerZoom(pinceS0 * d / pinceD0, pinceAx, pinceAy)
    }

    private fun finPincementDouble(quiLeve: String) {
        val autre = if (quiLeve == pinceA) pinceB else pinceA
        Log.i("EntitiZoom", "pincement à cheval fini, échelle " + String.format("%.2f", moteur.zoom))
        doigts.remove(quiLeve)
        if (doigts.containsKey(autre)) ignores.add(autre)
        pinceA = ""; pinceB = ""
    }

    /** Un toucher : « d » (appui), « m » (déplacement), « u » (relâché), en mm dans le repère du mur. */
    fun pointeur(o: JSONObject) {
        // chaque toucher reçu par le chef est journalisé (balise EntitiGeste) : preuve de la chaîne tablette -> chef sur les vrais appareils
        val kk = o.optString("k")
        if (kk != "m") Log.i("EntitiGeste", "chef : toucher reçu de " + (plan.firstOrNull { it.id == o.optString("src", monId) }?.nom ?: "tablette inconnue") + " (" + o.optString("src", monId).take(8) + ") : " + (when (kk) { "d" -> "doigt posé"; "u" -> "doigt levé"; "c" -> "pincement"; else -> kk }) + " en " + Math.round(o.optDouble("x")) + ", " + Math.round(o.optDouble("y")) + " mm")
        pointeur2(o)
    }

    private fun pointeur2(o: JSONObject) {
        if (moteur.scene != "bureau" && o.optString("k") != "c") { toucherScene(o.optString("k"), o.optString("src", monId), o.optDouble("x"), o.optDouble("y"), o); return }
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
        if (multiTablettes(o.optString("k"), src, x, y, doubleArrayOf(o.optDouble("px", x), o.optDouble("py", y)), o.optDouble("lx", 0.0), o.optDouble("ly", 0.0), b, now)) return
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
                    // vue d'ensemble (zoom arrière) : toucher une tablette y amène l'accueil et remet la vue normale
                    if (!bouge && moteur.zoom < 0.999) {
                        val cible = plan.firstOrNull { val r = it.actif(); !it.detache && x >= r[0] && x <= r[2] && y >= r[1] && y <= r[3] }
                        if (cible != null) { Log.i("EntitiGeste", "vue d'ensemble : toucher sur la miniature de " + cible.nom + " : l'accueil y est envoyé"); Journal.ajouter("Vue d'ensemble : accueil envoyé sur " + cible.nom); menuSur(cible.id); return }
                    }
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
                // l'appli choisie se fixe, entière, sur la tablette touchée
                val t = plan.firstOrNull { it.id == srcCourant && !it.detache }
                val nf = bureau?.parType("appli")
                if (t != null && nf != null) {
                    fixerZoom(1.0, 0.0, 0.0)
                    poserEntier(nf, t)
                    bureau?.surLeDessus(nf)
                    Log.i("EntitiZoom", "appli « " + e.nom + " » fixée sur " + t.nom)
                    diffuserBureau()
                }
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

    private var dernierRappelMaj = 0L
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
        // tablettes restées sur une ancienne version : le chef leur redemande toutes les 10 min de se mettre à jour (le bouton « Installer la mise à jour » s'affiche chez elles) ; Android exige un toucher pour installer
        if (now - dernierRappelMaj > 600000L) {
            dernierRappelMaj = now
            for (e in plan) {
                if (e.id == monId || !e.connecte) continue
                val v = Reunion.voisins[e.id]?.version ?: 0
                if (v in 1 until MiseAJour.installee(ctx)) {
                    Log.i("EntitiMaj", "chef : la tablette " + e.nom + " (" + e.id.take(8) + ") est en version " + v + ", la version " + MiseAJour.installee(ctx) + " lui est demandée (bouton Installer chez elle, ou fichier pris sur le chef)")
                    Journal.ajouter("Tablette " + e.nom + " : version " + v + " au lieu de " + MiseAJour.installee(ctx) + ", mise à jour demandée")
                    srv.envoyerA(e.id, JSONObject().put("t", "maj"))
                }
            }
        }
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
