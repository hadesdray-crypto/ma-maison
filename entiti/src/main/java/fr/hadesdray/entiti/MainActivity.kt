package fr.hadesdray.entiti

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Entiti : l'enveloppe qui relie les tablettes et mêle leurs interfaces comme un seul écran.
 * Ma Maison est le premier contenu accroché dedans (fenêtre « Ma Maison » du bureau, et « Ma Maison complète » en un toucher).
 * Rôle de la tablette : chef (il a la main), écran en plus (plein écran noir qui attend le chef), ou aucun.
 * Rassembler : un seul bureau étalé sur tous les écrans. Séparer : chaque tablette est indépendante (Ma Maison complète).
 */
class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("entiti", Context.MODE_PRIVATE) }
    private lateinit var hote: FrameLayout
    private lateinit var miseAJour: MiseAJour
    private var murCouche: MurCouche? = null
    private var murMasque = -1
    private var murRafraichir: (() -> Unit)? = null
    private var murSel: String? = null
    private var dernierMode = ""
    private var minuteur: Runnable? = null

    private val cFond = Color.parseColor("#12161F")
    private val cCarte = Color.parseColor("#1E2533")
    private val cAccent = Color.parseColor("#F2B544")
    private val cTexte = Color.parseColor("#F3F5F9")
    private val cGris = Color.parseColor("#9AA4B5")
    private val cVert = Color.parseColor("#6FCF97")
    private val cRouge = Color.parseColor("#EB5757")

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private val grand: Boolean get() = resources.configuration.smallestScreenWidthDp >= 600
    private fun taille(t: Float): Float = if (grand) t * 1.25f else t

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Mur.migrer(applicationContext)
        hote = CadreZone(this)
        hote.setBackgroundColor(cFond)
        setContentView(hote)
        window.statusBarColor = cFond
        window.navigationBarColor = cFond
        Mur.demarrer(applicationContext)
        LiaisonService.synchroniser(applicationContext)
        miseAJour = MiseAJour(this)
        miseAJour.surResultat = { accueil() }
        Mur.surRole = { surRole() }
        brancherMur()
        accueil()
        demanderAccesUneFois()
        miseAJour.verifier(false)
        ui.postDelayed({ essaiMur(intent) }, 1500)
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
        if (i.getBooleanExtra("montrer", false)) { murMasque = -1; majMurCouche() }
        essaiMur(i)
    }

    override fun onPause() {
        PremierPlan.pause(this)
        super.onPause()
    }

    override fun onDestroy() {
        Mur.surRole = null
        super.onDestroy()
    }

    /** Le rôle de la tablette a changé (elle devient chef, ou écran en plus d'un autre chef) ou le mode a changé. */
    private fun surRole() {
        if (isFinishing || !::hote.isInitialized) return
        brancherMur()
        majMurCouche()
        if (Mur.estEcran() && Mur.moteur?.lie == true && Mur.mode(this) == "rassembler" && !Mur.reveilSuspendu()) try { startActivity(Intent(this, EcranPlusActivity::class.java)) } catch (e: Throwable) { }
        accueil()
    }

    override fun onResume() {
        super.onResume()
        PremierPlan.reprise(this)
        if (::hote.isInitialized) appliquerEcran()
        // ouvrir Entiti ici l'ouvre sur toutes les tablettes (réveil à distance)
        ui.postDelayed({ if (!isFinishing) Mur.annoncerOuverture(applicationContext) }, 2500)
    }

    override fun onWindowFocusChanged(a: Boolean) { super.onWindowFocusChanged(a); if (a && ::hote.isInitialized) appliquerEcran() }

    private fun demanderAccesUneFois() {
        if (prefs.getBoolean("acces_demandes", false)) return
        prefs.edit().putBoolean("acces_demandes", true).apply()
        // micro (visualisation de la musique) et Bluetooth/position (distance entre tablettes) : demandés une seule fois
        if (Build.VERSION.SDK_INT >= 23) {
            val voulus = (listOf(Manifest.permission.RECORD_AUDIO) + Proximite.droits()).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (voulus.isNotEmpty()) requestPermissions(voulus.toTypedArray(), 1)
        }
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        Proximite.demarrer(applicationContext)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (murCouche != null) { masquerMur(); accueil(); return }
        proposerQuitter()
    }

    private var dlgQuitter: AlertDialog? = null

    /** À l'accueil, la flèche retour propose de fermer l'appli. */
    private fun proposerQuitter() {
        if (dlgQuitter?.isShowing == true || isFinishing) return
        dlgQuitter = AlertDialog.Builder(this)
            .setTitle("Quitter l'application ?")
            .setMessage("Tu veux fermer Entiti ?")
            .setNegativeButton("Rester", null)
            .setPositiveButton("Quitter") { _, _ -> finishAffinity() }
            .show()
        dlgQuitter?.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(Color.parseColor("#1565C0"))
    }

    // ---------- fenêtre : plein écran quand le grand écran est affiché ----------

    @Suppress("DEPRECATION")
    private fun appliquerEcran() {
        if (murCouche != null) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            window.decorView.systemUiVisibility = 0
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // ---------- relier le chef à l'affichage ----------

    private fun brancherMur() {
        val ch = Mur.chef ?: return
        dernierMode = ch.mode
        ch.surChangement = {
            ui.post {
                if (!isFinishing) {
                    majMurCouche()
                    murRafraichir?.invoke()
                    if (dernierMode != ch.mode) { dernierMode = ch.mode; accueil() }
                }
            }
        }
        ui.post { majMurCouche() }
    }

    private fun masquerMur() { murMasque = Mur.chef?.numeroBureau ?: -1; majMurCouche() }

    /** Montre (ou retire) le bureau sur cette tablette quand elle est le chef et que le mur est rassemblé. */
    private fun majMurCouche() {
        if (!::hote.isInitialized) return
        val ch = Mur.chef
        val veut = ch != null && ch.mode == "rassembler" && ch.bureau != null && prefs.getBoolean("mur_chef_affiche", true) && ch.numeroBureau != murMasque
        if (veut && murCouche == null) {
            val m = Mur.moteur ?: return
            val k = MurCouche(this, m) { masquerMur() }
            hote.addView(k, FrameLayout.LayoutParams(-1, -1))
            murCouche = k
            appliquerEcran()
        } else if (!veut && murCouche != null) {
            hote.removeView(murCouche)
            murCouche = null
            appliquerEcran()
        }
    }

    /** Commandes pour les essais automatiques (adb). */
    private fun essaiMur(i: Intent?) {
        val a = i?.getStringExtra("murEssai") ?: return
        if (a == "maj") { i.removeExtra("murEssai"); AutoMaj.verifier(applicationContext, true); return }
        if (a == "autotest") { i.removeExtra("murEssai"); Autotest.lancer(applicationContext); return }
        if (a.startsWith("liaison-") || a == "detecteur-visage") { i.removeExtra("murEssai"); LiaisonEssai.executer(a, i.getStringExtra("url") ?: "", this); return }
        val ch = Mur.chef ?: return
        i.removeExtra("murEssai")
        val u = i.getStringExtra("url") ?: ""
        when (a) {
            "eco" -> ch.lancerEco()
            "video" -> ch.lancerVideo(u, "Essai", false, false)
            "photos" -> ch.lancerPhotos(u.split(","), true)
            "musique" -> ch.lancerMusique(u, "Essai", false)
            "fermer" -> ch.fermerMedias()
            "separer", "rassembler" -> ch.fixerMode(a)
            "identifier" -> ch.identifier()
            "reveil" -> ch.reveil()
            "detacher" -> ch.detacher(u, "essai")
            "integrer" -> ch.integrerEcran(u)
            "flux" -> ch.ouvrirFlux(u, "PC d'essai")
            "nav" -> ch.ouvrirNav(u.ifEmpty { "photos" })
            "zoom" -> ch.fixerZoom(u.toDoubleOrNull() ?: 1.0, 0.0, 0.0)
            "pince2", "trait", "glisser-rect", "peche", "tap-circuit" -> ch.essaiGestes(a, u)
            "scene" -> ch.fixerScene(u)
            "theme" -> ch.hubClient(ch.monId, org.json.JSONObject().put("a", "theme").put("v", u))
            "hub-prof" -> ch.hubClient(ch.monId, org.json.JSONObject().put("a", "prof").put("v", u.toDoubleOrNull() ?: 0.0))
            // essais : ouvrir une appli (url = paquet, hote = tablette, par défaut le chef), liste des applis, fenêtre posée à un endroit du mur
            "appli" -> ch.lancerAppli(i.getStringExtra("hote") ?: ch.monId, u, i.getStringExtra("nom") ?: "Appli d'essai")
            "applis" -> ch.ouvrirApplis(i.getStringExtra("hote") ?: ch.monId)
            "poser-appli" -> ch.poserAppliEssai(i.getStringExtra("x")?.toDoubleOrNull() ?: 0.0, i.getStringExtra("y")?.toDoubleOrNull() ?: 0.0, i.getStringExtra("w")?.toDoubleOrNull() ?: 0.0)
        }
    }

    // ---------- briques d'écran ----------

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

    private fun msg(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun saisir(titre: String, valeur: String, ok: (String) -> Unit) {
        val e = EditText(this)
        e.setText(valeur)
        val c = FrameLayout(this)
        c.setPadding(dp(20), dp(8), dp(20), 0)
        c.addView(e)
        AlertDialog.Builder(this).setTitle(titre).setView(c)
            .setPositiveButton("Valider") { _, _ -> ok(e.text.toString()) }
            .setNegativeButton("Annuler", null).create().also { it.show(); ZoneAbimee.cadrer(this, it) }
    }

    /** Petit « ? » : signaler une erreur à l'endroit exact (adresse du signalement à compléter plus tard). */
    private fun signaler() {
        val e = EditText(this)
        e.hint = "Qu'est-ce qui ne va pas ?"
        val c = FrameLayout(this)
        c.setPadding(dp(20), dp(8), dp(20), 0)
        c.addView(e)
        AlertDialog.Builder(this).setTitle("Signaler un problème (page : Entiti)").setView(c)
            .setPositiveButton("Envoyer") { _, _ ->
                val adresse = ""
                val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$adresse"))
                i.putExtra(Intent.EXTRA_SUBJECT, "Entiti — signalement")
                i.putExtra(Intent.EXTRA_TEXT, e.text.toString())
                try { startActivity(i) } catch (x: Exception) { msg("Aucune appli de courrier sur cet appareil.") }
            }
            .setNegativeButton("Annuler", null).create().also { it.show(); ZoneAbimee.cadrer(this, it) }
    }

    private fun maMaisonInstallee(): Boolean = packageManager.getLaunchIntentForPackage("fr.hadesdray.mamaison") != null

    private fun ouvrirMaMaison() {
        val i = packageManager.getLaunchIntentForPackage("fr.hadesdray.mamaison")
        if (i == null) msg("Ma Maison n'est pas installée sur cette tablette.") else try { startActivity(i) } catch (e: Throwable) { }
    }

    private fun page(): LinearLayout {
        minuteur?.let { ui.removeCallbacks(it) }
        minuteur = null
        murRafraichir = null
        val racine = LinearLayout(this)
        racine.orientation = LinearLayout.VERTICAL
        racine.setBackgroundColor(cFond)
        val entete = LinearLayout(this)
        entete.gravity = Gravity.CENTER_VERTICAL
        entete.setPadding(dp(12), dp(10), dp(8), dp(6))
        val t = TextView(this)
        t.text = "Entiti"; t.setTextColor(cTexte); t.textSize = taille(24f); t.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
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
        // remplace la page précédente (la couche du bureau reste au-dessus)
        if (hote.childCount > 0 && hote.getChildAt(0) !is MurCouche) hote.removeViewAt(0)
        hote.addView(racine, 0, FrameLayout.LayoutParams(-1, -1))
        return c
    }

    // ---------- la page d'Entiti ----------

    private fun accueil() {
        if (!::hote.isInitialized) return
        val c = page()
        val role = Mur.role(this)
        texte(c, "Entiti relie tes tablettes et mêle leurs interfaces comme un seul grand écran. Ma Maison est le premier contenu accroché dedans.", 15f)

        texte(c, "Cette tablette dans le mur", 18f, cAccent)
        val statut = texte(c, "", 15f, cTexte)
        val voisins = texte(c, "", 14f, cGris)
        var roleVu = Mur.chef != null
        minuteur = object : Runnable {
            override fun run() {
                val ch0 = Mur.chef
                val rl = Mur.role(this@MainActivity)
                statut.text = (when {
                    rl.isEmpty() -> "Cette tablette ne fait pas partie du mur."
                    ch0 != null -> "Cette tablette est le CHEF du grand écran."
                    Mur.moteur?.lie == true && Mur.moteur?.estBulle == true -> "Cette tablette est une BULLE sur le grand écran (chef : " + (Mur.moteur?.nomChef ?: "") + "). Sur le chef, touche la bulle ou glisse-la dans le grand écran : elle s'y intègre."
                    Mur.moteur?.lie == true -> "Cette tablette est un écran en plus. Chef : " + (Mur.moteur?.nomChef ?: "")
                    else -> "Recherche des autres tablettes sur le Wi-Fi… rien à saisir."
                }) + "\nPuissance de cette tablette : " + Reunion.score +
                    (if (Reunion.cid.isEmpty()) "\nChef choisi automatiquement : la tablette la plus puissante." else "\nChef imposé d'un geste (toucher « Chef automatique » pour revenir au choix automatique).")
                val l = Reunion.presents()
                voisins.text = if (rl.isEmpty()) "" else if (l.isEmpty()) "Aucune autre tablette en vue pour l'instant." else
                    "Autres tablettes en vue :\n" + l.joinToString("\n") { "• " + it.nom + " — puissance " + it.score + (if (it.id == Reunion.chefId) " — chef" else "") + " — Wi-Fi " + it.qualite + " %" }
                if ((Mur.chef != null) != roleVu) { roleVu = Mur.chef != null; accueil(); return }
                ui.postDelayed(this, 1500)
            }
        }
        minuteur?.run()
        bouton(c, "Devenir le chef maintenant (un geste)") { Mur.definirRole(this, "auto"); Reunion.imposerChef(Reunion.idMoi()); msg("Cette tablette prend la main du grand écran.") }
        bouton(c, "Chef automatique : la tablette la plus puissante") { Mur.definirRole(this, "auto"); Reunion.imposerChef(""); msg("Le chef est de nouveau choisi tout seul.") }
        texte(c, "Réglages avancés du rôle", 15f, cGris)
        fun marque(r: String) = if (role == r) "  (choisi)" else ""
        bouton(c, "Toujours chef, même si une tablette plus puissante arrive" + marque("chef")) { Mur.definirRole(this, "chef"); murMasque = -1; accueil() }
        bouton(c, "Toujours écran en plus, jamais chef" + marque("ecran")) { Mur.definirRole(this, "ecran"); accueil() }
        bouton(c, "Cette tablette ne fait pas partie du mur" + marque("")) { Mur.definirRole(this, ""); majMurCouche(); accueil() }
        if (role != "auto") bouton(c, "Rejoindre le mur : tout est automatique") { Mur.definirRole(this, "auto"); accueil() }
        bouton(c, "Réglages du mur : plan, bords, santé, qualité, journal") { startActivity(Intent(this, ReglagesActivity::class.java)) }
        if (Mur.estEcran() && Mur.moteur?.estBulle != true) ecranEnPlus(c)
        if (Mur.chef != null) chef(c)

        texte(c, "Ma Maison", 18f, cAccent)
        texte(c, if (maMaisonInstallee()) "Ma Maison est installée : elle s'ouvre en entier d'un toucher." else "Ma Maison n'est pas installée sur cette tablette.", 15f, cTexte)
        bouton(c, "Ouvrir Ma Maison complète") { ouvrirMaMaison() }

        texte(c, "PC de la maison", 18f, cAccent)
        texte(c, "Entiti lit les vidéos, photos et musiques du PC de la maison (comme Ma Maison).", 14f)
        bouton(c, "Indiquer l'adresse du PC à la main") {
            saisir("Adresse du PC (ex. 192.168.1.41)", prefs.getString("passerelle_manuelle", "") ?: "") {
                prefs.edit().putString("passerelle_manuelle", it.trim()).remove("passerelle").apply()
                Passerelle.adresse = null
            }
        }

        texte(c, "Mises à jour", 18f, cAccent)
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
        texte(c, "Version installée : $version", 16f, cTexte)
        val derniere = prefs.getLong("maj_verifiee", 0)
        texte(c, if (derniere == 0L) "Pas encore vérifié." else "Dernière vérification : " + SimpleDateFormat("d MMM yyyy 'à' HH:mm", Locale.FRANCE).format(Date(derniere)), 14f)
        val dispo = MiseAJour.disponible(this)
        if (dispo != null) {
            texte(c, "Une nouvelle version est disponible : " + dispo.optString("nom"), 16f, cVert)
            bouton(c, "Voir ce qui change et mettre à jour") { miseAJour.proposerDisponible() }
        } else texte(c, "Tu as la dernière version.", 15f, cVert)
        bouton(c, "Vérifier maintenant") { miseAJour.verifier(true) }
    }

    private fun ecranEnPlus(c: LinearLayout) {
        val rassemble = Mur.mode(this) != "separer"
        texte(c, "Écran en plus", 18f, cAccent)
        texte(c, "Mode : " + (if (rassemble) "rassemblé (un seul grand écran)" else "séparé (chaque tablette est indépendante)"), 15f, cTexte)
        val gros = bouton(c, if (rassemble) "Séparer les tablettes" else "Rassembler les tablettes") { Mur.demander(if (rassemble) "separer" else "rassembler"); msg("Demande envoyée au chef…") }
        gros.textSize = taille(20f); gros.setPadding(dp(16), dp(22), dp(16), dp(22))
        bouton(c, "Adresse du chef à la main (si la recherche ne trouve rien)") {
            saisir("Adresse du chef (ex. 192.168.1.50)", prefs.getString("mur_chef_adresse", "") ?: "") {
                prefs.edit().putString("mur_chef_adresse", it.trim()).apply(); msg("Retenu. La liaison se refait toute seule.")
            }
        }
    }

    private fun chef(c: LinearLayout) {
        val ch = Mur.chef ?: return
        texte(c, "Rassembler ou séparer", 18f, cAccent)
        val etatMode = texte(c, "", 15f, cTexte)
        val gros = bouton(c, "") { ch.fixerMode(if (ch.mode == "rassembler") "separer" else "rassembler") }
        gros.textSize = taille(22f); gros.setPadding(dp(16), dp(26), dp(16), dp(26))

        texte(c, "Les écrans", 18f, cAccent)
        val liste = LinearLayout(this)
        liste.orientation = LinearLayout.VERTICAL
        c.addView(liste)
        texte(c, "Une nouvelle tablette apparaît en bulle sur le grand écran : touche-la ou glisse-la vers le bord où tu la veux. Le plan, les bords et la santé sont dans « Réglages du mur ».", 14f)
        bouton(c, "Identifier : un grand numéro sur chaque écran") { ch.identifier() }

        if (Scenes.permises.size > 1) texte(c, "Scène du mur", 18f, cAccent)
        if (Scenes.permises.size > 1) texte(c, "Scène actuelle : " + ch.moteur.scene + ". Le chef (sans place sur le mur) pilote ; les autres tablettes montrent la scène.", 14f)
        if (Scenes.ok("hublot") || Scenes.ok("circuit") || Scenes.ok("robot")) bouton(c, "Bureau (fenêtres, vidéos, applis)") { ch.fixerScene("bureau"); accueil() }
        if (Scenes.ok("hublot")) bouton(c, "Hublot : une fenêtre sur un décor en profondeur") { ch.fixerScene("hublot"); accueil() }
        if (Scenes.ok("hublot")) bouton(c, "Hublot : décor sous-marin") { ch.hubClient(ch.monId, org.json.JSONObject().put("a", "theme").put("v", "sous-marin")); ch.fixerScene("hublot"); accueil() }
        if (Scenes.ok("hublot")) bouton(c, "Hublot : décor spatial (Voie lactée ESO)") { ch.hubClient(ch.monId, org.json.JSONObject().put("a", "theme").put("v", "espace")); ch.fixerScene("hublot"); accueil() }
        if (Scenes.ok("hublot")) bouton(c, "Hublot : spectateur plus loin (+10 cm)") { ch.hubClient(ch.monId, org.json.JSONObject().put("a", "dist").put("v", ch.moteur.hub.distance + 100.0)) }
        if (Scenes.ok("hublot")) bouton(c, "Hublot : spectateur plus près (−10 cm)") { ch.hubClient(ch.monId, org.json.JSONObject().put("a", "dist").put("v", ch.moteur.hub.distance - 100.0)) }
        if (Scenes.ok("circuit")) bouton(c, "Circuit : le chef est le cerveau, les tablettes sont reliées") { ch.fixerScene("circuit"); accueil() }
        if (Scenes.ok("robot")) bouton(c, "Robot : un personnage, des tablettes qui s'y clipsent") { ch.fixerScene("robot"); accueil() }
        bouton(c, "Recaler les tablettes par un trait (une minute)") { ch.recalerParTrait() }

        texte(c, "Le bureau partagé", 18f, cAccent)
        bouton(c, "Ouvrir les vidéos du PC sur le mur") { murMasque = -1; ch.ouvrirNav("videos") }
        bouton(c, "Ouvrir les photos du PC sur le mur") { murMasque = -1; ch.ouvrirNav("photos") }
        bouton(c, "Ouvrir la musique du PC sur le mur") { murMasque = -1; ch.ouvrirNav("musique") }
        bouton(c, "Écosystème : poissons vivants en fond du bureau") { ch.basculerFond() }
        bouton(c, "Écrans des PC et caméras sur le mur (programme « Entiti PC »)") {
            msg("Recherche des PC sur le réseau…")
            Thread {
                val l = FluxPcRecherche.chercher(this)
                runOnUiThread {
                    if (l.isEmpty()) msg("Aucun PC trouvé. Lance « Entiti PC » sur l'ordinateur, ou ajoute son adresse juste en dessous.")
                    else { murMasque = -1; for (t in l) ch.ouvrirFlux(t.url, t.nom); msg(l.size.toString() + " écran(s) ouvert(s) sur le mur.") }
                }
            }.start()
        }
        bouton(c, "Ajouter l'adresse d'un PC ou d'une caméra du réseau") {
            val p = getSharedPreferences("entiti", MODE_PRIVATE)
            saisir("Adresses (une par PC ou caméra, séparées par un espace)", p.getString("flux_manuels", "") ?: "") { p.edit().putString("flux_manuels", it.trim()).apply() }
        }
        texte(c, "Sources réseau et applis", 18f, cAccent)
        val srcs = (prefs.getString("mur_sources", "") ?: "").split("\n").filter { it.contains("|") }
        for (ligne in srcs) {
            val nom = ligne.substringBefore("|"); val adr = ligne.substringAfter("|")
            bouton(c, "Ouvrir sur le mur : $nom") { murMasque = -1; ch.lancerVideo(adr, nom, false, false) }
        }
        bouton(c, "Ajouter une caméra ou un flux (adresse rtsp://, http://…)") {
            saisir("Nom puis adresse, séparés par un espace (ex : Jardin rtsp://192.168.1.20/flux)", "") { t ->
                val i = t.trim().lastIndexOf(' ')
                if (i > 0) { val l = t.trim().substring(0, i).trim() + "|" + t.trim().substring(i + 1); prefs.edit().putString("mur_sources", ((prefs.getString("mur_sources", "") ?: "") + "\n" + l).trim()).apply(); accueil() }
                else msg("Écris le nom, un espace, puis l'adresse.")
            }
        }
        if (srcs.isNotEmpty()) bouton(c, "Vider la liste des sources") { prefs.edit().remove("mur_sources").apply(); accueil() }
        bouton(c, "Lancer une appli de cette tablette dans une fenêtre du mur") {
            val pm = packageManager
            val l = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .filter { it.activityInfo.packageName != packageName }.sortedBy { it.loadLabel(pm).toString().lowercase() }
            val noms = l.map { it.loadLabel(pm).toString() }.toTypedArray()
            android.app.AlertDialog.Builder(this).setTitle("Quelle appli ?").setItems(noms) { _, i ->
                val pq = l[i].activityInfo.packageName
                if (ch.bureau != null && ch.mode == "rassembler") { murMasque = -1; majMurCouche(); ch.lancerAppli(ch.monId, pq, l[i].loadLabel(pm).toString()) }
                else try { startActivity(pm.getLaunchIntentForPackage(pq)) } catch (e: Throwable) { msg("Impossible de lancer cette appli.") }
            }.setNegativeButton("Annuler", null).create().also { it.show(); ZoneAbimee.cadrer(this, it) }
        }
        bouton(c, "Fermer les vidéos, photos et musiques") { ch.fermerMedias() }
        bouton(c, "Bureau neuf (remet tout en place)") { murMasque = -1; ch.reinitialiserBureau() }
        val sonTous = prefs.getBoolean("mur_son_tous", false)
        bouton(c, if (sonTous) "Son sur toutes les tablettes : oui (toucher pour changer)" else "Son sur le chef seulement (toucher pour changer)") {
            prefs.edit().putBoolean("mur_son_tous", !sonTous).apply(); accueil()
        }
        val remplir = prefs.getBoolean("mur_remplir", false)
        bouton(c, if (remplir) "Vidéo : remplir la fenêtre, image recadrée (toucher pour changer)" else "Vidéo : image entière, avec des bandes noires (toucher pour changer)") {
            prefs.edit().putBoolean("mur_remplir", !remplir).apply(); accueil()
        }
        val aff = prefs.getBoolean("mur_chef_affiche", true)
        bouton(c, if (aff) "Cette tablette montre aussi sa part du bureau : oui" else "Cette tablette montre aussi sa part du bureau : non") {
            prefs.edit().putBoolean("mur_chef_affiche", !aff).apply(); murMasque = -1; majMurCouche(); accueil()
        }
        if (ch.bureau != null && murCouche == null && ch.mode == "rassembler") bouton(c, "Afficher le bureau ici") { murMasque = -1; majMurCouche() }
        texte(c, "Les écrans en plus trouvent ce chef tout seuls sur le Wi-Fi. Si besoin, port de liaison : " + ch.portTcp() + ".", 13f)

        murRafraichir = {
            etatMode.text = if (ch.mode == "rassembler") "Mode actuel : rassemblé — un seul bureau sur tous les écrans, cette tablette a la main." else "Mode actuel : séparé — chaque tablette est indépendante (Ma Maison complète)."
            gros.text = if (ch.mode == "rassembler") "Séparer : chaque tablette redevient indépendante" else "Rassembler : un seul grand écran"
            liste.removeAllViews()
            for ((i, e) in ch.plan.withIndex()) {
                val t = TextView(this)
                t.text = (i + 1).toString() + ". " + e.nom + " — " + e.wPx + "×" + e.hPx + ", " + e.diag + " pouces — " + (if (e.detache) (if (e.connecte) "en bulle" else "absent") else if (e.connecte) "connecté" else "absent")
                t.setTextColor(if (e.connecte) cVert else cRouge)
                t.textSize = taille(15f)
                t.setPadding(dp(6), dp(4), dp(6), dp(4))
                liste.addView(t)
            }
        }
        murRafraichir?.invoke()
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        if (murCouche == null) Mur.chef?.majTailleChef()
    }
}
