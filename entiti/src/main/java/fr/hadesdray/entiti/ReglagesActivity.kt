package fr.hadesdray.entiti

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Réglages du mur : chef actuel, plan visuel modifiable (déplacer, tourner, superposer), bords de chaque tablette,
 * détachement automatique, qualité des effets, santé de chaque tablette, journal. Le plan se règle sur le chef.
 */
class ReglagesActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("entiti", Context.MODE_PRIVATE) }
    private val cFond = Color.parseColor("#12161F")
    private val cCarte = Color.parseColor("#1E2533")
    private val cAccent = Color.parseColor("#F2B544")
    private val cTexte = Color.parseColor("#F3F5F9")
    private val cGris = Color.parseColor("#9AA4B5")
    private val cVert = Color.parseColor("#6FCF97")

    private var chefVu: MurChef? = null
    private var sel: String? = null
    private var minuteur: Runnable? = null
    private var tChef: TextView? = null
    private var tSel: TextView? = null
    private var tSante: TextView? = null
    private var tJournal: TextView? = null
    private var tReglage: TextView? = null
    private var plan: MurPlanVue? = null

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private val grand: Boolean get() = resources.configuration.smallestScreenWidthDp >= 600
    private fun taille(t: Float): Float = if (grand) t * 1.25f else t

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = cFond
        window.navigationBarColor = cFond
        Mur.demarrer(applicationContext)
        construire()
    }

    override fun onResume() { super.onResume(); PremierPlan.reprise(this) }
    override fun onPause() { PremierPlan.pause(this); super.onPause() }

    override fun onDestroy() {
        minuteur?.let { ui.removeCallbacks(it) }
        super.onDestroy()
    }

    private fun rond(c: Int, r: Int): GradientDrawable = GradientDrawable().apply { setColor(c); cornerRadius = r.toFloat() }

    private fun texte(p: LinearLayout, t: String, tt: Float = 15f, c: Int = cGris): TextView {
        val v = TextView(this)
        v.text = t; v.setTextColor(c); v.textSize = taille(tt)
        v.setPadding(dp(6), dp(6), dp(6), dp(6)); v.setLineSpacing(0f, 1.15f)
        p.addView(v)
        return v
    }

    private fun bouton(p: LinearLayout, t: String, a: () -> Unit): Button {
        val b = Button(this)
        b.text = t; b.isAllCaps = false; b.textSize = taille(16f)
        b.setTextColor(Color.parseColor("#1A1A1A"))
        b.background = rond(cAccent, dp(14))
        b.setPadding(dp(16), dp(12), dp(16), dp(12))
        b.setOnClickListener { a() }
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.setMargins(dp(4), dp(8), dp(4), dp(4))
        p.addView(b, lp)
        return b
    }

    /** Deux boutons côte à côte : « − » et « + ». */
    private fun paire(p: LinearLayout, titre: String, moins: () -> Unit, plus: () -> Unit) {
        val l = LinearLayout(this)
        l.orientation = LinearLayout.HORIZONTAL
        l.gravity = Gravity.CENTER_VERTICAL
        val t = TextView(this)
        t.text = titre; t.setTextColor(cTexte); t.textSize = taille(15f); t.setPadding(dp(6), 0, dp(6), 0)
        l.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        for ((txt, a) in listOf("−" to moins, "+" to plus)) {
            val b = Button(this)
            b.text = txt; b.isAllCaps = false; b.textSize = taille(18f)
            b.setTextColor(Color.parseColor("#1A1A1A")); b.background = rond(cAccent, dp(12))
            b.setOnClickListener { a() }
            val lp = LinearLayout.LayoutParams(dp(64), dp(46))
            lp.setMargins(dp(4), dp(4), dp(4), dp(4))
            l.addView(b, lp)
        }
        p.addView(l)
    }

    private fun msg(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun signaler() {
        val e = EditText(this)
        e.hint = "Qu'est-ce qui ne va pas ?"
        val c = FrameLayout(this)
        c.setPadding(dp(20), dp(8), dp(20), 0)
        c.addView(e)
        AlertDialog.Builder(this).setTitle("Signaler un problème (page : Réglages du mur)").setView(c)
            .setPositiveButton("Envoyer") { _, _ ->
                val adresse = ""
                val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$adresse"))
                i.putExtra(Intent.EXTRA_SUBJECT, "Entiti — signalement")
                i.putExtra(Intent.EXTRA_TEXT, e.text.toString())
                try { startActivity(i) } catch (x: Exception) { msg("Aucune appli de courrier sur cet appareil.") }
            }
            .setNegativeButton("Annuler", null).create().also { it.show(); ZoneAbimee.cadrer(this, it) }
    }

    private fun construire() {
        minuteur?.let { ui.removeCallbacks(it) }
        val ch = Mur.chef
        chefVu = ch
        val racine = LinearLayout(this)
        racine.orientation = LinearLayout.VERTICAL
        racine.setBackgroundColor(cFond)
        val entete = LinearLayout(this)
        entete.gravity = Gravity.CENTER_VERTICAL
        entete.setPadding(dp(12), dp(10), dp(8), dp(6))
        val t = TextView(this)
        t.text = "Réglages du mur"; t.setTextColor(cTexte); t.textSize = taille(24f); t.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        entete.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        val q = TextView(this)
        q.text = "?"; q.setTextColor(cGris); q.textSize = 14f; q.gravity = Gravity.CENTER
        q.background = rond(cCarte, dp(14)); q.contentDescription = "Signaler un problème sur cette page"
        q.setOnClickListener { signaler() }
        entete.addView(q, LinearLayout.LayoutParams(dp(28), dp(28)))
        racine.addView(entete)
        val defil = ScrollView(this)
        defil.isFillViewport = true
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(12), dp(4), dp(12), dp(24))
        defil.addView(c)
        racine.addView(defil, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(CadreZone(this).also { it.setBackgroundColor(cFond); it.addView(racine, FrameLayout.LayoutParams(-1, -1)) })

        // ----- chef -----
        texte(c, "Chef actuel", 18f, cAccent)
        tChef = texte(c, "", 15f, cTexte)
        bouton(c, "Devenir le chef maintenant (un geste)") { Mur.definirRole(this, "auto"); Reunion.imposerChef(Reunion.idMoi()); msg("Cette tablette prend la main du grand écran.") }
        bouton(c, "Chef automatique : la tablette la plus puissante") { Mur.definirRole(this, "auto"); Reunion.imposerChef(""); msg("Le chef est de nouveau choisi tout seul.") }

        val sansPlace = prefs.getBoolean("mur_chef_sans_place", false)
        bouton(c, "Toujours chef : cette tablette commande le mur à coup sûr, sans y avoir de place (mémorisé)") {
            // « Toujours chef » : la tablette commande sans afficher le mur (le mur se répartit sur les autres) ; réglable juste en dessous
            if (Mur.role(this) != "chef") prefs.edit().putBoolean("mur_chef_sans_place", true).apply()
            Mur.definirRole(this, "chef"); Mur.chef?.majTailleChef(); construire()
            msg("Cette tablette est toujours le chef, sans place sur le mur.")
        }
        bouton(c, if (sansPlace) "Chef sans place sur le mur (écran cassé ou éteint) : oui (toucher pour changer)" else "Chef sans place sur le mur : non (toucher pour changer)") {
            prefs.edit().putBoolean("mur_chef_sans_place", !sansPlace).apply(); Mur.chef?.majTailleChef(); construire()
        }

        // ----- diagnostic à distance -----
        texte(c, "Diagnostic à distance (réseau local)", 18f, cAccent)
        texte(c, "Depuis le PC, dans un navigateur : http://" + Diagnostic.adresseIp() + ":" + Diagnostic.PORT + "/etat?code=" + Diagnostic.code(this) + "\nAutres pages : /journal, /relancer (ajouter &dur=1 pour relancer toute l'appli), /zoom1, /autotest (état : autotest, réparations, mise à jour). Code : " + Diagnostic.code(this), 14f)

        // ----- page État -----
        texte(c, "État de cette tablette", 18f, cAccent)
        texte(c, Suivi.texte(this), 14f)
        bouton(c, "Lancer un autotest maintenant") { Autotest.lancer(this); msg("Autotest lancé : rouvre la page dans quelques secondes."); }
        bouton(c, "Chercher une mise à jour maintenant") { AutoMaj.verifier(this, true); msg("Vérification lancée.") }
        if (AutoMaj.enAttente(this)) bouton(c, "Installer la mise à jour prête") { AutoMaj.proposer(this) }

        // ----- zone abîmée de cette tablette -----
        texte(c, "Zone abîmée de cette tablette", 18f, cAccent)
        val zf = ZoneAbimee.fraction(this)
        texte(c, "Bande du bas de l'écran à éviter (écran qui tremble) : aucun bouton, texte ni fenêtre n'y est placé. Actuellement : " + Math.round(zf * 100) + " % du bas.", 14f)
        for (v in listOf(0, 25, 40, 50, 60, 70)) {
            bouton(c, if (v == 0) "Aucune zone abîmée" else "Éviter " + v + " % du bas") { ZoneAbimee.definir(this, v / 100f); msg("Zone abîmée : " + v + " % du bas. Rouvre la page pour la voir appliquée."); construire() }
        }

        // ----- plan -----
        texte(c, "Plan des tablettes", 18f, cAccent)
        if (ch == null) {
            tSel = null; plan = null
            texte(c, "Le plan se règle sur la tablette chef. Touche « Devenir le chef maintenant » pour le modifier d'ici.", 14f)
        } else {
            texte(c, "Touche une tablette (ou une bulle) puis déplace-la du doigt : les cadres s'aimantent bord contre bord, bords compris.", 14f)
            tSel = texte(c, "", 14f, cTexte)
            val pv = MurPlanVue(this, ch) { id -> sel = id; maj() }
            pv.choisi = sel
            plan = pv
            c.addView(pv, LinearLayout.LayoutParams(-1, dp(300)))
            val d = "Touche d'abord une tablette dans le plan."
            fun avec(f: (EcranMur) -> Unit) { val e = ch.plan.firstOrNull { it.id == sel }; if (e == null) msg(d) else f(e) }
            bouton(c, "Tourner la tablette choisie de 90°") { avec { ch.tourner(it.id) } }
            paire(c, "Taille réelle de l'écran choisi (0,5 pouce)", { avec { ch.tailleReelle(it.id, it.diag - 0.5) } }, { avec { ch.tailleReelle(it.id, it.diag + 0.5) } })
            bouton(c, "Superposer / remettre à plat : tablette sans bord posée par-dessus une autre") { avec { ch.superposer(it.id) } }
            bouton(c, "Séparer cette tablette du grand écran (elle redevient une bulle)") { avec { ch.detacher(it.id, "à ta demande") } }
            bouton(c, "Intégrer la bulle choisie au grand écran") { avec { ch.integrerEcran(it.id) } }
            bouton(c, "Retirer la tablette choisie du plan (absente)") { avec { if (it.id == ch.monId) msg("C'est le chef.") else { sel = null; ch.retirer(it.id) } } }
            bouton(c, "Libérer la tablette choisie (elle quitte le mur)") { avec { if (it.id == ch.monId) msg("C'est le chef.") else { sel = null; ch.liberer(it.id) } } }

            texte(c, "Effacer les bords", 18f, cAccent)
            texte(c, "Les bords de chaque tablette (en mm) font que l'image continue derrière le cadre au lieu d'être coupée. Règle côté par côté pour la tablette choisie ; une tablette collée à une autre garde sa place contre elle.", 14f)
            tReglage = texte(c, "", 14f, cTexte)
            paire(c, "Bord gauche", { avec { ch.changerBord(it.id, 0, -1.0) } }, { avec { ch.changerBord(it.id, 0, 1.0) } })
            paire(c, "Bord du haut", { avec { ch.changerBord(it.id, 1, -1.0) } }, { avec { ch.changerBord(it.id, 1, 1.0) } })
            paire(c, "Bord droit", { avec { ch.changerBord(it.id, 2, -1.0) } }, { avec { ch.changerBord(it.id, 2, 1.0) } })
            paire(c, "Bord du bas", { avec { ch.changerBord(it.id, 3, -1.0) } }, { avec { ch.changerBord(it.id, 3, 1.0) } })
            paire(c, "Bords par défaut, toutes les tablettes (2 mm)", { ch.changerMarge(ch.marge - 2) }, { ch.changerMarge(ch.marge + 2) })
            bouton(c, "Identifier : un grand numéro sur chaque écran") { ch.identifier() }
        }

        // ----- applis dans le mur -----
        texte(c, "Applis dans le mur", 18f, cAccent)
        texte(c, "Dans l'accueil du mur, la tuile « Applis » ouvre une appli de la tablette que tu touches : elle apparaît dans une fenêtre que tu glisses d'une tablette à l'autre (appui long ou barre du haut). Un double tapotement la remet en plein écran sur sa tablette.", 14f)
        val tAccord = texte(c, "", 14f, cTexte)
        tAccord.text = "Accord de capture : " + (if (AppliHote.captureActive()) "donné, valable tant qu'Entiti tourne." else "pas encore demandé (il le sera une seule fois, au premier lancement d'une appli).") +
            "\nToucher à distance (accessibilité) : " + (if (EntitiAccessibilite.activee(this)) "activé." else "à activer, une seule fois.")
        if (!EntitiAccessibilite.activee(this)) bouton(c, "Activer le toucher à distance : ouvrir les réglages d'accessibilité") {
            try { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Throwable) { msg("Réglage indisponible sur cette tablette.") }
        }
        if (AppliHote.captureActive()) bouton(c, "Arrêter le partage d'écran de cette tablette") { AppliHote.arreterCapture(); construire() }

        // ----- bulles et détachement -----
        texte(c, "Bulles et détachement automatique", 18f, cAccent)
        texte(c, "Quand une tablette s'éloigne (proximité mesurée en Bluetooth, sinon d'après la qualité du Wi-Fi), elle se détache doucement du grand écran et redevient une bulle. Une bulle collée au chef (Bluetooth) s'intègre toute seule.", 14f)
        val auto = prefs.getBoolean("mur_sep_auto", true)
        bouton(c, if (auto) "Séparation automatique : oui (toucher pour changer)" else "Séparation automatique : non (toucher pour changer)") { prefs.edit().putBoolean("mur_sep_auto", !auto).apply(); construire() }
        val seuil = prefs.getInt("mur_sep_seuil", 20)
        paire(c, "Se détache sous $seuil % de proximité", { prefs.edit().putInt("mur_sep_seuil", Math.max(5, seuil - 5)).apply(); construire() }, { prefs.edit().putInt("mur_sep_seuil", Math.min(80, seuil + 5)).apply(); construire() })
        val delai = prefs.getInt("mur_sep_delai", 10)
        paire(c, "…après $delai secondes", { prefs.edit().putInt("mur_sep_delai", Math.max(5, delai - 5)).apply(); construire() }, { prefs.edit().putInt("mur_sep_delai", Math.min(60, delai + 5)).apply(); construire() })

        // ----- qualité -----
        texte(c, "Qualité des effets", 18f, cAccent)
        texte(c, "« Auto » allège tout seul les effets d'une tablette qui peine. Sur une tablette faible, les effets lourds (écosystème, bulles détaillées) sont coupés.", 14f)
        val qc = ch?.qualiteChoisie() ?: (prefs.getString("mur_qualite", "auto") ?: "auto")
        for ((cle, nom) in listOf("auto" to "Auto (conseillé)", "haute" to "Haute : tous les effets", "moyenne" to "Moyenne : effets allégés", "basse" to "Basse : sans écosystème")) {
            bouton(c, nom + (if (qc == cle) "  (choisi)" else "")) {
                if (ch != null) ch.choisirQualite(cle) else prefs.edit().putString("mur_qualite", cle).apply()
                construire()
            }
        }

        // ----- santé -----
        texte(c, "Santé de chaque tablette", 18f, cAccent)
        tSante = texte(c, "", 14f, cTexte)

        // ----- veille et réveil -----
        texte(c, "Veille et réveil", 18f, cAccent)
        texte(c, "Entiti démarre toute seule avec la tablette et reste discret en fond (la liaison reste vivante écran éteint si la tablette est branchée). Ouvrir Entiti sur une tablette l'ouvre sur toutes les autres.", 14f)
        val reveil = prefs.getBoolean("mur_reveil", true)
        bouton(c, if (reveil) "Ouvrir Entiti ici l'ouvre partout : oui (toucher pour changer)" else "Ouvrir Entiti ici l'ouvre partout : non (toucher pour changer)") { prefs.edit().putBoolean("mur_reveil", !reveil).apply(); construire() }
        val veille = prefs.getBoolean("mur_veille_active", true)
        bouton(c, if (veille) "Garder la liaison écran éteint : oui (toucher pour changer)" else "Garder la liaison écran éteint : non (toucher pour changer)") {
            prefs.edit().putBoolean("mur_veille_active", !veille).apply()
            Dormance.ajuster(this)
            construire()
        }
        if (ch != null) bouton(c, "Réveiller toutes les tablettes maintenant") { ch.reveil(); msg("Réveil envoyé.") }
        bouton(c, "Rester joignable en veille : autoriser Entiti à ignorer l'économie d'énergie") {
            try { startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(Uri.parse("package:$packageName"))) }
            catch (e: Throwable) { msg("Réglage indisponible sur cette tablette.") }
        }

        // ----- auto-test -----
        texte(c, "Auto-test et rapport de santé", 18f, cAccent)
        texte(c, "Toutes les 10 secondes, Entiti vérifie sa liaison, sa mémoire et son Wi-Fi, et répare ce qu'il peut (c'est écrit dans le journal). Tu peux aussi lancer l'auto-test à la main.", 14f)
        val tTest = texte(c, "Touche le bouton pour voir le rapport.", 14f, cTexte)
        bouton(c, "Lancer l'auto-test maintenant") {
            tTest.text = "Auto-test en cours…"
            Thread {
                val l = AutoSoin.test(this)
                runOnUiThread { tTest.text = l.joinToString("\n") { (if (it.ok) "OK    " else "À RÉPARER    ") + it.texte } }
            }.start()
        }

        // ----- journal -----
        texte(c, "Journal", 18f, cAccent)
        tJournal = texte(c, "", 13f, cGris)
        bouton(c, "Effacer le journal") { Journal.effacer(); maj() }

        texte(c, "Version", 18f, cAccent)
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
        texte(c, "Entiti $version", 15f, cTexte)
        bouton(c, "Retour") { finish() }

        maj()
        minuteur = object : Runnable {
            override fun run() {
                if (Mur.chef !== chefVu) { construire(); return }
                maj()
                ui.postDelayed(this, 1500)
            }
        }
        ui.postDelayed(minuteur!!, 1500)
    }

    private fun nomRole(): String = when {
        Mur.role(this).isEmpty() -> "hors du mur"
        Mur.chef != null -> "chef du grand écran"
        Mur.moteur?.estBulle == true -> "bulle (en attente d'intégration)"
        else -> "écran en plus"
    }

    private fun maj() {
        val ch = Mur.chef
        val chef = Reunion.chef()
        tChef?.text = "Cette tablette : " + nomRole() + "\nChef actuel : " +
            (if (ch != null) "cette tablette" else chef?.nom ?: "aucun pour l'instant") +
            (if (chef != null) " (puissance " + chef.score + ")" else "") +
            "\nPuissance de cette tablette : " + Reunion.score +
            (if (Reunion.cid.isEmpty()) "\nChoix : automatique, la plus puissante." else "\nChoix : imposé d'un geste.") +
            (Reunion.presents().joinToString("") { "\n• " + it.nom + " — puissance " + it.score + " — proximité " + Reunion.proximite(it.id) + " %" })
        if (ch != null) {
            val e = ch.plan.firstOrNull { it.id == sel }
            tSel?.text = if (e == null) "Aucune tablette choisie dans le plan." else "Choisie : " + e.nom + " — " + e.diag + " pouces, tournée de " + e.rot + "°" +
                (if (e.detache) ", en bulle" else "") + (if (e.couche > 0) ", posée par-dessus" else "")
            val b = e?.bords
            tReglage?.text = if (e == null) "Choisis une tablette dans le plan pour régler ses bords." else if (b == null) "Bords de « " + e.nom + " » : " + ch.marge.toInt() + " mm partout (réglage par défaut)."
                else "Bords de « " + e.nom + " » : gauche " + b[0].toInt() + ", haut " + b[1].toInt() + ", droite " + b[2].toInt() + ", bas " + b[3].toInt() + " mm."
            plan?.choisi = sel
            plan?.invalidate()
            val sb = StringBuilder()
            for (x in ch.plan) {
                if (x.detache && !x.connecte) continue
                val r = ch.sante[x.id]
                val vieux = r != null && ch.moteur.maintenant() - r.optLong("_t") > 8000
                sb.append("• ").append(x.nom).append(if (x.id == ch.monId) " (chef)" else if (x.detache) " (bulle)" else "").append(if (!x.connecte) " — absente" else "")
                    .append("\n   ").append(if (x.connecte) Sante.ligne(r, vieux) else "pas de mesure").append("\n")
            }
            tSante?.text = sb.toString().trimEnd()
        } else {
            val m = Mur.moteur
            val rtt = Mur.client?.rtt ?: 0L
            tSante?.text = if (m == null) "Pas de mesure." else "• Cette tablette\n   " + Sante.ligne(Sante.rapport(this, m, rtt), false) + "\nLes autres tablettes se voient sur le chef."
        }
        val l = Journal.dernieres(40)
        tJournal?.text = if (l.isEmpty()) "Rien pour l'instant." else l.joinToString("\n")
    }
}
