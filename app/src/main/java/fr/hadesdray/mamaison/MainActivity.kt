package fr.hadesdray.mamaison

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.BatteryManager
import java.util.Calendar
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.speech.RecognizerIntent
import android.speech.tts.Voice
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.ListView
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.TimePicker
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.max

/**
 * Ma Maison : une seule appli, en français, pour toute la maison.
 * Vidéos, photos et musique du PC ; lumières, volets, caméras, capteurs,
 * consommation, plannings, télé et enceintes par le moteur caché du PC.
 */
class MainActivity : Activity() {

    internal companion object {
        const val GRANDE = 2
        const val MOYENNE = 1
        const val PETITE = 0
    }

    // Couleurs : celles du thème choisi dans Réglages > Apparence (« Nuit », le visuel d'origine, par défaut)
    internal val th: Theme get() = Theme.choisi(prefs)
    private val cFond get() = th.fond
    private val cCarte get() = th.carte
    private val cCarteHaute get() = th.carteHaute
    private val cCarteActive get() = th.carteActive
    private val cAccent get() = th.accent
    private val cTexte get() = th.texte
    private val cGris get() = th.gris
    // Vert et rouge plus foncés sur le thème clair, pour rester lisibles sur fond blanc
    private val cVert get() = if (th.clair) Color.parseColor("#1E8E4E") else Color.parseColor("#6FCF97")
    private val cRouge get() = if (th.clair) Color.parseColor("#C62828") else Color.parseColor("#EB5757")

    internal val ui = Handler(Looper.getMainLooper())
    private val pile = ArrayList<() -> Unit>()
    private var ecranActuel = "Accueil"
    internal lateinit var passerelle: Passerelle
    private lateinit var moteur: Moteur
    private lateinit var smartLife: SmartLife
    internal lateinit var dyson: Dyson
    private lateinit var diffusion: Diffusion
    private lateinit var miseAJour: MiseAJour
    internal lateinit var reseau: ReseauMaison
    private lateinit var partages: Partages
    private lateinit var retro: Retro
    private lateinit var connexion: Connexion
    @Volatile private var dernierScan: List<AppareilReseau>? = null
    internal val prefs by lazy { getSharedPreferences("maison", Context.MODE_PRIVATE) }
    internal var minuteur: Runnable? = null
    internal var appareilsCache: List<Appareil>? = null

    // Sens du changement de page : 1 = on avance, -1 = on revient, 0 = on reste sur place (pas d'animation)
    private var sens = 0
    // Dossiers du PC déjà ouverts : réaffichés tout de suite, puis revérifiés en fond
    private class Connu(val base: String, val texte: String)
    private val dossiersConnus = HashMap<String, Connu>()
    private val positions = HashMap<String, IntArray>()

    // Voyants des tuiles : -1 = vérification en cours, 0 = non connecté, 1 = connecté
    private var etatPc = -1
    private var etatAppareils = -1
    private val voyants = HashMap<String, View>()

    // Tablette de salon : Ma Maison devient l'écran d'accueil de la tablette (Réglages > Tablette de salon)
    private val salon: Boolean get() = prefs.getBoolean("salon", false)

    private val modeTablette: Boolean
        get() = salon || prefs.getBoolean("tablette", resources.configuration.smallestScreenWidthDp >= 600)

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun taille(t: Float): Float = if (salon) t * 1.5f else if (modeTablette) t * 1.3f else t
    private fun grosse(v: Int): Int = dp(if (salon) v * 13 / 10 else v)

    // Écran de base : contenu de la page + robot + veille (le contenu change, le robot et la veille restent)
    private lateinit var hote: FrameLayout
    private var contenuActuel: View? = null
    private var robot: RobotVert? = null
    private var veille: Veille? = null
    private var dernierToucher = System.currentTimeMillis()
    private var largeurVue = 0

    override fun setContentView(view: View) {
        if (!::hote.isInitialized) { super.setContentView(view); return }
        contenuActuel?.let { hote.removeView(it) }
        hote.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
        contenuActuel = view
        majRobot(view.tag != "sansRobot")
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        hote = FrameLayout(this)
        // Android 15 : l'appli passe sous les barres du système, on laisse la place aux barres
        if (Build.VERSION.SDK_INT >= 35) hote.fitsSystemWindows = true
        super.setContentView(hote)
        appliquerBarres()
        passerelle = Passerelle(this)
        moteur = Moteur(this)
        smartLife = SmartLife(this)
        dyson = Dyson(this)
        diffusion = Diffusion(this)
        miseAJour = MiseAJour(this)
        Supports.init(this)
        miseAJour.surResultat = { if (ecranActuel == "Accueil" && pile.size == 1 && MiseAJour.disponible(this) != null) rafraichir() }
        MajJob.programmer(this)
        reseau = ReseauMaison(this)
        // Ouvrir l'icône Ma Maison (depuis l'accueil d'Android) efface le « mode Android » mémorisé
        if (intent?.hasCategory(Intent.CATEGORY_LAUNCHER) == true) Salon.poserModeAndroid(this, false)
        if (salon) Salon.proposerCommeAccueil(this, true)
        creerRobotEtVeille()
        largeurVue = resources.configuration.screenWidthDp
        partages = Partages(this)
        retro = Retro(this, partages)
        connexion = Connexion(this, partages)
        // Petit serveur de l'appli (relais des partages Windows, partage de ce téléphone)
        Relais.demarrer(this)
        if (Relais.partageActif(this)) demarrerPartage()
        demanderAccesUneFois()
        ouvrir("Accueil", ::accueil, racine = true)
        Surveillance.assurer(this)
        Tv.attach(this)   // télé : flèches de la télécommande, cadre blanc sur la tuile choisie
        miseAJour.verifier(false)
        if (intent?.getBooleanExtra("maj", false) == true) ui.postDelayed({ if (!isFinishing) miseAJour.proposerDisponible() }, 1500)
        // Sur la télé : YouPub TV arrive avec Ma Maison (proposée une seule fois, sinon par la tuile YouPub).
        val pr = getSharedPreferences("maison", MODE_PRIVATE)
        if (Tv.isTv(this) && packageManager.getLaunchIntentForPackage("fr.hadesdray.youpub.tv") == null && !pr.getBoolean("youpub_tv_propose", false)) {
            pr.edit().putBoolean("youpub_tv_propose", true).apply()
            ui.postDelayed({ if (!isFinishing) { message("Ma Maison installe YouPub TV : valide quand Android le demande."); miseAJour.installerYouPubTv() } }, 4000)
        }
    }

    // ---------- navigation ----------

    private fun ouvrir(nom: String, ecran: () -> Unit, racine: Boolean = false) {
        arreterMinuteur()
        if (recepteurBt != null) arreterRechercheBt()
        dyson.arreterReception()
        if (racine) pile.clear()
        pile.add(ecran)
        ecranActuel = nom
        sens = if (racine) 0 else 1
        ecran()
        sens = 0
    }

    @Deprecated("Flèche retour d'Android")
    override fun onBackPressed() {
        arreterMinuteur()
        if (recepteurBt != null) arreterRechercheBt()
        dyson.arreterReception()
        if (pile.size > 1) {
            pile.removeAt(pile.size - 1)
            sens = -1
            rafraichir()
            sens = 0
        } else {
            proposerQuitter()
        }
    }

    private var dlgQuitter: AlertDialog? = null

    /** À l'accueil, la flèche retour propose de fermer l'appli. */
    private fun proposerQuitter() {
        if (dlgQuitter?.isShowing == true || isFinishing) return
        dlgQuitter = AlertDialog.Builder(this)
            .setTitle("Quitter l'application ?")
            .setMessage("Tu veux fermer Ma Maison ?")
            .setNegativeButton("Rester", null)
            .setPositiveButton("Quitter") { _, _ -> finishAffinity() }
            .afficher()
        dlgQuitter?.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(Color.parseColor("#1565C0"))
    }

    /** Réaffiche l'écran du dessus de la pile. */
    private fun rafraichir() {
        if (pile.isNotEmpty()) {
            val e: () -> Unit = pile[pile.size - 1]
            e()
        }
    }

    private var ticClassique: Runnable? = null

    private fun arreterMinuteur() {
        ticClassique?.let { ui.removeCallbacks(it) }
        ticClassique = null
        minuteur?.let { ui.removeCallbacks(it) }
        minuteur = null
    }

    private var relancer = false

    override fun onPause() {
        super.onPause()
        essaimActif?.etat = Essaim.Etat.REPOS
        try { voix.arreter() } catch (e: Throwable) { }
        try { ecoute.arreter() } catch (e: Throwable) { }
        ui.removeCallbacks(tictacSalon)
        relancer = minuteur != null
        arreterMinuteur()
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
        if (i.hasCategory(Intent.CATEGORY_LAUNCHER)) Salon.poserModeAndroid(this, false)
        // « Accueil » pressé : on revient à la première page
        if (i.getStringExtra("ouvrir") == "salon") ouvrir("Tablette de salon", { ecranSalon() })
        if (i.getBooleanExtra("retourAccueil", false)) { veille?.cacher(); ouvrir("Accueil", ::accueil, racine = true) }
        if (i.getBooleanExtra("maj", false)) ui.postDelayed({ if (!isFinishing) miseAJour.proposerDisponible() }, 800)
    }

    override fun onResume() {
        super.onResume()
        // Vérification discrète à chaque retour dans l'appli (au plus une fois par heure)
        if (::miseAJour.isInitialized && System.currentTimeMillis() - prefs.getLong("maj_verifiee", 0) > 3600_000) miseAJour.verifier(false)
        if (relancer && pile.isNotEmpty()) rafraichir()
        relancer = false
        dernierToucher = System.currentTimeMillis()
        salonAppliquer()
        ui.removeCallbacks(tictacSalon)
        ui.post(tictacSalon)
    }

    override fun onWindowFocusChanged(a: Boolean) {
        super.onWindowFocusChanged(a)
        if (a) salonAppliquer()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        dernierToucher = System.currentTimeMillis()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        // Veille affichée : n'importe quelle touche la ferme
        val v = veille
        if (v != null && v.visible) {
            if (e.action == KeyEvent.ACTION_DOWN) { v.cacher(); dernierToucher = System.currentTimeMillis() }
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        // Rotation : la page se redessine pour la nouvelle largeur (colonnes des tuiles)
        if (::miseAJour.isInitialized && c.screenWidthDp != largeurVue) {
            largeurVue = c.screenWidthDp
            if (pile.isNotEmpty() && ecranActuel != "Photo") rafraichir()
            salonAppliquer()
        }
    }

    /** Barres du haut et du bas aux couleurs du thème (icônes foncées sur le thème clair). */
    private fun appliquerBarres() {
        window.statusBarColor = cFond
        window.navigationBarColor = cFond
        if (Build.VERSION.SDK_INT >= 23) {
            @Suppress("DEPRECATION")
            var f = window.decorView.systemUiVisibility and (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR).inv()
            if (th.clair) {
                f = f or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                if (Build.VERSION.SDK_INT >= 26) f = f or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = f
        }
    }

    private fun demanderAccesUneFois() {
        if (prefs.getBoolean("acces_demandes", false)) return
        prefs.edit().putBoolean("acces_demandes", true).apply()
        // micro (voix) et position (météo) : demandés une seule fois, ensemble
        if (Build.VERSION.SDK_INT >= 23) {
            val manque = arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_COARSE_LOCATION)
                .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (manque.isNotEmpty()) requestPermissions(manque.toTypedArray(), 1)
        }
    }

    // ---------- briques d'écran ----------

    /** Page avec en-tête (titre, retour, petit « ? ») et un contenu défilant. */
    private fun page(titre: String, sousTitre: String? = null, defilant: Boolean = true): LinearLayout {
        arreterMinuteur()
        val racine = LinearLayout(this)
        racine.orientation = LinearLayout.VERTICAL
        racine.setBackgroundColor(cFond)

        val entete = LinearLayout(this)
        entete.orientation = LinearLayout.HORIZONTAL
        entete.gravity = Gravity.CENTER_VERTICAL
        entete.setPadding(dp(12), dp(10), dp(8), dp(6))
        if (pile.size > 1) {
            val retour = TextView(this)
            retour.text = if (th.images != null) "Retour" else "‹ Retour"
            if (th.images != null) {
                Visuels.iconeDrawable(this, th, "retour")?.let { d ->
                    d.setBounds(0, 0, dp(34), dp(34))
                    retour.setCompoundDrawables(d, null, null, null)
                    retour.compoundDrawablePadding = dp(6)
                }
            }
            retour.setTextColor(cAccent)
            retour.textSize = taille(17f)
            retour.setPadding(dp(6), dp(8), dp(14), dp(8))
            retour.setOnClickListener { onBackPressed() }
            entete.addView(retour)
        }
        val t = TextView(this)
        t.text = titre
        t.setTextColor(cTexte)
        t.textSize = taille(22f)
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        entete.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        val aide = TextView(this)
        aide.text = "?"
        aide.setTextColor(cGris)
        aide.textSize = 14f
        aide.gravity = Gravity.CENTER
        aide.background = rond(cCarte, dp(14))
        aide.contentDescription = "Signaler un problème sur cette page"
        if (th.images != null) Visuels.icone(this, th, "signaler")?.let { aide.text = ""; aide.background = android.graphics.drawable.BitmapDrawable(resources, it) }
        aide.setOnClickListener { signaler() }
        entete.addView(aide, LinearLayout.LayoutParams(dp(28), dp(28)))
        racine.addView(entete)
        if (sousTitre != null) {
            val s = TextView(this)
            s.text = sousTitre
            s.setTextColor(cGris)
            s.textSize = taille(14f)
            s.setPadding(dp(18), 0, dp(18), dp(8))
            racine.addView(s)
        }
        val contenu = LinearLayout(this)
        contenu.orientation = LinearLayout.VERTICAL
        if (defilant) {
            val defil = ScrollView(this)
            defil.isFillViewport = true
            contenu.setPadding(dp(12), dp(4), dp(12), dp(if (salon) 130 else 24))
            defil.addView(contenu)
            racine.addView(defil, LinearLayout.LayoutParams(-1, 0, 1f))
        } else {
            // Page à longue liste : c'est la liste elle-même qui défile (elle ne fabrique que les lignes visibles)
            contenu.setPadding(dp(12), dp(4), dp(12), 0)
            racine.addView(contenu, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(racine)
        // Passage en douceur d'une page à l'autre
        val s = sens
        sens = 0
        if (s != 0) {
            racine.alpha = 0f
            racine.translationX = dp(26) * s.toFloat()
            racine.animate().alpha(1f).translationX(0f).setDuration(170).start()
        }
        return contenu
    }

    /** Petit retour visuel : l'élément s'enfonce légèrement sous le doigt. */
    internal fun effetAppui(v: View) {
        v.setOnTouchListener { vue, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> vue.animate().scaleX(0.96f).scaleY(0.96f).alpha(0.85f).setDuration(70).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> vue.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(130).start()
            }
            false
        }
    }

    private fun rond(couleur: Int, rayon: Int): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(couleur)
        g.cornerRadius = rayon.toFloat()
        return g
    }

    private fun texte(parent: LinearLayout, t: String, tailleTexte: Float = 15f, couleur: Int = cGris): TextView {
        val v = TextView(this)
        v.text = t
        v.setTextColor(couleur)
        v.textSize = taille(tailleTexte)
        v.setPadding(dp(6), dp(6), dp(6), dp(6))
        v.setLineSpacing(0f, 1.15f)
        parent.addView(v)
        return v
    }

    private fun bouton(parent: LinearLayout, t: String, action: () -> Unit): Button {
        val b = Button(this)
        b.text = t
        b.isAllCaps = false
        b.textSize = taille(16f)
        b.setTextColor(th.texteBouton)
        b.background = rond(cAccent, dp(14))
        b.setPadding(dp(16), dp(12), dp(16), dp(12))
        th.images?.let { im ->
            val bm = Visuels.image(this, th, im.boutonPrincipal)
            if (bm != null) {
                val m = (bm.height * 0.42f).toInt()
                b.background = Etire(bm, m, 0, m, 0, dp(52).toFloat() / bm.height)
                b.setTextColor(Color.parseColor(im.texteBoutonPrincipal))
                b.minimumHeight = dp(52)
                b.setPadding(dp(26), dp(6), dp(26), dp(6))
            }
        }
        b.setOnClickListener { action() }
        effetAppui(b)
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.setMargins(dp(4), dp(8), dp(4), dp(4))
        parent.addView(b, lp)
        return b
    }

    /** Tuile : titre + information. Trois tailles : grande, moyenne (par défaut), petite (titre seul). */
    private fun tuile(titre: String, info: String, active: Boolean = false, format: Int = MOYENNE, voyant: Int? = null, action: () -> Unit): LinearLayout {
        val t = LinearLayout(this)
        t.orientation = LinearLayout.VERTICAL
        val a = TextView(this)
        a.text = titre
        a.setTextColor(if (active) cAccent else cTexte)
        a.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        when (format) {
            GRANDE -> {
                val fond = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(if (active) cCarteActive else cCarteHaute, if (active) cCarteActive else cCarte))
                fond.cornerRadius = dp(22).toFloat()
                t.background = fond
                t.setPadding(dp(18), dp(16), dp(18), dp(16))
                t.minimumHeight = grosse(if (modeTablette) 176 else 132)
                val trait = View(this)
                trait.background = rond(cAccent, dp(2))
                val lpt = LinearLayout.LayoutParams(dp(30), dp(4))
                lpt.setMargins(0, dp(2), 0, dp(12))
                t.addView(trait, lpt)
                a.textSize = taille(23f)
            }
            PETITE -> {
                t.background = rond(if (active) cCarteActive else cCarte, dp(14))
                t.setPadding(dp(6), dp(8), dp(6), dp(8))
                t.minimumHeight = grosse(if (modeTablette) 72 else 56)
                t.gravity = Gravity.CENTER
                a.textSize = taille(13f)
                a.gravity = Gravity.CENTER
                a.maxLines = 2
            }
            else -> {
                t.background = rond(if (active) cCarteActive else cCarte, dp(18))
                t.setPadding(dp(16), dp(16), dp(16), dp(16))
                t.minimumHeight = grosse(if (modeTablette) 130 else 96)
                a.textSize = taille(18f)
            }
        }
        if (voyant != null && format != PETITE) {
            // Titre + voyant rond à droite (vert connecté, rouge non connecté, gris en vérification)
            val ligne = LinearLayout(this)
            ligne.orientation = LinearLayout.HORIZONTAL
            ligne.gravity = Gravity.CENTER_VERTICAL
            ligne.addView(a, LinearLayout.LayoutParams(0, -2, 1f))
            val v = View(this)
            v.tag = "voyant"
            colorerVoyant(v, voyant)
            val lpv = LinearLayout.LayoutParams(dp(12), dp(12))
            lpv.setMargins(dp(8), 0, 0, 0)
            ligne.addView(v, lpv)
            t.addView(ligne)
        } else t.addView(a)
        if (format != PETITE) {
            val b = TextView(this)
            b.text = info
            b.setTextColor(cGris)
            b.textSize = taille(if (format == GRANDE) 14f else 13f)
            b.setPadding(0, dp(6), 0, 0)
            t.addView(b)
        } else t.contentDescription = "$titre. $info"
        th.images?.let { im ->
            val bm = Visuels.image(this, th, if (format == GRANDE) "e_tuile_grande" else if (format == PETITE) "e_bandeau" else "e_tuile_moyenne")
            if (bm != null) {
                val marge = if (format == PETITE) im.margeBandeau else im.margeTuile
                t.background = Etire(bm, marge, dp(if (format == PETITE) 12 else 16).toFloat() / marge)
                t.setPadding(dp(20), dp(18), dp(20), dp(18))
                a.setTextColor(if (active) cAccent else cTexte)
            }
        }
        t.isClickable = true
        t.setOnClickListener { action() }
        effetAppui(t)
        return t
    }

    private fun colorerVoyant(v: View, etat: Int) {
        v.background = rond(when (etat) { 1 -> cVert; 0 -> cRouge; else -> cGris }, dp(6))
        v.alpha = if (etat < 0) 0.6f else 1f
        v.contentDescription = when (etat) { 1 -> "connecté"; 0 -> "non connecté"; else -> "vérification en cours" }
    }

    /** Range des vues en rangées égales ; la dernière rangée est complétée par du vide. */
    private fun rangees(parent: LinearLayout, vues: List<View>, parRangee: Int) {
        var i = 0
        while (i < vues.size) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            for (j in 0 until parRangee) {
                val lp = LinearLayout.LayoutParams(0, -1, 1f)
                lp.setMargins(dp(5), dp(5), dp(5), dp(5))
                if (i + j < vues.size) r.addView(vues[i + j], lp) else r.addView(View(this), lp)
            }
            parent.addView(r, LinearLayout.LayoutParams(-1, -2))
            i += parRangee
        }
    }

    private fun grille(parent: LinearLayout, tuiles: List<View>) {
        val colonnes = when {
            modeTablette && resources.configuration.screenWidthDp >= 900 -> 4
            modeTablette -> 3
            resources.configuration.screenWidthDp >= 600 -> 3
            else -> 2
        }
        val g = GridLayout(this)
        g.columnCount = colonnes
        for (v in tuiles) {
            val lp = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f))
            lp.width = 0
            lp.setMargins(dp(5), dp(5), dp(5), dp(5))
            g.addView(v, lp)
        }
        parent.addView(g, LinearLayout.LayoutParams(-1, -2))
    }

    private fun attente(parent: LinearLayout, t: String): View {
        val l = LinearLayout(this)
        l.orientation = LinearLayout.HORIZONTAL
        l.gravity = Gravity.CENTER_VERTICAL
        l.setPadding(dp(8), dp(16), dp(8), dp(16))
        l.addView(ProgressBar(this), LinearLayout.LayoutParams(dp(32), dp(32)))
        val v = TextView(this)
        v.text = t
        v.setTextColor(cGris)
        v.textSize = taille(15f)
        v.setPadding(dp(12), 0, 0, 0)
        l.addView(v)
        parent.addView(l)
        return l
    }

    internal fun message(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    /** Fait le travail hors de l'écran, puis revient afficher si on est toujours sur la même page. */
    private fun <T> enFond(travail: () -> T, ensuite: (T) -> Unit) {
        val ecran = ecranActuel
        val profondeur = pile.size
        thread {
            val r = travail()
            ui.post { if (!isFinishing && ecran == ecranActuel && profondeur == pile.size) ensuite(r) }
        }
    }

    // ---------- aides du nouvel accueil ----------

    /** Ouvre une page depuis l'accueil à images. */
    internal fun aller(id: String) {
        when (id) {
            "videos" -> ouvrir("Vidéos", { medias("videos", "Vidéos") })
            "musique" -> ouvrir("Musique", { musique() })
            "photos" -> ouvrir("Photos", { medias("photos", "Photos") })
            "jeux" -> ouvrir("Jeux", { jeux() })
            "tele" -> ouvrir("Télé", { teleEnceintes() })
            "dyson" -> ouvrir("Dyson", { dysonAccueil() })
            "prises" -> ouvrir("Prises", { appareilsDe("Prises", setOf("switch"), "prise") })
            "domotique" -> if (moteurOuSmartLifePret()) ouvrir("Domotique", { pageDomotique() }) else ouvrir("Ajouter", { ajouter() })   // « À relier » : directement la mise en relation
            "majs" -> ouvrir("Mises à jour", { pageMiseAJour() })
            "reglages" -> ouvrir("Réglages", { reglages() })
            "recherche" -> ouvrir("Toutes les vidéos", { toutesVideos() })
            "tout" -> ouvrir("Toutes les fonctions", { accueilClassique(true) })
            "ordinateurs" -> ouvrir("Ordinateurs", { pageOrdinateurs() })
            "signaler" -> signaler()
        }
    }

    private fun pageDomotique() {
        val c = page("Domotique", "Tous les appareils de la maison")
        val ids = setOf("lumieres", "prises", "volets", "cameras", "capteurs", "conso", "ambiances", "plannings", "pieces", "automatismes", "alertes", "cadres", "tele", "dyson", "smartlife", "googlehome", "ajouter")
        mosaique(c, cases().filter { it.id in ids })
    }

    internal fun infoJeux(): String = if (manettesBranchees().isNotEmpty()) "Manette connectée" else "Streaming et rétro"

    internal fun reprendre(lien: String, nom: String) { lire(arrayOf(lien), arrayOf(nom), 0, false) }

    internal fun moteurOuSmartLifePret(): Boolean = moteur.pret || smartLife.pret

    /** Température de la maison, si un capteur de température existe dans la domotique (ex. « 19 °C »). */
    internal fun temperatureMaison(): String? {
        val t = appareilsCache?.firstOrNull { it.genre == "temperature" && it.etat.toDoubleOrNull() != null } ?: return null
        return t.etat + " " + (if (t.unite.isNotEmpty()) t.unite else "°C")
    }

    internal fun choisirVilleMeteo(apres: () -> Unit) {
        saisir("Ville pour la météo", prefs.getString("meteo_ville", "") ?: "") { nom ->
            if (nom.isBlank()) return@saisir
            thread {
                val v = Meteo.choisirVille(this, nom)
                ui.post {
                    message(if (v == null) "Ville introuvable (internet ?)." else "Météo de $v")
                    if (!isFinishing) apres()
                }
            }
        }
    }

    // L'écoute de la voix : l'essaim gonfle avec le volume réel du micro
    private val ecoute by lazy { Ecoute(this) }
    private var essaimActif: Essaim? = null

    internal fun ecouterEssaim(es: Essaim, statut: (String) -> Unit, suite: (String) -> Unit) {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            statut("Autorise le micro, puis touche de nouveau")
            return
        }
        if (es.etat == Essaim.Etat.ECOUTE) {
            ecoute.arreter()
            es.etat = Essaim.Etat.REPOS
            statut("Question ou commande")
            return
        }
        if (!ecoute.disponible()) { message("La reconnaissance de la voix n'est pas disponible sur cet appareil."); ecouter(); return }
        es.etat = Essaim.Etat.ECOUTE
        essaimActif = es
        statut("Je t'écoute…")
        ecoute.demarrer({ v -> es.volume = v }, { t ->
            es.etat = Essaim.Etat.REPOS
            statut("« $t »")
            suite(t)
        }, { e ->
            es.etat = Essaim.Etat.REPOS
            statut(when (e) { 7, 6 -> "Je n'ai rien entendu : touche et parle"; 9 -> "Micro non autorisé"; else -> "La voix n'a pas marché : réessaie" })
        })
    }

    internal fun traiterPhrase(phrase: String) { executerPhrase(phrase) }

    internal val voix by lazy { Voix(this) }

    /** Une commande de la maison (allumer, ouvrir…) passe avant l'IA ; tout le reste est une question pour l'IA. */
    internal fun estCommande(phrase: String): Boolean {
        val p = sansAccents(phrase)
        val mots = p.split(" ").filter { it.isNotEmpty() }
        val verbes = setOf("allume", "allumer", "eteins", "eteindre", "eteint", "ouvre", "ouvrir", "ferme", "fermer", "coupe", "couper", "arrete", "active", "lance", "montre", "affiche")
        if (mots.firstOrNull() in verbes) return true
        if (p.startsWith("fais voir") || p.startsWith("fais moi voir")) return true
        return mots.size <= 4 && (p.contains("video") || p.contains("photo") || p.contains("musique") || p.contains("chanson") || p.contains("planning"))
    }

    /** Question écrite (quand on ne peut pas parler). */
    internal fun demanderQuestion(suite: (String) -> Unit) {
        val e = EditText(this)
        e.hint = "Ta question ou ta commande"
        e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val cadre = FrameLayout(this)
        cadre.setPadding(dp(20), dp(8), dp(20), 0)
        cadre.addView(e)
        AlertDialog.Builder(this)
            .setTitle("Parler à l'IA")
            .setView(cadre)
            .setPositiveButton("Envoyer") { _, _ -> if (e.text.isNotBlank()) suite(e.text.toString().trim()) }
            .setNegativeButton("Annuler", null)
            .afficher()
    }

    private fun pageOrdinateurs() {
        val c = page("Ordinateurs", "PC de la maison : écran, réveil, extinction")
        val att = attente(c, "Recherche des PC…")
        enFond({ try { passerelle.toutes() } catch (e: Exception) { emptyList() } }) { l ->
            c.removeView(att)
            if (l.isEmpty()) texte(c, "Aucun PC trouvé sur le Wi-Fi. Le PC est-il allumé, avec la passerelle lancée ?", 16f, cTexte)
            for (p in l) {
                val nom = Passerelle.etiquette(p.nom).substringBefore(" (")
                val slot = if (p.nom.uppercase(Locale.ROOT).startsWith("LAPTOP")) "rog" else "fixe"
                texte(c, nom + " : " + (if (p.connecte && !p.passerelleOk) "allumé (passerelle arrêtée)" else if (p.connecte) "connecté" else "éteint"), 19f, if (p.connecte) cVert else cGris)
                if (p.connecte && !p.passerelleOk) texte(c, "Ce PC est allumé mais la passerelle Ma Maison n'y répond pas : lance-la sur le PC (ou mets-la à jour) pour voir l'écran, les disques et l'éteindre.", 14f, cTexte)
                else if (p.connecte && p.version in 1..4) texte(c, "Mise à jour du PC à faire : sa passerelle est en version ${p.version}. Il faut la version 5 pour retenir l'adresse réseau et allumer le PC à distance, et la version 4 pour transférer d'un disque à l'autre. Copie le nouveau fichier passerelle.js sur le PC, puis relance-la.", 14f, cTexte)
                if (p.connecte && !p.passerelleOk) {
                    // rien à commander sans passerelle
                } else if (p.connecte) {
                    bouton(c, "Voir l'écran et commander") { accueilVisuel.ecranPc(p, nom) }
                    bouton(c, "Éteindre ce PC") { accueilVisuel.eteindrePc(p, nom) }
                } else bouton(c, "Allumer ce PC") { accueilVisuel.allumerPc(p, nom, slot) }
            }
            bouton(c, "Les autres appareils du Wi-Fi") { ouvrir("Réseau", { ecranReseau() }) }
        }
    }

    // ---------- voix de l'IA ----------

    private fun ecranVoix() {
        val c = page("Voix de l'IA", "Touche une voix pour l'entendre et la choisir")
        val att = attente(c, "Recherche des voix…")
        voix.voixFrancaises { l ->
            if (ecranActuel != "Voix de l'IA" || isFinishing) return@voixFrancaises
            c.removeView(att)
            if (l.isEmpty()) {
                texte(c, "Aucune voix française n'est installée sur cet appareil. Dans les réglages d'Android, « Synthèse vocale », installe les données de la voix française.", 16f, cTexte)
                return@voixFrancaises
            }
            fun essai() { voix.parler("Bonjour, je suis la voix de Ma Maison.", {}, {}) }
            val choix: List<Voice?> = listOf<Voice?>(null) + l
            val tuiles = choix.mapIndexed { i, v ->
                val actif = (v?.name ?: "") == voix.nomChoisi()
                val nom = if (v == null) "Voix par défaut" else "Voix $i"
                val info = if (v == null) "Celle d'Android" else (if (v.isNetworkConnectionRequired) "avec connexion" else "sans connexion") + (if (actif) " · choisie" else "")
                tuile(nom, if (v == null && actif) "Celle d'Android · choisie" else info, actif, MOYENNE) {
                    voix.choisir(v)
                    essai()
                    rafraichir()
                }
            }
            grille(c, tuiles)
            texte(c, "Vitesse : " + String.format(Locale.FRANCE, "%.2f", voix.vitesse()) + " · Hauteur : " + String.format(Locale.FRANCE, "%.2f", voix.aigu()), 15f, cTexte)
            bouton(c, "Plus lent") { voix.reglerVitesse(maxOf(0.5f, voix.vitesse() - 0.15f)); essai(); rafraichir() }
            bouton(c, "Plus rapide") { voix.reglerVitesse(minOf(2f, voix.vitesse() + 0.15f)); essai(); rafraichir() }
            bouton(c, "Plus grave") { voix.reglerAigu(maxOf(0.5f, voix.aigu() - 0.15f)); essai(); rafraichir() }
            bouton(c, "Plus aigu") { voix.reglerAigu(minOf(2f, voix.aigu() + 0.15f)); essai(); rafraichir() }
        }
    }

    // ---------- accueil ----------

    private val accueilVisuel by lazy { AccueilVisuel(this) }

    internal fun enAccueil(): Boolean = !isFinishing && ecranActuel == "Accueil" && pile.size == 1

    /** Accueil : le nouveau (thèmes à images) ou le classique (thèmes sans images). */
    private fun accueil() {
        if (th.images != null) accueilVisuel.afficher() else accueilClassique(false)
    }

    private fun accueilClassique(sousPage: Boolean) {
        val c = page("Ma Maison")
        if (modeTablette) {
            val h = TextView(this)
            h.setTextColor(cTexte)
            h.textSize = 54f
            h.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            h.setPadding(dp(8), 0, dp(8), 0)
            c.addView(h)
            val d = TextView(this)
            d.setTextColor(cGris)
            d.textSize = 20f
            d.setPadding(dp(10), 0, dp(10), dp(12))
            c.addView(d)
            val r = object : Runnable {
                override fun run() {
                    val now = Date()
                    h.text = SimpleDateFormat("HH:mm", Locale.FRANCE).format(now)
                    d.text = SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).format(now).replaceFirstChar { it.uppercase() }
                    ui.postDelayed(this, 10000)
                }
            }
            minuteur = r
            r.run()
        }
        // Nouvelle version repérée (en arrière-plan ou au lancement) : proposition bien visible
        MiseAJour.disponible(this)?.let { maj ->
            val b = tuile("Mise à jour " + maj.optString("nom") + " disponible", "Touche ici : tu vois ce qui change, puis « Mettre à jour » (rien d'autre à faire).", true) { miseAJour.proposerDisponible() }
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.setMargins(dp(5), dp(5), dp(5), dp(5))
            c.addView(b, lp)
        }
        val resume = texte(c, "Recherche de la maison…", 14f)

        val parler = bouton(c, "Parler à la maison") { ecouter() }
        parler.contentDescription = "Donner un ordre à la voix"

        voyants.clear()
        val premiere = mosaique(c, cases().filter { lieu(it) == "accueil" })
        // Télé : la télécommande part de la première grande tuile (pas du petit « ? » en haut à droite)
        if (Tv.isTv(this)) premiere?.let { v -> v.post { v.requestFocus() } }
        texte(c, "Appui long sur une tuile : changer sa taille ou sa place.", 12f)

        fun actualiser() {
            enFond({
                val p = passerelle.trouver()
                if (!moteur.pret) moteur.recupererDepuisPasserelle(p)
                Pair(p, appareilsMaison())
            }) { (p, l) ->
                val parties = ArrayList<String>()
                parties.add(if (p != null) "PC de la maison : connecté" else "PC de la maison : introuvable (allumé ? même Wi-Fi ?)")
                parties.add(
                    when {
                        !moteur.pret && !smartLife.pret -> "Appareils de la maison : pas encore reliés (va dans « Ajouter un appareil »)"
                        l == null -> "Appareils de la maison : pas de réponse" + (if (smartLife.erreur.isNotEmpty()) " — " + smartLife.erreur else "")
                        else -> "Appareils de la maison : ${l.size} reliés"
                    }
                )
                val pcs = reseau.connus().filter { it.genre == "pc" }
                if (pcs.isNotEmpty()) parties.add("Ordinateurs : vérification…")
                val temp = l?.firstOrNull { it.genre == "temperature" && it.etat.toDoubleOrNull() != null }
                if (temp != null) parties.add("Température : ${temp.etat} ${temp.unite}")
                resume.text = parties.joinToString("\n")
                resume.setTextColor(if (p != null) cVert else cGris)
                etatPc = if (p != null) 1 else 0
                etatAppareils = if (l != null) 1 else 0
                majVoyants()
                // Chaque ordinateur déjà vu sur le Wi-Fi : allumé ou éteint
                if (pcs.isNotEmpty()) enFond({ pcs.map { it.nom to reseau.repond(it) } }) { etats ->
                    val ligne = "Ordinateurs : " + etats.joinToString(" · ") { (n, ok) -> "$n " + (if (ok) "allumé" else "éteint") }
                    resume.text = resume.text.toString().replace("Ordinateurs : vérification…", ligne)
                }
                if (l != null && appareilsCache == null) {
                    appareilsCache = l
                    rafraichir()
                } else if (l != null) appareilsCache = l
            }

        }
        actualiser()
        // Les voyants se rafraîchissent tout seuls, sans recharger la page (toutes les 30 secondes, page visible)
        ticClassique?.let { ui.removeCallbacks(it) }
        val ecran = ecranActuel
        val prof = pile.size
        val tic = object : Runnable {
            override fun run() {
                if (ecranActuel != ecran || pile.size != prof || isFinishing) return
                actualiser()
                ui.postDelayed(this, 30000)
            }
        }
        ticClassique = tic
        ui.postDelayed(tic, 30000)
    }

    private fun infoReseau(): String {
        val l = dernierScan ?: reseau.connus()
        if (l.isEmpty()) return "Tout ce qui est sur le Wi-Fi"
        val n = l.count { it.present }
        return if (dernierScan == null) "${l.size} appareil(s) connu(s)" else "$n appareil(s) connecté(s)"
    }

    private fun etatReseau(): Int = if (etatPc == 0 && dernierScan == null) -1 else if (reseau.monIp() == null) 0 else 1

    private fun majVoyants() {
        val toutes = cases()
        for ((id, v) in voyants) {
            val e = toutes.firstOrNull { it.id == id }?.etat?.invoke() ?: continue
            colorerVoyant(v, e)
        }
    }

    // ---------- tuiles de l'accueil : tailles, ordre, tuile « Maison » ----------

    private class Case(val id: String, val titre: String, val court: String, val info: String,
                       val formatDefaut: Int, val lieuDefaut: String, val action: () -> Unit) {
        var etat: (() -> Int)? = null
        fun avec(e: () -> Int): Case { etat = e; return this }
    }

    // Appareils de la maison : rouge si rien n'est relié, sinon selon la dernière réponse
    private fun etatMaison(): Int = if (!moteur.pret && !smartLife.pret) 0 else etatAppareils

    private fun compte(dom: Set<String>, allumes: Boolean = false): String {
        val l = appareilsCache ?: return if (moteur.pret || smartLife.pret) "…" else "À relier"
        val n = l.filter { it.domaine in dom }
        if (n.isEmpty()) return "Aucun appareil branché"
        return if (allumes) "${n.count { it.allume }} allumé(s) sur ${n.size}" else "${n.size} appareil(s)"
    }

    private fun format(k: Case): Int = prefs.getInt("acc_format_" + k.id, k.formatDefaut)
    private fun lieu(k: Case): String = prefs.getString("acc_lieu_" + k.id, k.lieuDefaut) ?: k.lieuDefaut

    /** Toutes les tuiles, dans l'ordre choisi (celui de départ tant que rien n'a été déplacé). */
    private fun cases(): List<Case> {
        val l = arrayListOf(
            Case("videos", "Vidéos", "Vidéos", "Films et vidéos du PC", GRANDE, "accueil") { ouvrir("Vidéos", { medias("videos", "Vidéos") }) }.avec { etatPc },
            Case("toutesvideos", "Toutes les vidéos", "Toutes", "Tous les supports réunis, avec recherche", MOYENNE, "accueil") { ouvrir("Toutes les vidéos", { toutesVideos() }) }.avec { etatPc },
            Case("jeux", "Jeux", "Jeux", "GeForce Now, Amazon, Xbox…", GRANDE, "accueil") { ouvrir("Jeux", { jeux() }) },
            Case("musique", "Musique", "Musique", "Mes chansons et musiques du PC", GRANDE, "accueil") { ouvrir("Musique", { musique() }) },
            Case("photos", "Photos", "Photos", "Images du PC", GRANDE, "accueil") { ouvrir("Photos", { medias("photos", "Photos") }) }.avec { etatPc },
            Case("lumieres", "Lumières", "Lumières", compte(setOf("light"), true), MOYENNE, "accueil") { ouvrir("Lumières", { appareilsDe("Lumières", setOf("light"), "lumière") }) }.avec { etatMaison() },
            Case("tele", "Télé et enceintes", "Télé", if (diffusion.enCours()) "Envoi en cours — télécommande" else "Nest Mini, Freebox, télé", MOYENNE, "accueil") { ouvrir("Télé", { teleEnceintes() }) },
            Case("youpub", "YouPub", "YouPub", "Vidéos, musique et télé sans pub", MOYENNE, "accueil") { ouvrirYouPub() },
            Case("cameras", "Caméras", "Caméras", compte(setOf("camera")), MOYENNE, "accueil") { ouvrir("Caméras", { cameras() }) }.avec { etatMaison() },
            Case("dyson", "Dyson", "Dyson", if (dyson.relie) "${dyson.machines.size} appareil(s) : ventilateur, aspirateur" else "Relier ton compte Dyson", MOYENNE, "accueil") { ouvrir("Dyson", { dysonAccueil() }) }.avec { if (dyson.relie) 1 else 0 },
            Case("ordinateurs", "Ordinateurs", "PC", "Écran, réveil, extinction", MOYENNE, "accueil") { ouvrir("Ordinateurs", { pageOrdinateurs() }) }.avec { etatPc },
            Case("reseau", "Réseau", "Réseau", infoReseau(), MOYENNE, "accueil") { ouvrir("Réseau", { ecranReseau() }) }.avec { etatReseau() },
            Case("maison", "Maison", "Maison", "", MOYENNE, "accueil") { ouvrir("Maison", { groupeMaison() }) }.avec { etatMaison() },
            Case("prises", "Prises", "Prises", compte(setOf("switch"), true), MOYENNE, "maison") { ouvrir("Prises", { appareilsDe("Prises", setOf("switch"), "prise") }) }.avec { etatMaison() },
            Case("volets", "Volets et portes", "Volets", compte(setOf("cover", "lock")), MOYENNE, "maison") { ouvrir("Volets", { appareilsDe("Volets et portes", setOf("cover", "lock"), "volet ou porte") }) }.avec { etatMaison() },
            Case("capteurs", "Capteurs", "Capteurs", compte(setOf("sensor", "binary_sensor", "weather", "climate")), MOYENNE, "maison") { ouvrir("Capteurs", { capteurs() }) }.avec { etatMaison() },
            Case("conso", "Consommation", "Conso.", "Électricité, eau, gaz", MOYENNE, "maison") { ouvrir("Consommation", { consommation() }) },
            Case("ambiances", "Ambiances", "Ambiances", compte(setOf("scene", "script")), MOYENNE, "maison") { ouvrir("Ambiances", { appareilsDe("Ambiances", setOf("scene", "script"), "ambiance") }) }.avec { etatMaison() },
            Case("plannings", "Plannings", "Plannings", "Allumer, éteindre à heure fixe", MOYENNE, "maison") { ouvrir("Plannings", { plannings() }) },
            Case("pieces", "Pièces", "Pièces", "Salon, chambre, cuisine…", MOYENNE, "maison") { ouvrir("Pièces", { pagePieces() }) }.avec { etatMaison() },
            Case("automatismes", "Automatismes", "Auto.", "Si… alors… : la maison réagit seule", MOYENNE, "maison") { ouvrir("Automatismes", { pageAutomatismes() }) },
            Case("alertes", "Alertes", "Alertes", "Appareil ou disque coupé", MOYENNE, "maison") { ouvrir("Alertes", { pageAlertes() }) },
            Case("cadres", "Cadres d'accueil", "Cadres", "Petits cadres sur l'écran du téléphone", PETITE, "maison") { ouvrir("Cadres", { pageCadres() }) },
            Case("smartlife", "Smart Life", "Smart Life", if (smartLife.pret) "Relié — ouvrir l'appli Smart Life" else "Ouvrir l'appli Smart Life", PETITE, "accueil") { ouvrirAppli("com.tuya.smartlife", "Smart Life") },
            Case("googlehome", "Google Home", "Google Home", "Ouvrir l'appli Google Home", PETITE, "accueil") { ouvrirAppli("com.google.android.apps.chromecast.app", "Google Home") },
            Case("ajouter", "Ajouter un appareil", "Ajouter", if (smartLife.pret) "Brancher un nouvel appareil" else "Relier Smart Life à Ma Maison", PETITE, "accueil") { ouvrir("Ajouter", { ajouter() }) },
            Case("reglages", "Réglages", "Réglages", "Mode tablette, PC, mises à jour", PETITE, "accueil") { ouvrir("Réglages", { reglages() }) }
        )
        // Tablette de salon : tuile Applis (grosses icônes) bien en vue, juste après les médias
        if (salon) l.add(3, Case("applis", "Applis", "Applis", "Chrome, Telegram, YouPub…", GRANDE, "accueil") { ouvrir("Applis", { ecranApplis() }) })
        l.add(Case("salon", "Tablette de salon", "Salon", if (salon) "Activée" else "Ma Maison comme accueil de la tablette", PETITE, "accueil") { ouvrir("Tablette de salon", { ecranSalon() }) })
        val ordre = (prefs.getString("acc_ordre", "") ?: "").split(",").filter { it.isNotEmpty() }
        if (ordre.isEmpty()) return l
        val rang = HashMap<String, Int>()
        ordre.forEachIndexed { i, id -> rang[id] = i }
        return l.sortedBy { rang[it.id] ?: (1000 + l.indexOf(it)) }
    }

    /** Affiche les tuiles : les grandes d'abord, puis les moyennes, puis les petites. */
    private fun mosaique(parent: LinearLayout, liste: List<Case>): View? {
        var premiere: View? = null
        val toutes = cases()
        val dansMaison = toutes.filter { lieu(it) == "maison" }
        val large = resources.configuration.screenWidthDp
        for (f in intArrayOf(GRANDE, MOYENNE, PETITE)) {
            val groupe = liste.filter { format(it) == f && !(it.id == "maison" && dansMaison.isEmpty()) }
            if (groupe.isEmpty()) continue
            val vues = groupe.map { k ->
                val info = if (k.id == "maison") dansMaison.joinToString(", ") { it.court }.lowercase(Locale.FRANCE).replaceFirstChar { it.uppercase() } else k.info
                val v = tuile(if (f == PETITE) k.court else k.titre, info, false, f, k.etat?.invoke()) { k.action() }
                if (k.etat != null) v.findViewWithTag<View>("voyant")?.let { voyants[k.id] = it }
                v.isLongClickable = true
                v.setOnLongClickListener { reglerCase(k); true }
                v as View
            }
            val parRangee = if (salon && large >= 600) (when (f) { GRANDE -> 3; MOYENNE -> 4; else -> 5 }) else when (f) {
                GRANDE -> if (large >= 900) 4 else 2
                MOYENNE -> if (large >= 900) 5 else if (large >= 600) 3 else 2
                else -> if (large >= 900) 8 else if (large >= 600) 6 else 4
            }.let { if (f == PETITE) maxOf(4, minOf(it, vues.size)) else it }
            if (premiere == null) premiere = vues.firstOrNull()
            // Sur un écran étroit, une grande tuile toute seule prend toute la largeur
            if (f == GRANDE && parRangee == 2 && vues.size % 2 == 1) {
                rangees(parent, vues.subList(0, 1), 1)
                rangees(parent, vues.subList(1, vues.size), 2)
            } else rangees(parent, vues, parRangee)
        }
        return premiere
    }

    /** Appui long sur une tuile : taille, place, rangement dans la tuile « Maison ». */
    private fun reglerCase(k: Case) {
        val f = format(k)
        val ici = lieu(k)
        val choix = ArrayList<Pair<String, () -> Unit>>()
        fun choixTaille(nom: String, valeur: Int) {
            choix.add(Pair(if (f == valeur) "$nom (taille actuelle)" else "Taille : $nom") { prefs.edit().putInt("acc_format_" + k.id, valeur).apply() })
        }
        choixTaille("Grande", GRANDE)
        choixTaille("Moyenne", MOYENNE)
        choixTaille("Petite", PETITE)
        choix.add(Pair("Avancer d'une place") { deplacer(k, -1) })
        choix.add(Pair("Reculer d'une place") { deplacer(k, 1) })
        if (k.id != "maison" && k.id != "reglages") {
            if (ici == "accueil") choix.add(Pair("Ranger dans la tuile « Maison »") { prefs.edit().putString("acc_lieu_" + k.id, "maison").apply() })
            else choix.add(Pair("Mettre sur l'accueil") { prefs.edit().putString("acc_lieu_" + k.id, "accueil").apply() })
        }
        choix.add(Pair("Tout remettre comme au départ") {
            val e = prefs.edit()
            for (cle in prefs.all.keys) if (cle.startsWith("acc_")) e.remove(cle)
            e.apply()
        })
        AlertDialog.Builder(this)
            .setTitle(k.titre)
            .setItems(choix.map { it.first }.toTypedArray()) { _, i -> choix[i].second(); rafraichir() }
            .setNegativeButton("Fermer", null)
            .afficher()
    }

    /** Échange la tuile avec sa voisine (même endroit, même taille). */
    private fun deplacer(k: Case, pas: Int) {
        val toutes = cases()
        val voisines = toutes.filter { lieu(it) == lieu(k) && format(it) == format(k) }
        val i = voisines.indexOfFirst { it.id == k.id }
        val j = i + pas
        if (i < 0 || j < 0 || j >= voisines.size) { message(if (pas < 0) "Cette tuile est déjà la première." else "Cette tuile est déjà la dernière."); return }
        val ids = ArrayList(toutes.map { it.id })
        val a = ids.indexOf(k.id)
        val b = ids.indexOf(voisines[j].id)
        ids[a] = voisines[j].id
        ids[b] = k.id
        prefs.edit().putString("acc_ordre", ids.joinToString(",")).apply()
    }

    private fun groupeMaison() {
        val c = page("Maison", "Le reste de la maison, rangé ici")
        val l = cases().filter { lieu(it) == "maison" }
        if (l.isEmpty()) texte(c, "Rien n'est rangé ici. Sur l'accueil, fais un appui long sur une tuile puis « Ranger dans la tuile Maison ».")
        mosaique(c, l)
        texte(c, "Appui long sur une tuile : changer sa taille, sa place, ou la remettre sur l'accueil.", 12f)
    }

    // ---------- médias du PC ----------

    private fun medias(type: String, titre: String) {
        val c = page(titre, "Sur le PC de la maison, disque par disque")
        val cle = "racines|$type"
        val connu = dossiersConnus[cle]
        var affiche: String? = null
        fun montrer(t: String) {
            affiche = t
            c.removeAllViews()
            val pcs = (try { JSONObject(t).optJSONArray("pcs") } catch (e: Exception) { null }) ?: JSONArray()
            if (type == "videos") bouton(c, "Toutes les vidéos de tous les supports") { ouvrir("Toutes les vidéos", { toutesVideos() }) }
            if (type == "videos") bouton(c, "État des vidéos (lesquelles s'ouvrent)") { ouvrir("État des vidéos", { etatVideos() }) }
            if (pcs.length() == 0) texte(c, "Aucun PC trouvé sur le réseau.")
            for (ip in 0 until pcs.length()) {
            val pcO = pcs.getJSONObject(ip)
            val baseP = pcO.optString("base")
            val pcOk = pcO.optBoolean("connecte")
            val nomPc = Passerelle.etiquette(pcO.optString("pc"))
            val tab = pcO.optJSONArray("racines") ?: JSONArray()
            val sansPass = pcO.optBoolean("sansPasserelle")
            entete(c, nomPc, if (pcOk || sansPass) 1 else 0, if (pcOk) "connecté" else if (sansPass) "allumé" else "non connecté")
            if (!pcOk && pcO.optBoolean("sansPasserelle")) texte(c, "Ce PC est allumé, mais sa passerelle ne répond pas : lance « Passerelle Ma Maison » sur le PC (ou mets-la à jour), puis touche « Vérifier de nouveau ».", 13f)
            else if (!pcOk) texte(c, "Ce PC ne répond pas : allume-le, puis touche « Vérifier de nouveau ».", 13f)
            else if (tab.length() == 0) texte(c, "Aucun dossier ni disque trouvé sur ce PC pour cette rubrique.")
            // Regroupement par disque, dans l'ordre d'arrivée
            val groupes = LinkedHashMap<String, ArrayList<JSONObject>>()
            for (i in 0 until tab.length()) {
                val o = tab.getJSONObject(i)
                groupes.getOrPut(o.optString("disque", "")) { ArrayList() }.add(o)
            }
            for ((lettre, liste) in groupes) {
                val nomDisque = liste.firstOrNull { it.optString("nomDisque").isNotEmpty() }?.optString("nomDisque") ?: ""
                val entier = liste.firstOrNull { it.optBoolean("entier") }
                val branche = if (entier != null) entier.optBoolean("connecte", true) else liste.any { it.optBoolean("connecte", true) }
                // En-tête du disque : nom + voyant
                val tete = LinearLayout(this)
                tete.orientation = LinearLayout.HORIZONTAL
                tete.gravity = Gravity.CENTER_VERTICAL
                tete.setPadding(dp(6), dp(16), dp(6), dp(4))
                val v = View(this)
                colorerVoyant(v, if (branche) 1 else 0)
                tete.addView(v, LinearLayout.LayoutParams(dp(12), dp(12)))
                val n = TextView(this)
                Supports.retenir(Supports.cleDisque(lettre), Supports.defautDisque(lettre, nomDisque))
                n.text = Supports.nomDisque(lettre, nomDisque)
                n.setTextColor(cTexte)
                n.textSize = taille(17f)
                n.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                n.setPadding(dp(10), 0, dp(10), 0)
                tete.addView(n, LinearLayout.LayoutParams(0, -2, 1f))
                val e = TextView(this)
                e.text = if (branche) "connecté" else "non connecté"
                e.setTextColor(if (branche) cVert else cRouge)
                e.textSize = taille(13f)
                tete.addView(e)
                c.addView(tete)
                val tuiles = ArrayList<View>()
                for (o in liste) {
                    val nom = o.optString("nom")
                    val chemin = o.optString("chemin")
                    val ok = o.optBoolean("connecte", true)
                    val raison = o.optString("raison")
                    val tu = if (ok) tuile(nom, if (o.optBoolean("entier")) "Tous les dossiers du disque" else "Dossier") {
                        ouvrir("$titre/$nom", { dossier(type, nom, chemin, baseP) })
                    } else tuile(nom, "Non connecté" + (if (raison.isNotEmpty()) " — $raison" else "")) {
                        message("$nom : non connecté." + (if (raison.isNotEmpty()) "\n$raison." else "") + "\nBranche ou allume le disque, puis touche « Vérifier de nouveau ».")
                    }
                    if (!ok) tu.alpha = 0.5f
                    tuiles.add(tu)
                }
                grille(c, tuiles)
            }
            }
            sourcesReseau(c, type)
            bouton(c, "Vérifier de nouveau") { dossiersConnus.remove(cle); rafraichir() }
        }
        if (connu != null) montrer(connu.texte) else attente(c, "Connexion au PC et réveil des disques…")
        enFond({
            val liste = passerelle.toutes()
            val res = arrayOfNulls<JSONObject>(liste.size)
            val fils = liste.mapIndexed { i, pc ->
                thread {
                    val o = JSONObject().put("base", pc.base).put("pc", pc.nom).put("connecte", false).put("sansPasserelle", pc.connecte && !pc.passerelleOk)
                    val tx = if (pc.connecte) Reseau.lire("${pc.base}/racines?type=$type", 25000) else null
                    if (tx != null) {
                        try { o.put("racines", JSONObject(tx).optJSONArray("racines") ?: JSONArray()); o.put("connecte", true) } catch (e: Exception) { }
                    }
                    res[i] = o
                }
            }
            for (f in fils) f.join()
            val a = JSONArray()
            for (o in res) if (o != null) a.put(o)
            Pair(liste.firstOrNull { it.connecte && it.passerelleOk }?.base, if (liste.isEmpty()) null else JSONObject().put("pcs", a).toString())
        }) { (p, t) ->
            if (t == null) {
                c.removeAllViews()
                pcIntrouvable(c)
                return@enFond
            }
            dossiersConnus[cle] = Connu(p ?: "", t)
            if (t != affiche) montrer(t)
        }
    }

    // ---------- Mes chansons (gardées sur cet appareil) ----------

    private var chansonsVerifiees = false
    private var ajoutEnCours = false

    /** Page Musique : mes chansons par groupe d'abord, les musiques des PC et du réseau ensuite. */
    private fun musique() {
        val groupes = MesChansons.groupes(this)
        // Télé sans chansons gardées : directement les musiques du PC, comme avant
        if (groupes.isEmpty() && Tv.isTv(this)) { medias("musique", "Musique"); return }
        val total = groupes.sumOf { it.chansons.size }
        val c = page("Musique", if (total > 0) "Mes chansons : $total, gardées sur cet appareil" else null)
        if (total > 0) {
            val tout = groupes.flatMap { it.chansons }
            barreLecture(c)
            bouton(c, "Tout écouter") { jouer(tout, 0, false) }
            bouton(c, "Écouter au hasard") { jouer(tout, (0 until tout.size).random(), true) }
            grille(c, groupes.map { g ->
                val n = g.chansons.size
                tuile(g.titre, if (n > 1) "$n chansons" else "1 chanson") { ouvrir("Musique/" + g.titre, { groupeChansons(g.dossier.name) }) }
            })
        } else {
            texte(c, "Tes chansons ne sont pas encore sur cet appareil.", 17f, cTexte)
            texte(c, "Télécharge le fichier « Mes chansons.zip », puis touche le bouton ci-dessous et choisis-le. Elles se rangent toutes seules par groupe et s'écoutent sans connexion.")
        }
        entete(c, "Ajouter et chercher", null)
        bouton(c, "Ajouter des chansons (fichier .zip ou audio)") { choisirChansons() }
        bouton(c, "Récupérer mes chansons depuis le PC") { recupererChansons(true) }
        bouton(c, "Musiques des PC, des disques et du réseau") { ouvrir("Musique/PC", { medias("musique", "Musiques du PC") }) }
        // Une fois par ouverture de l'appli : les nouvelles chansons rangées sur le PC arrivent toutes seules
        if (!chansonsVerifiees) { chansonsVerifiees = true; recupererChansons(false) }
    }

    private fun groupeChansons(dossier: String) {
        val g = MesChansons.groupes(this).firstOrNull { it.dossier.name == dossier }
        if (g == null) { texte(page("Musique"), "Ce groupe est vide."); return }
        val c = page(g.titre, if (g.chansons.size > 1) "${g.chansons.size} chansons" else "1 chanson")
        barreLecture(c)
        if (g.chansons.size > 1) {
            bouton(c, "Tout écouter") { jouer(g.chansons, 0, false) }
            bouton(c, "Écouter au hasard") { jouer(g.chansons, g.chansons.indices.random(), true) }
        }
        g.chansons.forEachIndexed { i, f ->
            val l = TextView(this)
            l.text = MesChansons.titreChanson(f)
            l.setTextColor(cTexte)
            l.textSize = taille(17f)
            l.background = rond(cCarte, dp(12))
            l.setPadding(dp(14), dp(16), dp(14), dp(16))
            l.isClickable = true
            l.isFocusable = true
            l.setOnClickListener { jouer(g.chansons, i, false) }
            effetAppui(l)
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.setMargins(dp(4), dp(4), dp(4), dp(4))
            c.addView(l, lp)
        }
    }

    private fun jouer(liste: List<java.io.File>, index: Int, hasard: Boolean) {
        // Android 13 et plus : autorisation des notifications, pour avoir les commandes sur l'écran verrouillé
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("notif_musique_demandee", false) && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean("notif_musique_demandee", true).apply()
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 44)
        }
        MusiqueService.lancer(this, liste, index, hasard)
    }

    /** Chanson en cours et commandes, en haut des pages de Mes chansons (cachée quand rien n'est lancé). */
    private fun barreLecture(c: LinearLayout) {
        val b = LinearLayout(this)
        b.orientation = LinearLayout.VERTICAL
        b.background = rond(cCarteActive, dp(14))
        b.setPadding(dp(12), dp(10), dp(12), dp(8))
        val t = TextView(this)
        t.setTextColor(cTexte)
        t.textSize = taille(17f)
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        t.gravity = Gravity.CENTER
        b.addView(t, LinearLayout.LayoutParams(-1, -2))
        val rang = LinearLayout(this)
        rang.orientation = LinearLayout.HORIZONTAL
        fun commande(nom: String, action: String): TextView {
            val x = TextView(this)
            x.text = nom
            x.setTextColor(cAccent)
            x.textSize = taille(15f)
            x.gravity = Gravity.CENTER
            x.minHeight = dp(48)
            x.isClickable = true
            x.isFocusable = true
            x.setOnClickListener { MusiqueService.commander(this, action) }
            effetAppui(x)
            rang.addView(x, LinearLayout.LayoutParams(0, -2, 1f))
            return x
        }
        commande("Précédente", MusiqueService.PRECEDENT)
        val pause = commande("Pause", MusiqueService.PAUSE)
        commande("Suivante", MusiqueService.SUIVANT)
        commande("Arrêter", MusiqueService.ARRET)
        b.addView(rang)
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.setMargins(dp(4), dp(4), dp(4), dp(8))
        c.addView(b, lp)
        fun peindre() {
            b.visibility = if (MusiqueService.titre == null) View.GONE else View.VISIBLE
            t.text = MusiqueService.titre ?: ""
            pause.text = if (MusiqueService.joue) "Pause" else "Lecture"
        }
        peindre()
        MusiqueService.surChangement = { ui.post { peindre() } }
    }

    private fun choisirChansons() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        i.putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "audio/*"))
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        @Suppress("DEPRECATION")
        try { startActivityForResult(i, 43) } catch (e: Exception) { message("Impossible d'ouvrir le choix de fichiers sur cet appareil.") }
    }

    private fun ajouterChansons(data: Intent) {
        val clip = data.clipData
        val uris = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri } else listOfNotNull(data.data)
        travailChansons("Rangement de tes chansons…") { avance ->
            try {
                val n = MesChansons.importer(applicationContext, uris, avance)
                if (n == 0) "Aucune chanson trouvée dans ce fichier." else if (n == 1) "1 chanson rangée." else "$n chansons rangées."
            } catch (e: Exception) {
                "Le fichier n'a pas pu être lu en entier. Vérifie la place libre, puis choisis-le de nouveau."
            }
        }
    }

    /** demande = vrai : l'utilisateur a touché le bouton, on lui répond toujours. Sinon, on ne parle que s'il y a du nouveau. */
    private fun recupererChansons(demande: Boolean) {
        val travail: ((Int) -> Unit) -> Int = { avance ->
            val bases = (if (demande) passerelle.toutes() else passerelle.rapide()).filter { it.connecte && it.passerelleOk }.map { it.base }
            MesChansons.synchroniser(applicationContext, bases, avance)
        }
        if (demande) travailChansons("Recherche du PC…") { avance ->
            when (val n = try { travail(avance) } catch (e: Exception) { -1 }) {
                -1 -> "Le PC ne répond pas. Il doit être allumé, et ce téléphone sur le Wi-Fi de la maison."
                -2 -> "Le PC répond, mais le dossier « Mes chansons » n'y est pas."
                0 -> "Tu as déjà toutes les chansons rangées sur le PC."
                else -> if (n == 1) "1 chanson ajoutée." else "$n chansons ajoutées."
            }
        }
        else thread {
            val n = try { travail { } } catch (e: Exception) { 0 }
            if (n > 0) ui.post { if (!isFinishing) { message(if (n == 1) "1 nouvelle chanson arrivée du PC." else "$n nouvelles chansons arrivées du PC."); if (ecranActuel == "Musique") rafraichir() } }
        }
    }

    /** Fenêtre d'avancement pendant l'ajout, puis résultat. Le travail continue si on change de page. */
    private fun travailChansons(debut: String, travail: ((Int) -> Unit) -> String) {
        if (ajoutEnCours) { message("Un ajout est déjà en cours."); return }
        ajoutEnCours = true
        val d = AlertDialog.Builder(this).setTitle("Mes chansons").setMessage(debut).setCancelable(false).afficher()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        thread {
            val r = travail { n -> ui.post { if (d.isShowing) d.setMessage(if (n == 1) "1 chanson copiée…" else "$n chansons copiées…") } }
            ui.post {
                ajoutEnCours = false
                if (isFinishing || isDestroyed) return@post
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                try { d.dismiss() } catch (e: Exception) { }
                if (ecranActuel == "Musique") rafraichir()
                message(r)
            }
        }
    }

    // ---------- le réseau Wi-Fi de la maison ----------

    private val GENRES = linkedMapOf(
        "pc" to "Ordinateurs", "telephone" to "Téléphones et tablettes (avec Ma Maison)", "serveur" to "Serveurs de vidéos et musique",
        "freebox" to "Freebox", "tele" to "Télés", "enceinte" to "Enceintes", "camera" to "Caméras", "imprimante" to "Imprimantes",
        "appareil" to "Autres appareils"
    )

    /** En-tête d'un groupe avec voyant. */
    private fun entete(c: LinearLayout, titre: String, etat: Int?, droite: String = "") {
        val tete = LinearLayout(this)
        tete.orientation = LinearLayout.HORIZONTAL
        tete.gravity = Gravity.CENTER_VERTICAL
        tete.setPadding(dp(6), dp(16), dp(6), dp(4))
        if (etat != null) {
            val v = View(this)
            colorerVoyant(v, etat)
            tete.addView(v, LinearLayout.LayoutParams(dp(12), dp(12)))
        }
        val n = TextView(this)
        n.text = titre
        n.setTextColor(cTexte)
        n.textSize = taille(17f)
        n.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        n.setPadding(dp(10), 0, dp(10), 0)
        tete.addView(n, LinearLayout.LayoutParams(0, -2, 1f))
        if (droite.isNotEmpty()) {
            val e = TextView(this)
            e.text = droite
            e.setTextColor(if (etat == 1) cVert else if (etat == 0) cRouge else cGris)
            e.textSize = taille(13f)
            tete.addView(e)
        }
        c.addView(tete)
    }

    private fun ecranReseau() {
        val c = page("Réseau", "Tout ce qui est branché sur le Wi-Fi de la maison")
        fun montrer(l: List<AppareilReseau>, enCours: Boolean) {
            c.removeAllViews()
            if (enCours) attente(c, "Recherche sur tout le Wi-Fi… (environ 15 secondes)")
            if (l.isEmpty() && !enCours) texte(c, "Aucun appareil trouvé. Ce téléphone est-il bien sur le Wi-Fi de la maison ?", 16f, cTexte)
            for ((g, titre) in GENRES) {
                val groupe = l.filter { it.genre == g }
                if (groupe.isEmpty()) continue
                val n = groupe.count { it.present }
                if (enCours) entete(c, titre, -1, "vérification…") else entete(c, titre, if (n > 0) 1 else 0, "$n / ${groupe.size} connecté(s)")
                grille(c, groupe.map { a ->
                    // Pendant la recherche, les appareils déjà connus restent ouvrables (vérification en cours)
                    val etat = if (enCours) "Vérification…" else if (a.present) "Connecté" else "Non connecté"
                    val info = etat + " · " + a.ip + (if (a.marque.isNotEmpty()) " · " + a.marque else "") + "\n" + capacite(a)
                    val t = tuile(a.affiche, info, voyant = if (enCours) -1 else if (a.present) 1 else 0) {
                        if (enCours) a.present = true
                        ouvrirAppareil(a)
                    }
                    if (!enCours && !a.present) t.alpha = 0.55f
                    t
                })
            }
            if (!enCours) {
                bouton(c, "Rechercher de nouveau") { dernierScan = null; rafraichir() }
                if (l.any { !it.present }) bouton(c, "Oublier les appareils non connectés") {
                    prefs.edit().putString("reseau_connus", org.json.JSONArray(l.filter { it.present }.map { it.json() }).toString()).apply()
                    dernierScan = l.filter { it.present }
                    rafraichir()
                }
                texte(c, "Un téléphone ou une tablette n'apparaît ici que si Ma Maison y est installée et que « Partager ce téléphone » y est activé (dans Réglages). Sans ça, Android ne laisse rien voir.", 13f)
                texte(c, "Les appareils qui ne partagent rien (prises, ampoules, la plupart des télés) apparaissent avec leur voyant, mais il n'y a rien à ouvrir dedans.", 13f)
            }
        }
        val deja = dernierScan
        if (deja != null) { montrer(deja, false); return }
        montrer(reseau.trier(reseau.connus().onEach { it.present = false }), true)
        enFond({ reseau.chercher() }) { l -> dernierScan = l; montrer(l, false) }
    }

    /** Ce qu'on peut faire avec l'appareil, en une ligne. */
    private fun capacite(a: AppareilReseau): String = when {
        a.genre == "telephone" -> "Ses photos, vidéos et musiques (avec son code)"
        a.dlna.isNotEmpty() -> "Ses vidéos, photos et musiques"
        a.genre == "pc" && (445 in a.ports || 139 in a.ports) -> "Ses dossiers partagés" + (if (8790 in a.ports) " + Ma Maison" else "")
        a.genre == "pc" && 8790 in a.ports -> "PC de Ma Maison"
        a.genre == "camera" -> "Image en direct (avec son identifiant)"
        8009 in a.ports || a.genre == "enceinte" -> "Reçoit ce que tu envoies (bouton « Envoyer »)"
        else -> "Sur le Wi-Fi, ne partage rien"
    }

    private fun ouvrirAppareil(a: AppareilReseau, type: String = "tout") {
        if (!a.present) { message("${a.affiche} n'est pas connecté en ce moment (éteint, ou hors du Wi-Fi). Touche « Rechercher de nouveau » quand il est allumé."); return }
        // Un même appareil peut avoir plusieurs choses à ouvrir (ex. un PC avec partages et serveur de médias) : on propose
        val choix = ArrayList<Pair<String, () -> Unit>>()
        if (a.dlna.isNotEmpty()) choix.add("Serveur de vidéos et musique" to { ouvrir(a.affiche, { dossierDlna(a, type, a.affiche, "0") }) })
        if (445 in a.ports || 139 in a.ports) choix.add("Dossiers partagés" to { ouvrir(a.affiche, { partagesPc(a, type) }) })
        if (8790 in a.ports) choix.add("Disques du PC (Ma Maison)" to { ouvrir("Vidéos", { medias(if (type == "tout") "videos" else type, "Vidéos") }) })
        if (a.genre != "telephone" && choix.size > 1) {
            AlertDialog.Builder(this).setTitle(a.affiche)
                .setItems(choix.map { it.first }.toTypedArray()) { _, w -> choix[w].second() }
                .setNegativeButton("Annuler", null).afficher()
            return
        }
        when {
            a.genre == "telephone" -> ouvrir(a.affiche, { telephoneDistant(a, type, "") })
            a.dlna.isNotEmpty() -> ouvrir(a.affiche, { dossierDlna(a, type, a.affiche, "0") })
            a.genre == "pc" && (445 in a.ports || 139 in a.ports) -> ouvrir(a.affiche, { partagesPc(a, type) })
            a.genre == "pc" && 8790 in a.ports -> ouvrir("Vidéos", { medias("videos", "Vidéos") })
            a.genre == "camera" -> ouvrir(a.affiche, { cameraReseau(a) })
            8009 in a.ports || a.genre == "enceinte" -> message("${a.affiche} reçoit ce que tu envoies : ouvre Vidéos, Musique ou Photos, puis « Envoyer ».")
            else -> message("${a.affiche} est bien sur le Wi-Fi, mais il ne partage aucun fichier.")
        }
    }

    /** Dans Vidéos, Photos et Musique : les autres sources du réseau. */
    private fun sourcesReseau(c: LinearLayout, type: String) {
        val l = (dernierScan ?: reseau.connus()).filter { it.dlna.isNotEmpty() || it.genre == "telephone" || (it.genre == "pc" && (445 in it.ports || 139 in it.ports)) }
        if (l.isEmpty()) {
            entete(c, "Sur le réseau", null)
            texte(c, "Rien d'autre pour l'instant. Ouvre la tuile Réseau pour chercher les autres PC, la Freebox, les serveurs et les téléphones.", 13f)
            return
        }
        entete(c, "Sur le réseau", if (l.any { it.present || dernierScan == null }) 1 else 0)
        val vues = l.map { a ->
            val t = tuile(a.affiche, capacite(a), voyant = if (dernierScan == null) -1 else if (a.present) 1 else 0) {
                if (dernierScan == null) a.present = true
                ouvrirAppareil(a, type)
            }
            if (dernierScan != null && !a.present) t.alpha = 0.55f
            t
        }
        grille(c, vues)
        // Vérification rapide en fond (sans relancer toute la recherche)
        enFond({ l.map { reseau.repond(it) } }) { etats ->
            l.forEachIndexed { i, a -> a.present = etats[i] }
            vues.forEachIndexed { i, v ->
                v.findViewWithTag<View>("voyant")?.let { colorerVoyant(it, if (etats[i]) 1 else 0) }
                v.alpha = if (etats[i]) 1f else 0.55f
            }
        }
    }

    /** Dossier générique (serveur de médias, partage Windows, téléphone) : mêmes listes rapides que pour le PC. */
    private fun dossierSource(type: String, nom: String, cle: String, charger: () -> String?, erreur: String,
                              fabriqueLien: (String) -> String, sous: (String, String) -> Unit) {
        val c = page(nom, defilant = false)
        val connu = dossiersConnus[cle]
        if (connu != null) remplirDossier(c, type, cle, connu.texte, fabriqueLien, sous) else attente(c, "Lecture…")
        enFond({ try { charger() } catch (e: Throwable) { null } }) { t ->
            if (t == null) {
                c.removeAllViews()
                texte(c, erreur, 16f, cTexte)
                bouton(c, "Réessayer") { rafraichir() }
                return@enFond
            }
            if (connu?.texte == t) return@enFond
            dossiersConnus[cle] = Connu("", t)
            c.removeAllViews()
            remplirDossier(c, type, cle, t, fabriqueLien, sous)
        }
    }

    private fun garderType(type: String, nom: String, mime: String): Boolean {
        if (type == "tout") return true
        val x = nom.substringAfterLast('.', "").lowercase()
        if (x in Partages.extensions(type)) return true
        return when (type) { "videos" -> mime.startsWith("video"); "photos" -> mime.startsWith("image"); "musique" -> mime.startsWith("audio"); else -> true }
    }

    // ---- serveurs de médias (Freebox, Jellyfin…) ----

    private fun dossierDlna(a: AppareilReseau, type: String, nom: String, objet: String) {
        dossierSource(type, nom, "dlna|${a.dlna}|$objet|$type", {
            val l = Dlna.parcourir(a.dlna, objet) ?: return@dossierSource null
            val d = org.json.JSONArray(); val f = org.json.JSONArray()
            for (x in l) {
                if (x.dossier) d.put(JSONObject().put("nom", x.titre).put("chemin", x.id))
                else if (garderType(type, x.titre, x.type)) f.put(JSONObject().put("nom", x.titre).put("chemin", x.lien).put("taille", x.taille))
            }
            JSONObject().put("dossiers", d).put("fichiers", f).toString()
        }, "${a.affiche} ne répond pas (éteint, ou serveur de médias arrêté).", { it }) { n, id -> dossierDlna(a, type, n, id) }
    }

    // ---- partages Windows ----

    private fun partagesPc(a: AppareilReseau, type: String) {
        val c = page(a.affiche, "Dossiers partagés de ce PC")
        attente(c, "Connexion au PC…")
        enFond({ try { Pair(partages.partages(a.ip), null) } catch (e: Throwable) { Pair(null, partages.raison(e)) } }) { (l, err) ->
            c.removeAllViews()
            if (l == null) {
                texte(c, "Connexion refusée : $err.", 16f, cTexte)
                texte(c, "Entre une fois l'identifiant et le mot de passe Windows de ce PC (ceux qu'on tape pour ouvrir la session). Ils restent seulement sur ce téléphone.", 14f)
                val u = champ(c, "Identifiant Windows (ou adresse du compte Microsoft)", partages.identifiant(a.ip)?.first ?: "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
                val m = champ(c, "Mot de passe Windows", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
                bouton(c, "Se connecter") { partages.retenir(a.ip, u.text.toString().trim(), m.text.toString()); rafraichir() }
                bouton(c, "Essayer sans mot de passe") { partages.retenir(a.ip, "", ""); rafraichir() }
                return@enFond
            }
            if (l.isEmpty()) texte(c, "Ce PC ne partage aucun dossier. Sur le PC : clic droit sur un dossier > Propriétés > Partage.", 15f, cTexte)
            grille(c, l.map { p -> tuile(p.nom, "Dossier partagé") { ouvrir("${a.affiche}/${p.nom}", { dossierSmb(type, p.nom, p.chemin) }) } })
            bouton(c, "Changer d'identifiant Windows") { partages.oublier(a.ip); partages.retenir(a.ip, "?", "?"); rafraichir() }
        }
    }

    private fun dossierSmb(type: String, nom: String, chemin: String) {
        val ip = reseau.monIp()
        dossierSource(type, nom, "smb|$chemin|$type", {
            val l = partages.lister(chemin, Partages.extensions(type))
            val d = org.json.JSONArray(); val f = org.json.JSONArray()
            for (x in l) if (x.dossier) d.put(JSONObject().put("nom", x.nom).put("chemin", x.chemin))
                         else f.put(JSONObject().put("nom", x.nom).put("chemin", x.chemin).put("taille", x.taille))
            JSONObject().put("dossiers", d).put("fichiers", f).toString()
        }, "Ce dossier partagé ne répond pas (PC éteint, ou accès refusé).", { Relais.lienSmb(this, ip, it) }) { n, ch -> dossierSmb(type, n, ch) }
    }

    // ---- téléphones avec Ma Maison ----

    private fun telephoneDistant(a: AppareilReseau, type: String, dossierChoisi: String) {
        val code = prefs.getString("code_tel_${a.cle}", "") ?: ""
        if (code.isEmpty()) {
            val c = page(a.affiche)
            texte(c, "Ce téléphone partage ses photos et vidéos avec un code. Le code s'affiche sur ce téléphone, dans Ma Maison > Réglages > Partager ce téléphone.", 15f, cTexte)
            val e = champ(c, "Code du téléphone (6 chiffres)", "", InputType.TYPE_CLASS_NUMBER)
            bouton(c, "Valider") { prefs.edit().putString("code_tel_${a.cle}", e.text.toString().trim()).apply(); rafraichir() }
            return
        }
        val types = if (type == "tout") listOf("photos", "videos", "musique") else listOf(type)
        if (type == "tout") {
            val c = page(a.affiche)
            grille(c, listOf(tuile("Photos", "Photos du téléphone") { ouvrir("${a.affiche}/Photos", { telephoneDistant(a, "photos", "") }) },
                tuile("Vidéos", "Vidéos du téléphone") { ouvrir("${a.affiche}/Vidéos", { telephoneDistant(a, "videos", "") }) },
                tuile("Musique", "Musiques du téléphone") { ouvrir("${a.affiche}/Musique", { telephoneDistant(a, "musique", "") }) }))
            bouton(c, "Changer le code") { prefs.edit().remove("code_tel_${a.cle}").apply(); rafraichir() }
            return
        }
        val base = "http://${a.ip}:${Relais.PORT}/partage"
        dossierSource(type, if (dossierChoisi.isEmpty()) a.affiche else dossierChoisi, "tel|${a.ip}|$type|$dossierChoisi", {
            val t = Reseau.lire("$base/liste?type=${types[0]}&code=" + Reseau.encode(code), 20000)
            if (t == null) {
                // Code refusé ? on le redemandera
                if (Reseau.lire("$base/ping", 3000) != null) prefs.edit().remove("code_tel_${a.cle}").apply()
                return@dossierSource null
            }
            val o = JSONObject(t)
            val l = o.optJSONArray("fichiers") ?: org.json.JSONArray()
            val d = org.json.JSONArray(); val f = org.json.JSONArray()
            val vus = LinkedHashSet<String>()
            for (i in 0 until l.length()) {
                val x = l.getJSONObject(i)
                val dos = x.optString("dossier")
                if (dossierChoisi.isEmpty()) { if (vus.add(dos)) d.put(JSONObject().put("nom", dos).put("chemin", dos)) }
                else if (dos == dossierChoisi) f.put(JSONObject().put("nom", x.optString("nom")).put("chemin", x.optLong("id").toString()).put("taille", x.optLong("taille")))
            }
            JSONObject().put("dossiers", d).put("fichiers", f).toString()
        }, "Ce téléphone ne répond pas, ou son code a changé (redemandé à la prochaine ouverture). Vérifie que son partage est activé.",
            { id -> "$base/fichier?type=${types[0]}&id=$id&code=" + Reseau.encode(code) }) { n, _ -> telephoneDistant(a, type, n) }
    }

    // ---- caméras du réseau ----

    private fun cameraReseau(a: AppareilReseau) {
        val c = page(a.affiche, "Caméra du réseau")
        val u0 = prefs.getString("cam_u_${a.ip}", null)
        if (u0 == null) {
            texte(c, "Entre une fois l'identifiant de la caméra (souvent sur l'étiquette, ou celui de son appli). Il reste seulement sur ce téléphone.", 15f, cTexte)
            val u = champ(c, "Identifiant de la caméra (souvent admin)", "admin", InputType.TYPE_CLASS_TEXT)
            val m = champ(c, "Mot de passe de la caméra", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            bouton(c, "Voir la caméra") { prefs.edit().putString("cam_u_${a.ip}", u.text.toString().trim()).putString("cam_p_${a.ip}", m.text.toString()).apply(); rafraichir() }
            return
        }
        attente(c, "Recherche du flux vidéo de la caméra…")
        val port = if (554 in a.ports) 554 else (a.ports.firstOrNull { it == 8554 } ?: 554)
        enFond({ Rtsp.trouver(a.ip, port, u0, prefs.getString("cam_p_${a.ip}", "") ?: "") }) { r ->
            c.removeAllViews()
            if (r.lien != null) {
                texte(c, "Flux trouvé.", 15f, cVert)
                bouton(c, "Voir en direct") { lire(arrayOf(r.lien), arrayOf(a.affiche), 0, false) }
                lire(arrayOf(r.lien), arrayOf(a.affiche), 0, false)
            } else {
                texte(c, "Impossible d'afficher la caméra : ${r.raison}.", 16f, cTexte)
                bouton(c, "Changer l'identifiant") { prefs.edit().remove("cam_u_${a.ip}").remove("cam_p_${a.ip}").apply(); rafraichir() }
                bouton(c, "Réessayer") { rafraichir() }
            }
        }
    }

    // ---- partager ce téléphone ----

    private fun demarrerPartage() {
        val i = Intent(this, PartageService::class.java)
        try { if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i) } catch (e: Exception) { }
    }

    private fun permissionsMedias(): Array<String> = if (Build.VERSION.SDK_INT >= 33)
        arrayOf("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO", "android.permission.READ_MEDIA_AUDIO", "android.permission.POST_NOTIFICATIONS")
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    private fun partagerCeTelephone() {
        val c = page("Partager ce téléphone", "Ses photos, vidéos et musiques, visibles sur le Wi-Fi de la maison")
        val actif = Relais.partageActif(this)
        if (actif) {
            texte(c, "Partage activé.", 17f, cVert)
            texte(c, "Nom sur le réseau : " + Relais.nomTelephone(), 15f, cTexte)
            texte(c, "Code à entrer sur les autres appareils :", 15f, cTexte)
            texte(c, Relais.codePartage(this), 40f, cAccent)
            texte(c, "Sans ce code, personne ne voit rien. Une notification « Partage actif » reste affichée tant que c'est activé.", 13f)
            bouton(c, "Changer le nom") { saisir("Nom de ce téléphone sur le réseau", Relais.nomTelephone()) { prefs.edit().putString("partage_nom", it.trim()).apply(); rafraichir() } }
            bouton(c, "Arrêter le partage") {
                prefs.edit().putBoolean("partage_actif", false).apply()
                stopService(Intent(this, PartageService::class.java))
                rafraichir()
            }
        } else {
            texte(c, "Partage arrêté.", 17f, cTexte)
            texte(c, "En l'activant, Android te demande une fois l'autorisation de lire les photos, vidéos et musiques de ce téléphone. Les autres appareils de la maison les voient ensuite dans Réseau, avec un code.", 14f)
            bouton(c, "Activer le partage") {
                val manquantes = permissionsMedias().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                if (Build.VERSION.SDK_INT >= 23 && manquantes.isNotEmpty()) requestPermissions(manquantes.toTypedArray(), 77)
                prefs.edit().putBoolean("partage_actif", true).apply()
                Relais.codePartage(this)
                demarrerPartage()
                rafraichir()
            }
        }
    }

    private fun pcIntrouvable(c: LinearLayout) {
        texte(c, "Le PC de la maison ne répond pas.", 17f, cTexte)
        texte(c, "Vérifie que le PC est allumé et que ce téléphone est sur le Wi-Fi de la maison. L'appli cherche toute seule sur tout le réseau.")
        bouton(c, "Réessayer") { rafraichir() }
    }

    private fun dossier(type: String, nom: String, chemin: String, baseTxt: String) {
        val c = page(nom, defilant = false)
        val cle = "$baseTxt|$type|$chemin"
        val connu = dossiersConnus[cle]
        var affiche: Connu? = null
        fun montrer(k: Connu) {
            affiche = k
            c.removeAllViews()
            remplirDossier(c, type, cle, k.texte, { ch -> passerelle.lienFichier(k.base, ch) }, { n, ch -> dossier(type, n, ch, k.base) }, { n, ch, d -> transferer(type, n, ch, d, k.base) }, k.base)
        }
        // Dossier déjà ouvert : affiché tout de suite, puis revérifié en fond
        if (connu != null) montrer(connu) else attente(c, "Lecture du dossier…")
        enFond({
            val p = baseTxt
            Pair<String?, String?>(p, Reseau.lire("$p/liste?type=$type&chemin=" + Reseau.encode(chemin), 15000))
        }) { (p, t) ->
            if (p == null || t == null) {
                c.removeAllViews()
                pcIntrouvable(c)
                return@enFond
            }
            val neuf = Connu(p, t)
            dossiersConnus[cle] = neuf
            if (affiche?.texte != t || affiche?.base != p) montrer(neuf)
        }
    }

    // ---------- âge conseillé des films (pour que les enfants sachent si un film fait peur) ----------

    /** Codes d'âge : texte affiché et couleur de la pastille (classement français : tous publics, -10, -12, -16, -18). */
    private val ages = listOf(
        Triple("tous", "Tous publics", "#3FBF6F"),
        Triple("10", "Moins de 10 ans : déconseillé", "#3FA7E0"),
        Triple("12", "Moins de 12 ans : déconseillé", "#E8C23A"),
        Triple("16", "Moins de 16 ans : interdit", "#F08A30"),
        Triple("18", "Moins de 18 ans : interdit", "#EB5757")
    )

    /** Âge d'un film ou d'un dossier : son choix, sinon celui d'un dossier au-dessus. */
    private fun ageDe(nom: String, parents: String = ""): Triple<String, String, String>? {
        val code = Rangement.codeAge(this, nom, parents) ?: return null
        return ages.firstOrNull { it.first == code }
    }

    private fun choisirCategorie(nom: String, ensuite: () -> Unit) {
        val choix = Rangement.CATEGORIES.toMutableList()
        choix.add("Enlever mon choix (catégorie automatique)")
        AlertDialog.Builder(this)
            .setTitle("Catégorie de « $nom »")
            .setItems(choix.toTypedArray()) { _, w ->
                Rangement.definir(this, nom, if (w < Rangement.CATEGORIES.size) Rangement.CATEGORIES[w] else null)
                ensuite()
            }
            .setNegativeButton("Annuler", null)
            .afficher()
    }

    /** Ligne d'infos d'un film ou d'un dossier de films : catégorie, âge (pastille de couleur) et mention « peut faire peur ». */
    private fun infosFilm(nom: String, parents: String, infos: MutableList<String>): Triple<String, String, String>? {
        Rangement.categorie(this, nom, parents)?.let { infos.add(it) }
        val age = ageDe(nom, parents)
        if (age != null) {
            infos.add("●  " + age.second)
            if (Rangement.peutFairePeur(age.first)) infos.add(Rangement.MENTION_PEUR)
        }
        return age
    }

    /** Rangée de puces à toucher pour filtrer (défile de côté). */
    private fun puces(c: LinearLayout, options: List<Pair<String, String>>, choisi: () -> String, choix: (String) -> Unit) {
        val h = android.widget.HorizontalScrollView(this)
        h.isHorizontalScrollBarEnabled = false
        val rang = LinearLayout(this)
        rang.orientation = LinearLayout.HORIZONTAL
        fun peindre() {
            for (i in options.indices) {
                val b = rang.getChildAt(i) as TextView
                val sel = options[i].first == choisi()
                b.background = rond(if (sel) cAccent else cCarte, dp(18))
                b.setTextColor(if (sel) (if (Color.luminance(cAccent) > 0.35f) Color.parseColor("#1A1A1A") else Color.WHITE) else cTexte)
            }
        }
        for ((code, lib) in options) {
            val b = TextView(this)
            b.text = lib
            b.textSize = taille(13f)
            b.setPadding(dp(14), dp(8), dp(14), dp(8))
            b.isClickable = true
            b.isFocusable = true
            b.setOnClickListener { choix(code); peindre() }
            val lp = LinearLayout.LayoutParams(-2, -2)
            lp.setMargins(dp(3), dp(3), dp(3), dp(3))
            rang.addView(b, lp)
        }
        h.addView(rang)
        c.addView(h, LinearLayout.LayoutParams(-1, -2))
        peindre()
    }

    private fun choisirAge(nom: String, ensuite: () -> Unit) {
        val choix = ages.map { it.second }.toMutableList()
        choix.add("Enlever l'indication")
        AlertDialog.Builder(this)
            .setTitle("Âge conseillé pour « $nom »")
            .setItems(choix.toTypedArray()) { _, w ->
                if (w < ages.size) prefs.edit().putString("age_$nom", ages[w].first).apply()
                else prefs.edit().remove("age_$nom").apply()
                ensuite()
            }
            .setNegativeButton("Annuler", null)
            .afficher()
    }

    /** Contenu d'un dossier : deux boutons fixes en haut, puis une liste qui ne fabrique que les lignes visibles. */
    private fun remplirDossier(c: LinearLayout, type: String, cle: String, t: String, fabriqueLien: (String) -> String, sous: (String, String) -> Unit, transfert: ((String, String, Boolean) -> Unit)? = null, baseCourante: String = "") {
        val o = try { JSONObject(t) } catch (e: Exception) { JSONObject() }
        val dossiers = o.optJSONArray("dossiers") ?: JSONArray()
        val fichiers = o.optJSONArray("fichiers") ?: JSONArray()
        val nd = dossiers.length()
        val nf = fichiers.length()
        if (nd == 0 && nf == 0) { texte(c, "Ce dossier est vide."); return }
        val noms = Array(nf) { fichiers.getJSONObject(it).optString("nom") }
        val liens = Array(nf) { fabriqueLien(fichiers.getJSONObject(it).optString("chemin")) }
        val poids = LongArray(nf) { fichiers.getJSONObject(it).optLong("taille") / (1024 * 1024) }
        // Photos : dossiers de la date la plus récente à la plus ancienne ; musique : « faites par l'IA » puis « Artistes »
        val ordre = Rangement.ordreDossiers(type, (0 until nd).map { dossiers.getJSONObject(it).optString("nom") })
        val nomsDossiers = Array(nd) { dossiers.getJSONObject(ordre[it]).optString("nom") }
        val cheminsDossiers = Array(nd) { dossiers.getJSONObject(ordre[it]).optString("chemin") }
        val parents = ecranActuel

        if (nf > 0) {
            val haut = LinearLayout(this)
            haut.orientation = LinearLayout.HORIZONTAL
            fun petit(b: Button) {
                b.textSize = taille(14f)
                val lp = LinearLayout.LayoutParams(0, -1, 1f)
                lp.setMargins(dp(4), dp(4), dp(4), dp(8))
                b.layoutParams = lp
            }
            if (type != "photos") petit(bouton(haut, if (type == "musique") "Tout écouter ici" else "Tout lire ici à la suite") { lire(liens, noms, 0, type == "musique") })
            petit(bouton(haut, if (type == "musique") "Envoyer sur une enceinte ou la télé" else "Envoyer sur la télé") { diffusion.envoyer(liens, noms, 0, type) })
            c.addView(haut, LinearLayout.LayoutParams(-1, -2))
        }

        val peutTransferer = transfert != null && Passerelle.versionDe(baseCourante) >= 4
        if (type == "videos") texte(c, "Appui long sur un film ou un dossier : choisir l'âge conseillé (pastille de couleur) ou la catégorie (Jeunesse, Animation, Action…)" + (if (peutTransferer) ", ou le transférer sur un autre disque." else ". Un dossier donne son âge et sa catégorie à tout son contenu."), 12f)
        else if (peutTransferer) texte(c, "Appui long sur un fichier ou un dossier : le transférer sur un autre disque.", 12f)
        if (transfert != null && Passerelle.versionDe(baseCourante) in 1..3) texte(c, "Pour transférer d'un disque à l'autre : mets à jour la passerelle du PC.", 12f)

        val liste = ListView(this)
        liste.divider = null
        liste.dividerHeight = 0
        liste.cacheColorHint = Color.TRANSPARENT
        liste.clipToPadding = false
        liste.setPadding(0, 0, 0, dp(24))
        liste.isFastScrollEnabled = nd + nf > 80
        // Ligne choisie : voile clair ; sur la télé, cadre blanc bien visible
        val choisi = GradientDrawable()
        choisi.cornerRadius = dp(12).toFloat()
        choisi.setColor(if (th.clair) Color.argb(30, 0, 0, 0) else Color.argb(40, 255, 255, 255))
        if (Tv.isTv(this)) choisi.setStroke(dp(3), if (th.clair) cTexte else Color.WHITE)
        liste.selector = choisi
        // Télé : le cadre de la liste n'apparaît que quand la télécommande est dans la liste (jamais deux cadres à la fois)
        if (Tv.isTv(this)) {
            choisi.alpha = 0
            liste.setOnFocusChangeListener { _, dedans -> choisi.alpha = if (dedans) 255 else 0; liste.invalidate() }
        }
        liste.setDrawSelectorOnTop(true)
        liste.adapter = object : BaseAdapter() {
            override fun getCount() = nd + nf
            override fun getItem(i: Int): Any = i
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, ancienne: View?, parent: ViewGroup?): View {
                val vue = (ancienne as? LinearLayout) ?: LinearLayout(this@MainActivity).also { ext ->
                    ext.orientation = LinearLayout.VERTICAL
                    ext.setPadding(dp(4), dp(4), dp(4), dp(4))
                    ext.layoutParams = AbsListView.LayoutParams(-1, -2)
                    val carte = LinearLayout(this@MainActivity)
                    carte.orientation = LinearLayout.VERTICAL
                    carte.background = rond(cCarte, dp(12))
                    carte.setPadding(dp(14), dp(12), dp(14), dp(12))
                    val a = TextView(this@MainActivity)
                    a.setTextColor(cTexte)
                    a.textSize = taille(16f)
                    carte.addView(a)
                    val b = TextView(this@MainActivity)
                    b.setTextColor(cGris)
                    b.textSize = taille(12f)
                    carte.addView(b)
                    ext.addView(carte, LinearLayout.LayoutParams(-1, -2))
                }
                val carte = vue.getChildAt(0) as LinearLayout
                val a = carte.getChildAt(0) as TextView
                val b = carte.getChildAt(1) as TextView
                val nomLigne = if (i < nd) nomsDossiers[i] else noms[i - nd]
                val infos = ArrayList<String>()
                val age = if (type == "videos") infosFilm(nomLigne, parents, infos) else null
                if (i < nd) {
                    a.text = "▸  " + nomsDossiers[i]
                    if (type == "photos") Rangement.dateDeDossier(nomsDossiers[i])?.let { infos.add(Rangement.libelleDate(it)) }
                    if (type == "musique") Rangement.libelleMusique(Rangement.groupeMusique(nomsDossiers[i]))?.let { infos.add(it) }
                    infos.add("Dossier")
                } else {
                    val f = i - nd
                    a.text = noms[f]
                    if (poids[f] > 0) infos.add("${poids[f]} Mo")
                }
                b.text = infos.joinToString("   ·   ")
                b.setTextColor(if (age != null) Color.parseColor(age.third) else cGris)
                b.visibility = if (infos.isEmpty()) View.GONE else View.VISIBLE
                return vue
            }
        }
        liste.setOnItemClickListener { _, _, i, _ ->
            if (i < nd) ouvrir(ecranActuel + "/" + nomsDossiers[i], { sous(nomsDossiers[i], cheminsDossiers[i]) })
            else {
                val f = i - nd
                if (type == "photos") ouvrir("Photo", { photo(liens, noms, f) }) else lire(liens, noms, f, type == "musique")
            }
        }
        if (type == "videos" || peutTransferer) liste.setOnItemLongClickListener { _, _, i, _ ->
            val nomLigne = if (i < nd) nomsDossiers[i] else noms[i - nd]
            val cheminLigne = if (i < nd) cheminsDossiers[i] else fichiers.getJSONObject(i - nd).optString("chemin")
            val choix = ArrayList<Pair<String, () -> Unit>>()
            if (peutTransferer) choix.add("Transférer sur un autre disque" to { transfert?.invoke(nomLigne, cheminLigne, i < nd); Unit })
            if (type == "videos") choix.add("Âge conseillé" to { choisirAge(nomLigne) { (liste.adapter as BaseAdapter).notifyDataSetChanged() } })
            if (type == "videos") choix.add("Catégorie" to { choisirCategorie(nomLigne) { (liste.adapter as BaseAdapter).notifyDataSetChanged() } })
            if (choix.size == 1) choix[0].second()
            else AlertDialog.Builder(this).setTitle(nomLigne)
                .setItems(choix.map { it.first }.toTypedArray()) { _, w -> choix[w].second() }
                .setNegativeButton("Annuler", null).afficher()
            true
        }
        // On retrouve la liste là où on l'avait laissée
        positions[cle]?.let { liste.setSelectionFromTop(it[0], it[1]) }
        liste.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(v: AbsListView?, etat: Int) {}
            override fun onScroll(v: AbsListView?, premier: Int, visibles: Int, total: Int) {
                if (visibles > 0) positions[cle] = intArrayOf(premier, liste.getChildAt(0)?.top ?: 0)
            }
        })
        c.addView(liste, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    // ---------- transfert d'un disque à l'autre ----------

    private fun lettreDe(chemin: String) = if (chemin.length >= 2 && chemin[1] == ':') chemin.substring(0, 2).uppercase() else ""

    /** Étape 1 : choisir le disque de destination parmi les disques connectés (sauf celui de l'original). */
    private fun transferer(type: String, nom: String, chemin: String, estDossier: Boolean, baseTxt: String) {
        val attenteFenetre = AlertDialog.Builder(this).setTitle("Transférer « $nom »").setMessage("Recherche des disques connectés…")
            .setNegativeButton("Annuler", null).afficher()
        thread {
            val p: String? = baseTxt
            val t = Reseau.lire("$baseTxt/racines?type=$type", 25000)
            ui.post {
                try { attenteFenetre.dismiss() } catch (e: Exception) { }
                if (isFinishing) return@post
                if (p == null || t == null) { message("Le PC de la maison ne répond pas."); return@post }
                if (Passerelle.versionDe(p) < 4) { message("Mets à jour la passerelle de ce PC."); return@post }
                val tab = try { JSONObject(t).optJSONArray("racines") } catch (e: Exception) { null } ?: JSONArray()
                val source = lettreDe(chemin)
                val disques = ArrayList<JSONObject>()
                for (i in 0 until tab.length()) {
                    val o = tab.getJSONObject(i)
                    if (o.optBoolean("entier") && o.optBoolean("connecte", false) && o.optString("disque") != source) disques.add(o)
                }
                if (disques.isEmpty()) {
                    message("Aucun autre disque de ce PC n'est connecté en ce moment. Le transfert se fait entre disques d'un même PC : choisis un disque du même PC (branche ou allume-le, puis réessaie).")
                    return@post
                }
                val noms = disques.map { Supports.nomDisque(it.optString("disque"), it.optString("nomDisque")) }
                AlertDialog.Builder(this).setTitle("Transférer « $nom » vers quel disque de ce PC ?")
                    .setItems(noms.toTypedArray()) { _, w ->
                        choisirDestination(p, type, nom, chemin, estDossier, disques[w].optString("chemin"), noms[w])
                    }
                    .setNegativeButton("Annuler", null).afficher()
            }
        }
    }

    /** Étape 2 : choisir le sous-dossier de destination (ou la racine du disque), en descendant dossier par dossier. */
    private fun choisirDestination(p: String, type: String, nom: String, source: String, estDossier: Boolean, racine: String, nomDisque: String) {
        var courant = racine
        val vue = LinearLayout(this)
        vue.orientation = LinearLayout.VERTICAL
        vue.setPadding(dp(20), dp(8), dp(20), dp(0))
        val ou = TextView(this)
        ou.textSize = 14f
        ou.setPadding(0, dp(4), 0, dp(8))
        vue.addView(ou)
        val liste = ListView(this)
        vue.addView(liste, LinearLayout.LayoutParams(-1, dp(280)))
        var noms = listOf<String>()
        var chemins = listOf<String>()
        fun adapter() {
            liste.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, noms.map { "▸  $it" })
        }
        lateinit var fenetre: AlertDialog
        fun charger(ch: String) {
            courant = ch
            ou.text = "Destination : $ch\nTouche un dossier pour l'ouvrir, ou « Transférer ici »."
            noms = listOf(); chemins = listOf(); adapter()
            thread {
                val t = Reseau.lire("$p/liste?type=$type&chemin=" + Reseau.encode(ch), 20000)
                ui.post {
                    if (isFinishing || courant != ch) return@post
                    val d = (try { JSONObject(t ?: "").optJSONArray("dossiers") } catch (e: Exception) { null }) ?: JSONArray()
                    noms = List(d.length()) { d.getJSONObject(it).optString("nom") }
                    chemins = List(d.length()) { d.getJSONObject(it).optString("chemin") }
                    if (t == null) ou.text = "Destination : $ch\nCe dossier ne répond pas."
                    else if (noms.isEmpty()) ou.text = "Destination : $ch\nPas de sous-dossier ici : tu peux transférer ici."
                    adapter()
                }
            }
        }
        liste.setOnItemClickListener { _, _, i, _ -> if (i < chemins.size) charger(chemins[i]) }
        fenetre = AlertDialog.Builder(this).setTitle("Où mettre « $nom » sur $nomDisque ?").setView(vue)
            .setPositiveButton("Transférer ici", null)
            .setNeutralButton("Dossier du dessus", null)
            .setNegativeButton("Annuler", null).afficher()
        fenetre.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val dest = courant
            fenetre.dismiss()
            demarrerTransfert(p, nom, source, estDossier, dest)
        }
        fenetre.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val sep = courant.trimEnd('\\', '/').lastIndexOf('\\')
            val haut = if (sep > 1) courant.trimEnd('\\', '/').substring(0, sep) else racine
            if (courant.trimEnd('\\', '/') == racine.trimEnd('\\', '/')) message("Tu es déjà à la racine du disque.") else charger(haut)
        }
        charger(racine)
    }

    /** Étape 3 : lancer la copie sur le PC, suivre l'avancement, puis proposer d'effacer l'original. */
    private fun demarrerTransfert(p: String, nom: String, source: String, estDossier: Boolean, dest: String) {
        val barre = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        barre.max = 100
        val info = TextView(this)
        info.text = "Démarrage…"
        info.textSize = 16f
        val boite = LinearLayout(this)
        boite.orientation = LinearLayout.VERTICAL
        boite.setPadding(dp(24), dp(16), dp(24), dp(8))
        boite.addView(info)
        boite.addView(barre, LinearLayout.LayoutParams(-1, -2))
        val fenetre = AlertDialog.Builder(this).setTitle("Transfert de « $nom »").setView(boite).setCancelable(false)
            .setNegativeButton("Masquer") { _, _ -> message("Le transfert continue sur le PC. Rien ne sera effacé sans ta réponse.") }
            .afficher()
        fun mo(o: Long) = (o / (1024 * 1024)).toString()
        thread {
            val dep = Reseau.lireAvecCode("$p/transfert?source=" + Reseau.encode(source) + "&dest=" + Reseau.encode(dest), 15000)
            val id = try { JSONObject(dep.second).optString("id") } catch (e: Exception) { "" }
            if (dep.first != 200 || id.isEmpty()) {
                val raison = try { JSONObject(dep.second).optString("erreur") } catch (e: Exception) { "" }
                ui.post {
                    try { fenetre.dismiss() } catch (e: Exception) { }
                    if (!isFinishing) AlertDialog.Builder(this).setTitle("Transfert impossible")
                        .setMessage(if (dep.first == 0) "Le PC de la maison ne répond pas. Rien n'a été copié ni effacé." else (raison.ifEmpty { "La passerelle a refusé." } + "\nRien n'a été copié ni effacé."))
                        .setPositiveButton("D'accord", null).afficher()
                }
                return@thread
            }
            var sansReponse = 0
            while (true) {
                val r = Reseau.lireAvecCode("$p/transfert/etat?id=$id", 10000)
                val o = try { JSONObject(r.second) } catch (e: Exception) { null }
                if (r.first != 200 || o == null) {
                    sansReponse++
                    if (sansReponse >= 8) {
                        ui.post {
                            try { fenetre.dismiss() } catch (e: Exception) { }
                            if (!isFinishing) AlertDialog.Builder(this).setTitle("Le PC ne répond plus")
                                .setMessage("Le suivi du transfert est perdu. Rien n'a été effacé. Vérifie le disque de destination avant de réessayer.")
                                .setPositiveButton("D'accord", null).afficher()
                        }
                        return@thread
                    }
                    Thread.sleep(1500)
                    continue
                }
                sansReponse = 0
                val etat = o.optString("etat")
                val copie = o.optLong("copie")
                val total = o.optLong("total")
                val fich = o.optString("fichier")
                if (etat == "copie" || etat == "verification") {
                    ui.post {
                        if (etat == "copie") {
                            barre.progress = if (total > 0) (copie * 100 / total).toInt() else 0
                            info.text = "Copie en cours : " + mo(copie) + " Mo sur " + mo(total) + " Mo" + (if (fich.isNotEmpty()) "\nFichier : $fich" else "")
                        } else {
                            barre.progress = 100
                            info.text = "Vérification de la copie (taille et empreinte SHA-256)" + (if (fich.isNotEmpty()) "\nFichier : $fich" else "")
                        }
                    }
                    Thread.sleep(1000)
                    continue
                }
                ui.post {
                    try { fenetre.dismiss() } catch (e: Exception) { }
                    if (isFinishing) return@post
                    dossiersConnus.clear()
                    if (etat == "verifie") {
                        AlertDialog.Builder(this).setTitle("Transfert réussi et vérifié")
                            .setMessage("« $nom » est bien copié sur l'autre disque : même taille, même empreinte SHA-256.\n\nEffacer l'original sur l'autre disque ?")
                            .setCancelable(false)
                            .setPositiveButton("Oui") { _, _ -> effacerOriginal(p, id, nom) }
                            .setNegativeButton("Non") { _, _ -> message("L'original est gardé. La copie reste aussi sur le nouveau disque."); rafraichir() }
                            .afficher()
                    } else {
                        val raison = o.optString("erreur").ifEmpty { "Le transfert a échoué." }
                        AlertDialog.Builder(this).setTitle("Le transfert a échoué")
                            .setMessage(raison + "\n\nLa copie ratée a été retirée. L'original est intact.")
                            .setPositiveButton("D'accord") { _, _ -> rafraichir() }.afficher()
                    }
                }
                return@thread
            }
        }
    }

    private fun effacerOriginal(p: String, id: String, nom: String) {
        thread {
            val r = Reseau.lireAvecCode("$p/transfert/effacer?id=$id", 120000)
            val raison = try { JSONObject(r.second).optString("erreur") } catch (e: Exception) { "" }
            ui.post {
                if (isFinishing) return@post
                dossiersConnus.clear()
                if (r.first == 200) message("L'original de « $nom » est effacé.")
                else AlertDialog.Builder(this).setTitle("Effacement incomplet")
                    .setMessage(if (r.first == 0) "Le PC ne répond pas. L'original n'a pas été effacé." else raison.ifEmpty { "L'original n'a pas été effacé." })
                    .setPositiveButton("D'accord", null).afficher()
                rafraichir()
            }
        }
    }

    private fun ligne(parent: LinearLayout, titre: String, info: String, action: () -> Unit): LinearLayout {
        val l = LinearLayout(this)
        l.orientation = LinearLayout.VERTICAL
        l.background = rond(cCarte, dp(12))
        l.setPadding(dp(14), dp(12), dp(14), dp(12))
        val a = TextView(this)
        a.text = titre
        a.setTextColor(cTexte)
        a.textSize = taille(16f)
        l.addView(a)
        if (info.isNotEmpty()) {
            val b = TextView(this)
            b.text = info
            b.setTextColor(cGris)
            b.textSize = taille(12f)
            l.addView(b)
        }
        l.setOnClickListener { action() }
        effetAppui(l)
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.setMargins(dp(4), dp(4), dp(4), dp(4))
        parent.addView(l, lp)
        return l
    }

    private fun lire(liens: Array<String>, noms: Array<String>, index: Int, musique: Boolean) {
        val i = Intent(this, LecteurActivity::class.java)
        i.putExtra("liens", liens)
        i.putExtra("noms", noms)
        i.putExtra("index", index)
        i.putExtra("musique", musique)
        startActivity(i)
    }

    private fun photo(liens: Array<String>, noms: Array<String>, depart: Int) {
        var index = depart
        val racine = FrameLayout(this)
        racine.tag = "sansRobot"
        racine.setBackgroundColor(Color.BLACK)
        val image = VuePhoto(this)
        racine.addView(image, FrameLayout.LayoutParams(-1, -1))
        val nom = TextView(this)
        nom.setTextColor(Color.WHITE)
        nom.textSize = 15f
        nom.setShadowLayer(6f, 0f, 0f, Color.BLACK)
        nom.setPadding(dp(16), dp(16), dp(16), dp(16))
        racine.addView(nom, FrameLayout.LayoutParams(-1, -2))
        val bas = LinearLayout(this)
        bas.orientation = LinearLayout.VERTICAL
        bas.setPadding(dp(12), dp(8), dp(12), dp(16))
        fun rangee(): LinearLayout {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            bas.addView(r, LinearLayout.LayoutParams(-1, -2))
            return r
        }
        fun btn(r: LinearLayout, t: String, icone: String?, action: () -> Unit): Button {
            val b = Button(this)
            b.text = t
            b.isAllCaps = false
            b.textSize = 13f
            b.maxLines = 1
            b.setPadding(dp(2), dp(10), dp(2), dp(10))
            b.setTextColor(Color.WHITE)
            b.background = rond(Color.argb(170, 40, 44, 52), dp(12))
            if (icone != null) Visuels.iconeDrawable(this, th, icone)?.let { d ->
                d.setBounds(0, 0, dp(32), dp(32))
                b.setCompoundDrawables(null, d, null, null)
            }
            b.setOnClickListener { action() }
            val lp = LinearLayout.LayoutParams(0, -2, 1f)
            lp.setMargins(dp(4), dp(4), dp(4), dp(4))
            r.addView(b, lp)
            return b
        }
        // La rotation choisie est retenue pour chaque photo (par son nom)
        fun cleRotation() = "rotation_" + noms[index]
        val r1 = rangee()
        btn(r1, "Tourner à gauche", "rot_gauche") { prefs.edit().putInt(cleRotation(), image.tourner(-1)).apply() }
        btn(r1, "Agrandir", "plein_ecran") { image.basculerZoom() }
        btn(r1, "Tourner à droite", "rot_droite") { prefs.edit().putInt(cleRotation(), image.tourner(1)).apply() }
        val r2 = rangee()
        val prec = btn(r2, "Précédente", "precedent") { }
        btn(r2, "Sur la télé", "tele") { diffusion.envoyer(liens, noms, index, "photos") }
        val suiv = btn(r2, "Suivante", "suivant") { }
        val lpb = FrameLayout.LayoutParams(-1, -2)
        lpb.gravity = Gravity.BOTTOM
        racine.addView(bas, lpb)
        val aide = TextView(this)
        aide.text = "Deux doigts ou double appui : agrandir. Glisser : photo suivante. Un appui : cacher les boutons."
        aide.setTextColor(Color.argb(200, 255, 255, 255))
        aide.textSize = 12f
        aide.setShadowLayer(6f, 0f, 0f, Color.BLACK)
        aide.setPadding(dp(16), 0, dp(16), 0)
        bas.addView(aide, 0)
        val roue = ProgressBar(this)
        val lpr = FrameLayout.LayoutParams(dp(48), dp(48))
        lpr.gravity = Gravity.CENTER
        racine.addView(roue, lpr)
        setContentView(racine)
        image.appuiSimple = {
            val v = if (bas.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            bas.visibility = v
            nom.visibility = v
        }

        val largeur = max(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        fun charger() {
            nom.text = "${noms[index]}   (${index + 1}/${noms.size})"
            roue.visibility = View.VISIBLE
            val demande = index
            thread {
                val o = Reseau.octets(liens[demande], 20000)
                val bmp = try {
                    if (o == null) null else {
                        val opt = BitmapFactory.Options()
                        opt.inJustDecodeBounds = true
                        BitmapFactory.decodeByteArray(o, 0, o.size, opt)
                        // Assez de détails pour agrandir, sans dépasser la mémoire
                        var ech = 1
                        while (opt.outWidth / ech > largeur * 3 / 2 || opt.outHeight / ech > largeur * 3 / 2) ech *= 2
                        val o2 = BitmapFactory.Options()
                        o2.inSampleSize = ech
                        BitmapFactory.decodeByteArray(o, 0, o.size, o2)
                    }
                } catch (e: Throwable) { null }
                ui.post {
                    if (demande != index || isFinishing) return@post
                    roue.visibility = View.GONE
                    if (bmp == null) message("Cette image ne peut pas s'afficher.")
                    image.montrer(bmp, prefs.getInt(cleRotation(), 0))
                }
            }
        }
        val avant = { if (index > 0) { index--; charger() } else message("C'est la première photo.") }
        val apres = { if (index < liens.size - 1) { index++; charger() } else message("C'est la dernière photo.") }
        prec.setOnClickListener { avant() }
        suiv.setOnClickListener { apres() }
        image.precedente = avant
        image.suivante = apres
        charger()
    }

    // ---------- appareils de la maison ----------

    private fun moteurAbsent(c: LinearLayout) {
        texte(c, "Le moteur de la maison n'est pas encore installé sur le PC.", 17f, cTexte)
        texte(c, "Ce module est prêt : dès que le moteur sera installé et tes appareils branchés, ils apparaîtront ici tout seuls.")
    }

    /** Tous les appareils connus : moteur du PC (s'il existe) + Smart Life. Hors du fil de l'écran. */
    internal fun appareilsMaison(): List<Appareil>? {
        if (!moteur.pret) moteur.recupererDepuisPasserelle(passerelle.trouver())
        val l = ArrayList<Appareil>()
        var unOk = false
        if (moteur.pret) moteur.appareils()?.let { l.addAll(it); unOk = true }
        if (smartLife.pret) smartLife.appareils()?.let { l.addAll(it); unOk = true }
        return if (unOk) l.sortedBy { it.nom.lowercase() } else null
    }

    /** Allume / éteint / inverse, quel que soit le système de l'appareil. */
    private fun agir(a: Appareil, allumer: Boolean?): Boolean {
        if (smartLife.estSmartLife(a)) return smartLife.agir(a, allumer)
        val d = JSONObject().put("entity_id", a.id)
        return when (allumer) {
            null -> moteur.basculer(a)
            true -> if (a.domaine == "cover") moteur.service("cover", "open_cover", d) else moteur.service("homeassistant", "turn_on", d)
            false -> if (a.domaine == "cover") moteur.service("cover", "close_cover", d) else moteur.service("homeassistant", "turn_off", d)
        }
    }

    /** YouPub : la version télé si elle est installée (Freebox), sinon YouPub normale. */
    private fun ouvrirYouPub() {
        for (p in listOf("fr.hadesdray.youpub.tv", "fr.hadesdray.youpub")) {
            packageManager.getLaunchIntentForPackage(p)?.let { startActivity(it); return }
        }
        // Pas encore là : Ma Maison l'installe elle-même (la version télé sur une télé, sinon la version télé aussi, plus légère).
        message("Installation de YouPub TV : valide quand Android le demande.")
        miseAJour.installerYouPubTv()
    }

    private fun ouvrirAppli(paquet: String, nom: String) {
        val i = packageManager.getLaunchIntentForPackage(paquet)
        if (i != null) { startActivity(i); return }
        // 1) le magasin d'applis, 2) sa page dans le navigateur
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$paquet")))
        } catch (e: Exception) {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$paquet"))) }
            catch (e2: Exception) { message("L'appli $nom n'est pas installée sur cet appareil.") }
        }
    }

    private fun chargerAppareils(c: LinearLayout, suite: (List<Appareil>) -> Unit) {
        val att = attente(c, "Chargement des appareils…")
        enFond({ appareilsMaison() }) { l ->
            c.removeView(att)
            when {
                l != null -> { appareilsCache = l; suite(l) }
                !moteur.pret && !smartLife.pret -> {
                    texte(c, "Aucun système d'appareils n'est encore relié.", 17f, cTexte)
                    texte(c, "Relie ton compte Smart Life : c'est à faire une seule fois.")
                    bouton(c, "Relier Smart Life") { ouvrir("Relier Smart Life", { relierSmartLife() }) }
                }
                else -> {
                    texte(c, "Les appareils ne répondent pas.", 17f, cTexte)
                    if (smartLife.erreur.isNotEmpty()) texte(c, smartLife.erreur)
                    bouton(c, "Réessayer") { rafraichir() }
                }
            }
        }
    }

    private fun libelleEtat(a: Appareil): String = when (a.etat) {
        "on" -> "Allumé"
        "off" -> "Éteint"
        "open" -> "Ouvert"
        "closed" -> "Fermé"
        "opening" -> "S'ouvre…"
        "closing" -> "Se ferme…"
        "locked" -> "Verrouillé"
        "unlocked" -> "Déverrouillé"
        "playing" -> "En lecture"
        "paused" -> "En pause"
        "idle", "standby" -> "En veille"
        "unavailable" -> "Injoignable"
        "unknown" -> "Inconnu"
        "home" -> "À la maison"
        "not_home" -> "Absent"
        else -> a.etat + (if (a.unite.isNotEmpty()) " " + a.unite else "")
    }

    private fun appareilsDe(titre: String, domaines: Set<String>, motUnitaire: String) {
        val c = page(titre)
        chargerAppareils(c) { tous ->
            val l = tous.filter { it.domaine in domaines }
            if (l.isEmpty()) {
                texte(c, "Aucun $motUnitaire branché pour l'instant.", 16f, cTexte)
                texte(c, "Va dans « Ajouter un appareil » depuis l'accueil.")
                return@chargerAppareils
            }
            grille(c, l.map { tuileAppareil(it, true) })
            texte(c, "Appui long sur un appareil : choisir sa pièce, régler l'alerte.", 12f)
            if (domaines.contains("light")) bouton(c, "Tout éteindre") {
                enFond({ l.filter { it.allume }.forEach { agir(it, false) } }) { ui.postDelayed({ rafraichir() }, 900) }
            }
            if (domaines.contains("media_player")) {
                texte(c, "Touche un appareil pour lecture ou pause. Pour le volume :")
                for (a in l) {
                    val rangee = LinearLayout(this)
                    rangee.orientation = LinearLayout.HORIZONTAL
                    val n = TextView(this)
                    n.text = a.nom
                    n.setTextColor(cTexte)
                    n.textSize = taille(15f)
                    rangee.addView(n, LinearLayout.LayoutParams(0, -2, 1f))
                    for ((lib, srv) in listOf("Volume −" to "volume_down", "Volume +" to "volume_up")) {
                        val b = Button(this)
                        b.text = lib
                        b.isAllCaps = false
                        b.setOnClickListener { enFond({ moteur.service("media_player", srv, JSONObject().put("entity_id", a.id)) }) { } }
                        rangee.addView(b)
                    }
                    c.addView(rangee)
                }
            }
            minuteur = Runnable { rafraichir() }.also { ui.postDelayed(it, 15000) }
        }
    }

    // ---------- jeux en streaming ----------

    /** Services connus : nom, appli Android, adresse de la version navigateur. */
    private val servicesJeux = listOf(
        Triple("GeForce Now", "com.nvidia.geforcenow", "https://play.geforcenow.com"),
        Triple("Xbox (jeux dans le nuage)", "com.gamepass", "https://www.xbox.com/fr-FR/play"),
        Triple("Amazon Luna", "com.amazon.luna", "https://luna.amazon.fr"),
        Triple("Boosteroid", "com.boosteroid.streaming", "https://cloud.boosteroid.com")
    )

    private fun ouvrirJeu(nom: String, paquet: String, web: String) {
        // 1) l'appli si elle est installée, 2) la version navigateur, 3) le magasin
        val i = if (paquet.isNotEmpty()) packageManager.getLaunchIntentForPackage(paquet) else null
        if (i != null) { startActivity(i); return }
        if (web.isNotEmpty()) {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web))); return } catch (e: Exception) { }
        }
        if (paquet.isNotEmpty()) ouvrirAppli(paquet, nom) else message("Impossible d'ouvrir $nom.")
    }

    private fun jeux() {
        val c = page("Jeux", "Tes jeux en streaming : tes comptes et tes parties restent chez chaque service, sur toutes les tablettes.")
        // Jeux installés sur tes PC (ROG, PC fixe), joués à distance par l'appli gratuite Moonlight
        val moonlight = packageManager.getLaunchIntentForPackage("com.limelight") != null
        val pcs = ArrayList<View>()
        pcs.add(tuile("Jeux des PC", if (moonlight) "Tes jeux du ROG et du PC fixe, ici — par l'appli Moonlight" else "Installer l'appli gratuite Moonlight (une fois)", format = GRANDE, voyant = if (moonlight) 1 else 0) {
            if (moonlight) ouvrirJeu("Moonlight", "com.limelight", "") else ouvrirAppli("com.limelight", "Moonlight")
        })
        pcs.add(tuile("Jeux rétro", "Les jeux rétro de tes PC (NES, Super Nintendo, Mega Drive, Game Boy…) : à jouer ici ou sur le PC", format = GRANDE) { ouvrir("Jeux rétro", { jeuxRetro() }) })
        rangees(c, pcs, 1)
        texte(c, if (moonlight) "Le PC doit être allumé. La première fois, Moonlight affiche un code à 4 chiffres à valider sur le PC." else "Il faudra aussi le programme gratuit Sunshine sur chaque PC : à installer quand ton PC sera relié à Claude.", 12f)
        bouton(c, "Tester la connexion") { ouvrir("Test de connexion", { ecranConnexion() }) }
        val tuiles = ArrayList<View>()
        for ((nom, paquet, web) in servicesJeux) {
            val installee = packageManager.getLaunchIntentForPackage(paquet) != null
            tuiles.add(tuile(nom, if (installee) "Appli installée" else "S'ouvre dans le navigateur") { ouvrirJeu(nom, paquet, web) })
        }
        val ajoutes = (prefs.getString("jeux_ajoutes", "") ?: "").split("\n").filter { it.contains("|") }
        for (ligneJeu in ajoutes) {
            val (nom, paquet) = ligneJeu.split("|", limit = 2)
            tuiles.add(tuile(nom, "Ajouté par toi — appui long pour retirer") { ouvrirJeu(nom, paquet, "") }.also { v ->
                v.setOnLongClickListener {
                    val reste = ajoutes.filter { it != ligneJeu }.joinToString("\n")
                    prefs.edit().putString("jeux_ajoutes", reste).apply()
                    message("$nom retiré de la page Jeux.")
                    rafraichir()
                    true
                }
            })
        }
        grille(c, tuiles)
        bouton(c, "Ajouter une autre appli de jeu de cette tablette") { choisirAppliJeu() }
        texte(c, "La première fois sur chaque tablette, connecte-toi à ton compte dans le service. Ensuite c'est retenu.")
        texte(c, "Amazon Luna a fortement réduit son service en 2026 : certains jeux n'y sont plus.")
    }

    private fun choisirAppliJeu() {
        val principal = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val applis = packageManager.queryIntentActivities(principal, 0)
            .map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }
            .filter { it.second != packageName }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
        if (applis.isEmpty()) { message("Aucune appli trouvée."); return }
        AlertDialog.Builder(this)
            .setTitle("Quelle appli de jeu ajouter ?")
            .setItems(applis.map { it.first }.toTypedArray()) { _, w ->
                val (nom, paquet) = applis[w]
                val actuel = prefs.getString("jeux_ajoutes", "") ?: ""
                prefs.edit().putString("jeux_ajoutes", (if (actuel.isEmpty()) "" else actuel + "\n") + "$nom|$paquet").apply()
                message("$nom ajouté à la page Jeux.")
                rafraichir()
            }
            .setNegativeButton("Annuler", null)
            .afficher()
    }

    // ---------- jeux rétro ----------

    private var rechercheRetro = ""
    private var triRetro = 0
    private var retroDernierEssai = 0L
    private var retroForcer = false
    private var pileRetro = 0
    private var testEnCours = false
    private var triHisto = 0
    private val poolImages = java.util.concurrent.Executors.newFixedThreadPool(2)

    private fun courant(ecran: String, prof: Int) = !isFinishing && ecran == ecranActuel && prof == pile.size

    private fun norm(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    /** PC allumés : ceux déjà vus, sinon une recherche sur le Wi-Fi. À appeler hors du fil de l'écran. */
    private fun pcsDisponibles(progres: (String) -> Unit, avecPasserelle: Boolean): List<AppareilReseau> {
        fun bon(a: AppareilReseau) = a.genre == "pc" && (445 in a.ports || 139 in a.ports || (avecPasserelle && 8790 in a.ports))
        dernierScan?.filter { it.present && bon(it) }?.let { if (it.isNotEmpty()) return it }
        val vivants = reseau.connus().filter { bon(it) && reseau.repond(it) }
        if (vivants.isNotEmpty()) { vivants.forEach { it.present = true }; return vivants }
        progres("Recherche des PC sur le Wi-Fi… (environ 15 secondes)")
        val l = reseau.chercher()
        dernierScan = l
        val trouves = l.filter { it.present && bon(it) }
        if (trouves.isNotEmpty()) return trouves
        // Adresse du PC donnée à la main (réglage existant) : on l'essaie directement
        val man = (prefs.getString("passerelle_manuelle", null) ?: "").substringAfter("//").substringBefore(":").trim()
        if (man.isNotEmpty()) {
            val ports = reseau.sonder(man)
            if (ports.isNotEmpty()) {
                val a = AppareilReseau(man, man, "PC ($man)", "pc", ports, present = true)
                if (bon(a)) return listOf(a)
            }
        }
        return trouves
    }

    private fun jeuxRetro() {
        pileRetro = pile.size
        val c = page("Jeux rétro", "Les jeux rétro de tes PC, classés par console")
        val etat = retro.etat()
        val ancien = etat == null || System.currentTimeMillis() - etat.date > 24L * 3600 * 1000
        val lancer = (ancien || retroForcer) && System.currentTimeMillis() - retroDernierEssai > 90000
        var progres: TextView? = null
        if (lancer) {
            retroDernierEssai = System.currentTimeMillis()
            retroForcer = false
            val att = attente(c, if (etat == null) "Recherche des jeux sur tes PC…" else "Mise à jour de la liste…") as LinearLayout
            progres = att.getChildAt(1) as TextView
        }
        montrerRetro(c, etat, lancer)
        if (lancer) {
            val ecran = ecranActuel
            val prof = pile.size
            val p = progres
            thread {
                val pcs = pcsDisponibles({ t -> ui.post { if (courant(ecran, prof)) p?.text = t } }, false)
                retro.actualiser(pcs) { t -> ui.post { if (courant(ecran, prof)) p?.text = t } }
                ui.post { if (courant(ecran, prof)) rafraichir() }
            }
        }
    }

    private fun montrerRetro(c: LinearLayout, etat: Retro.Etat?, enCours: Boolean) {
        if (etat == null || etat.jeux.isEmpty()) {
            if (!enCours) {
                texte(c, "Aucun jeu rétro trouvé pour l'instant.", 17f, cTexte)
                texte(c, "Ma Maison cherche dans D_fixe/Retro sur le PC fixe, puis dans les dossiers « roms » des PC allumés. Allume le PC (même Wi-Fi que cet appareil), ou choisis le dossier toi-même.", 14f)
            }
        } else {
            val sources = etat.racines.joinToString(" ; ") { it.pc + " : " + it.chemin.removePrefix("smb://" + it.ip + "/").trimEnd('/') }
            texte(c, "${etat.jeux.size} jeux — $sources", 13f)
            val recherche = champ(c, "Chercher un jeu", rechercheRetro, InputType.TYPE_CLASS_TEXT)
            val zone = LinearLayout(this)
            zone.orientation = LinearLayout.VERTICAL
            recherche.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    val t = s?.toString() ?: ""
                    if (t != rechercheRetro) { rechercheRetro = t; remplirRetro(zone, etat) }
                }
            })
            c.addView(zone, LinearLayout.LayoutParams(-1, -2))
            remplirRetro(zone, etat)
        }
        bouton(c, "Actualiser la liste") { retroForcer = true; retroDernierEssai = 0; rafraichir() }
        bouton(c, "Dossier des jeux rétro") { ouvrir("Dossier des jeux rétro", { dossiersRetro() }) }
        val manettes = manettesBranchees()
        texte(c, if (manettes.isEmpty()) "Manette : aucune pour l'instant. Tu peux en associer une en Bluetooth, elle sert dans les jeux." else "Manette reconnue : " + manettes.joinToString(", ") + ".", 13f)
        bouton(c, "Manette Bluetooth") { ouvrir("Bluetooth", { ecranBluetooth() }) }
    }

    private fun trierJeux(l: List<JeuRetro>): List<JeuRetro> = when (triRetro) {
        1 -> l.sortedByDescending { it.nom.lowercase() }
        2 -> l.sortedWith(compareBy<JeuRetro>({ Consoles.avecId(it.console)?.nom ?: "" }, { it.nom.lowercase() }))
        else -> l.sortedBy { it.nom.lowercase() }
    }

    private fun texteTri() = "Tri : " + listOf("A à Z", "Z à A", "Par console")[triRetro] + " (toucher pour changer)"

    private fun boutonTri(p: LinearLayout, suite: () -> Unit): Button {
        lateinit var b: Button
        b = bouton(p, texteTri()) { triRetro = (triRetro + 1) % 3; b.text = texteTri(); suite() }
        return b
    }

    private fun remplirRetro(zone: LinearLayout, etat: Retro.Etat) {
        zone.removeAllViews()
        val q = norm(rechercheRetro.trim())
        if (q.isNotEmpty()) {
            val r = trierJeux(etat.jeux.filter { norm(it.nom).contains(q) })
            texte(zone, if (r.isEmpty()) "Aucun jeu ne correspond." else "${r.size} jeu(x) trouvé(s)", 14f, cTexte)
            if (r.size > 1) boutonTri(zone) { remplirRetro(zone, etat) }
            for (j in r.take(60)) zone.addView(ligneJeu(j, true), LinearLayout.LayoutParams(-1, -2))
            if (r.size > 60) texte(zone, "Précise la recherche pour voir les ${r.size - 60} autres.", 13f)
            return
        }
        val parChemin = etat.jeux.associateBy { it.chemin }
        val rec = retro.recents().mapNotNull { parChemin[it] }.take(5)
        if (rec.isNotEmpty()) {
            entete(zone, "Récemment joués", null)
            for (j in rec) zone.addView(ligneJeu(j, true), LinearLayout.LayoutParams(-1, -2))
        }
        val fav = retro.favoris().mapNotNull { parChemin[it] }.take(10)
        if (fav.isNotEmpty()) {
            entete(zone, "Mes favoris", null)
            for (j in fav) zone.addView(ligneJeu(j, true), LinearLayout.LayoutParams(-1, -2))
        }
        entete(zone, "Consoles", null)
        val parConsole = etat.jeux.groupBy { it.console }
        grille(zone, Consoles.liste.filter { parConsole.containsKey(it.id) }.map { k ->
            val n = parConsole[k.id]!!.size
            tuile(k.nom, "$n jeu" + (if (n > 1) "x" else "") + " — " + Consoles.etiquette(k, this)) { ouvrir(k.nom, { consoleRetro(k.id) }) }
        })
    }

    private fun chargerJaquette(v: ImageView, j: JeuRetro) {
        Retro.cacheImages.get(j.image)?.let { v.setImageBitmap(it); return }
        v.tag = j.image
        poolImages.execute {
            val b = retro.jaquette(j.image, 120)
            if (b != null) ui.post { if (v.tag == j.image) v.setImageBitmap(b) }
        }
    }

    private fun mo(o: Long): String = if (o >= 1024 * 1024) "${o / (1024 * 1024)} Mo" else "${o / 1024} Ko"

    private fun ligneJeu(j: JeuRetro, clic: Boolean): View {
        val k = Consoles.avecId(j.console)
        val ext = LinearLayout(this)
        ext.orientation = LinearLayout.VERTICAL
        ext.setPadding(dp(4), dp(4), dp(4), dp(4))
        val carte = LinearLayout(this)
        carte.orientation = LinearLayout.HORIZONTAL
        carte.gravity = Gravity.CENTER_VERTICAL
        carte.background = rond(cCarte, dp(12))
        carte.setPadding(dp(14), dp(12), dp(14), dp(12))
        if (j.image.isNotEmpty()) {
            val im = ImageView(this)
            im.scaleType = ImageView.ScaleType.FIT_CENTER
            chargerJaquette(im, j)
            val lp = LinearLayout.LayoutParams(dp(52), dp(52))
            lp.setMargins(0, 0, dp(12), 0)
            carte.addView(im, lp)
        }
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        val a = TextView(this)
        a.text = j.nom
        a.setTextColor(cTexte)
        a.textSize = taille(16f)
        a.maxLines = 2
        a.ellipsize = android.text.TextUtils.TruncateAt.END
        col.addView(a)
        val b = TextView(this)
        b.text = (k?.nom ?: "Console inconnue") + " · " + mo(j.taille) + (if (retro.estFavori(j)) " · favori" else "")
        b.setTextColor(cGris)
        b.textSize = taille(12f)
        col.addView(b)
        carte.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        ext.addView(carte, LinearLayout.LayoutParams(-1, -2))
        if (clic) { carte.setOnClickListener { choixJeu(j) }; effetAppui(carte) }
        return ext
    }

    private fun consoleRetro(id: String) {
        val k = Consoles.avecId(id) ?: return
        val c = page(k.nom, defilant = false)
        val tous = retro.etat()?.jeux?.filter { it.console == id } ?: emptyList()
        val ici = Consoles.jouableIci(k, this)
        texte(c, Consoles.etiquette(k, this) + (if (ici == 0) " : cette console demande trop de mémoire pour cet appareil, mieux vaut jouer sur le PC." else "."), 13f, if (ici == 0) cRouge else cVert)
        var affiches: List<JeuRetro> = trierJeux(tous)
        val liste = ListView(this)
        liste.divider = null
        liste.dividerHeight = 0
        liste.cacheColorHint = Color.TRANSPARENT
        liste.clipToPadding = false
        liste.setPadding(0, 0, 0, dp(24))
        liste.isFastScrollEnabled = tous.size > 80
        val choisi = GradientDrawable()
        choisi.cornerRadius = dp(12).toFloat()
        choisi.setColor(if (th.clair) Color.argb(30, 0, 0, 0) else Color.argb(40, 255, 255, 255))
        if (Tv.isTv(this)) choisi.setStroke(dp(3), if (th.clair) cTexte else Color.WHITE)
        liste.selector = choisi
        if (Tv.isTv(this)) {
            choisi.alpha = 0
            liste.setOnFocusChangeListener { _, dedans -> choisi.alpha = if (dedans) 255 else 0; liste.invalidate() }
        }
        liste.setDrawSelectorOnTop(true)
        val adaptateur = object : BaseAdapter() {
            override fun getCount() = affiches.size
            override fun getItem(i: Int): Any = i
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, ancienne: View?, parent: ViewGroup?): View {
                val v = ligneJeu(affiches[i], false)
                v.layoutParams = AbsListView.LayoutParams(-1, -2)
                return v
            }
        }
        liste.adapter = adaptateur
        liste.setOnItemClickListener { _, _, i, _ -> if (i in affiches.indices) choixJeu(affiches[i]) }
        fun filtrer() {
            val q = norm(rechercheRetro.trim())
            affiches = trierJeux(if (q.isEmpty()) tous else tous.filter { norm(it.nom).contains(q) })
            adaptateur.notifyDataSetChanged()
        }
        val recherche = champ(c, "Chercher dans ${k.nom} (${tous.size} jeux)", "", InputType.TYPE_CLASS_TEXT)
        recherche.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { rechercheRetro = s?.toString() ?: ""; filtrer() }
        })
        rechercheRetro = ""
        boutonTri(c) { filtrer() }
        c.addView(liste, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    /** Fenêtre de choix d'un jeu : jaquette, description, Jouer ici, Jouer sur le PC, favori. */
    private fun choixJeu(j: JeuRetro) {
        val k = Consoles.avecId(j.console) ?: return
        val ici = Consoles.jouableIci(k, this)
        val fond = LinearLayout(this)
        fond.orientation = LinearLayout.VERTICAL
        fond.setPadding(dp(14), dp(14), dp(14), dp(10))
        val defil = ScrollView(this)
        defil.addView(fond)
        val d = AlertDialog.Builder(this).setView(defil).create()
        d.window?.setBackgroundDrawable(rond(cFond, dp(18)))
        if (j.image.isNotEmpty()) {
            val im = ImageView(this)
            im.scaleType = ImageView.ScaleType.FIT_CENTER
            chargerJaquette(im, j)
            fond.addView(im, LinearLayout.LayoutParams(-1, dp(150)))
        }
        texte(fond, j.nom, 20f, cTexte)
        texte(fond, k.nom + " · " + mo(j.taille) + " · sur " + j.pc, 13f)
        if (j.description.isNotBlank()) texte(fond, j.description.take(400), 13f, cTexte)
        texte(fond, Consoles.etiquette(k, this) + (if (ici == 0) " : cette console demande trop de mémoire pour cet appareil." else "."), 14f, if (ici == 0) cRouge else cVert)
        bouton(fond, if (ici == 0) "Jouer ici (déconseillé)" else "Jouer ici") { d.dismiss(); jouerIci(j) }
        bouton(fond, "Jouer sur le PC") { d.dismiss(); jouerSurPc(j) }
        val b = bouton(fond, if (retro.estFavori(j)) "Retirer des favoris" else "Ajouter aux favoris") {}
        b.setOnClickListener {
            val f = retro.basculerFavori(j)
            b.text = if (f) "Retirer des favoris" else "Ajouter aux favoris"
            message(if (f) "${j.nom} ajouté aux favoris." else "${j.nom} retiré des favoris.")
        }
        bouton(fond, "Fermer") { d.dismiss() }
        d.show()
    }

    // ---- jouer ici : copie dans le cache puis RetroArch ----

    private fun jouerIci(j: JeuRetro) {
        val k = Consoles.avecId(j.console) ?: return
        val essai = prefs.getBoolean("retro_essai", false)
        val paquet = retro.paquetInstalle()
        if (paquet == null && !essai) { proposerRetroArch(); return }
        val p = paquet ?: "com.retroarch"
        val noyau = retro.noyauChoisi(k)
        if (retro.noyauAbsent(p, noyau) == true) { aideNoyau(noyau, p) { copierEtLancer(j, p, noyau) }; return }
        copierEtLancer(j, p, noyau)
    }

    private fun copierEtLancer(j: JeuRetro, paquet: String, noyau: String) {
        val barre = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        barre.max = 100
        val info = TextView(this)
        info.text = "Copie de ${j.nom} sur cet appareil…"
        info.textSize = 16f
        val boite = LinearLayout(this)
        boite.orientation = LinearLayout.VERTICAL
        boite.setPadding(dp(24), dp(16), dp(24), dp(8))
        boite.addView(info)
        boite.addView(barre, LinearLayout.LayoutParams(-1, -2))
        var annule = false
        val fenetre = AlertDialog.Builder(this).setTitle("Préparation du jeu").setView(boite).setCancelable(false)
            .setNegativeButton("Annuler") { _, _ -> annule = true }.afficher()
        thread {
            var chemin: String? = null
            var erreur = ""
            try {
                chemin = retro.copier(j, { fait, total ->
                    if (total > 0) ui.post { barre.progress = (fait * 100 / total).toInt(); info.text = "Copie de ${j.nom} : ${fait / (1024 * 1024)} sur ${total / (1024 * 1024)} Mo" }
                }, { annule })
            } catch (e: InterruptedException) {
                erreur = ""
            } catch (e: Throwable) {
                erreur = if (e is IllegalStateException) (e.message ?: "") else partages.raison(e)
            }
            val fini: String? = chemin
            val err = erreur
            ui.post {
                try { fenetre.dismiss() } catch (e: Exception) { }
                if (isFinishing) return@post
                if (fini == null) {
                    if (err.isNotEmpty()) message("Impossible de copier le jeu : $err.")
                    return@post
                }
                retro.noterRecent(j)
                val i = retro.intention(paquet, noyau, fini)
                try {
                    startActivity(i)
                } catch (e: Throwable) {
                    Log.i(Retro.ETIQUETTE, "RetroArch ne s'ouvre pas : $e")
                    if (retro.paquetInstalle() == null) proposerRetroArch() else message("RetroArch ne s'ouvre pas. Ouvre-le une fois à la main, puis réessaie.")
                }
            }
        }
    }

    private fun aideNoyau(noyau: String, paquet: String, malgreTout: (() -> Unit)? = null) {
        val b = AlertDialog.Builder(this).setTitle("Il manque le cœur « $noyau »")
            .setMessage("Ce jeu a besoin d'un petit module de RetroArch.\n1. Ouvre RetroArch.\n2. Menu principal > Mise à jour en ligne > Téléchargeur de cœurs.\n3. Choisis « $noyau », puis reviens ici.")
            .setPositiveButton("Ouvrir RetroArch") { _, _ -> packageManager.getLaunchIntentForPackage(paquet)?.let { startActivity(it) } }
            .setNegativeButton("Fermer", null)
        if (malgreTout != null) b.setNeutralButton("Lancer quand même") { _, _ -> malgreTout() }
        b.afficher()
    }

    private fun proposerRetroArch() {
        AlertDialog.Builder(this).setTitle("RetroArch n'est pas installé")
            .setMessage("RetroArch est l'appli gratuite qui fait tourner les jeux rétro. Ma Maison la télécharge depuis F-Droid (catalogue d'applis libres) ou depuis le serveur officiel de RetroArch, puis Android te demande de valider l'installation.")
            .setPositiveButton("Installer RetroArch") { _, _ ->
                message("Recherche de la dernière version de RetroArch…")
                thread {
                    val u = retro.adresseApk()
                    ui.post {
                        if (isFinishing) return@post
                        if (u == null) message("Impossible de trouver RetroArch : vérifie la connexion internet, puis réessaie.")
                        else miseAJour.installerRetroArch(u)
                    }
                }
            }
            .setNegativeButton("Plus tard", null).afficher()
    }

    // ---- jouer sur le PC (Moonlight) ----

    private fun jouerSurPc(j: JeuRetro) {
        val lancer: () -> Unit = {
            retro.noterRecent(j)
            if (packageManager.getLaunchIntentForPackage("com.limelight") == null) {
                AlertDialog.Builder(this).setTitle("Moonlight n'est pas installé")
                    .setMessage("Moonlight est l'appli gratuite qui affiche le PC sur cet appareil. Installe-la une fois, puis reviens.")
                    .setPositiveButton("Installer Moonlight") { _, _ -> ouvrirAppli("com.limelight", "Moonlight") }
                    .setNegativeButton("Plus tard", null).afficher()
            } else {
                AlertDialog.Builder(this).setTitle("Jouer sur le PC")
                    .setMessage("Moonlight ne se laisse pas piloter par une autre appli : il va s'ouvrir.\n1. Touche le PC « ${j.pc} » (adresse ${j.ip}).\n2. Touche RetroBat (ou EmulationStation).\n3. Choisis ${j.nom} (${Consoles.avecId(j.console)?.nom ?: ""}).")
                    .setPositiveButton("Ouvrir Moonlight") { _, _ -> ouvrirJeu("Moonlight", "com.limelight", "") }
                    .setNegativeButton("Fermer", null).afficher()
            }
        }
        if (connexion.testRecentBon()) { lancer(); return }
        AlertDialog.Builder(this).setTitle("Tester la connexion ?")
            .setMessage("Un test de 20 secondes dit si le Wi-Fi est assez bon pour jouer sur le PC, et quels réglages choisir.")
            .setPositiveButton("Tester") { _, _ -> ouvrir("Test de connexion", { ecranConnexion(lancer, true) }) }
            .setNegativeButton("Jouer sans tester") { _, _ -> lancer() }.afficher()
    }

    // ---- dossier des jeux rétro ----

    private fun dossiersRetro() {
        val c = page("Dossier des jeux rétro", "Où Ma Maison trouve tes jeux")
        texte(c, "Ma Maison cherche toute seule : d'abord D_fixe/Retro sur le PC fixe, puis les dossiers « roms » ou « Retro » de chaque PC allumé. Tu peux aussi ajouter un dossier à la main.", 14f)
        val etat = retro.etat()
        val manuels = retro.manuels()
        entete(c, "Dossiers utilisés", null)
        if (etat == null || etat.racines.isEmpty()) texte(c, "Aucun dossier pour l'instant.", 14f)
        else for (r in etat.racines) {
            texte(c, r.pc + " : " + r.chemin.removePrefix("smb://" + r.ip + "/").trimEnd('/') + (if (r.manuel) " (choisi par toi)" else " (trouvé tout seul)"), 14f, cTexte)
            if (manuels.any { it.chemin == r.chemin }) bouton(c, "Retirer ce dossier") { retro.retirerManuel(r.chemin); retroForcer = true; retroDernierEssai = 0; rafraichir() }
        }
        for (m in manuels) if (etat == null || etat.racines.none { it.chemin == m.chemin }) {
            texte(c, m.pc + " : " + m.chemin.removePrefix("smb://" + m.ip + "/").trimEnd('/') + " (choisi par toi)", 14f, cTexte)
            bouton(c, "Retirer ce dossier") { retro.retirerManuel(m.chemin); retroForcer = true; retroDernierEssai = 0; rafraichir() }
        }
        bouton(c, "Ajouter un dossier") { ouvrir("Choisir un PC", { choisirPcRetro() }) }
        bouton(c, "Chercher de nouveau") { retroForcer = true; retroDernierEssai = 0; onBackPressed() }
    }

    private fun choisirPcRetro() {
        val c = page("Choisir un PC", "Le PC où se trouvent les jeux")
        val att = attente(c, "Recherche des PC…")
        val ecran = ecranActuel
        val prof = pile.size
        thread {
            val l = pcsDisponibles({ }, false)
            ui.post {
                if (!courant(ecran, prof)) return@post
                c.removeView(att)
                if (l.isEmpty()) {
                    texte(c, "Aucun PC avec des dossiers partagés n'est allumé. Allume-le (même Wi-Fi), puis réessaie.", 15f, cTexte)
                    bouton(c, "Réessayer") { rafraichir() }
                } else grille(c, l.map { a -> tuile(a.nom, "Choisir un de ses dossiers") { ouvrir(a.nom, { choisirDossierRetro(a, "smb://${a.ip}/") }) } })
            }
        }
    }

    private fun choisirDossierRetro(a: AppareilReseau, chemin: String) {
        val nom = chemin.trimEnd('/').substringAfterLast('/').ifEmpty { a.nom }
        val c = page(nom, "Ouvre les dossiers jusqu'à celui des jeux, puis choisis-le")
        val racine = chemin == "smb://${a.ip}/"
        if (!racine) bouton(c, "Choisir ce dossier") {
            retro.ajouterManuel(RacineRetro(a.ip, a.nom, chemin.trimEnd('/') + "/", true))
            retroForcer = true; retroDernierEssai = 0
            message("Dossier ajouté : $nom.")
            while (pile.size > pileRetro && pile.size > 1) pile.removeAt(pile.size - 1)
            ecranActuel = "Jeux rétro"
            sens = -1
            rafraichir()
            sens = 0
        }
        val att = attente(c, "Lecture…")
        val ecran = ecranActuel
        val prof = pile.size
        thread {
            val l: List<Partages.Entree>? = try {
                if (racine) partages.partages(a.ip) else partages.lister(chemin, emptySet()).filter { it.dossier }
            } catch (e: Throwable) { null }
            ui.post {
                if (!courant(ecran, prof)) return@post
                c.removeView(att)
                if (l == null) texte(c, "Ce dossier ne répond pas (accès refusé ou PC éteint).", 15f, cTexte)
                else if (l.isEmpty()) texte(c, "Pas de sous-dossier ici.", 15f)
                else grille(c, l.map { d -> tuile(d.nom, "Dossier") { ouvrir(d.nom, { choisirDossierRetro(a, d.chemin) }) } })
            }
        }
    }

    // ---------- test de la connexion ----------

    private var dernierResultat: ResultatTest? = null

    private fun ecranConnexion(suite: (() -> Unit)? = null, auto: Boolean = false) {
        val c = page("Test de connexion", "Pour jouer sur les PC de la maison")
        texte(c, "Le test mesure, pendant 20 secondes environ, le temps de réponse, les pertes et le débit entre cet appareil et chaque PC allumé, puis vers internet. Il dit si c'est assez bon pour jouer et quels réglages choisir.", 14f)
        val zone = LinearLayout(this)
        zone.orientation = LinearLayout.VERTICAL
        c.addView(zone, LinearLayout.LayoutParams(-1, -2))
        val r = dernierResultat
        val frais = r != null && System.currentTimeMillis() - r.date < 60000
        when {
            testEnCours -> texte(zone, "Un test est déjà en cours…", 14f)
            auto && !frais -> lancerTestConnexion(zone, suite)
            r != null -> afficherResultat(zone, r, suite)
            else -> bouton(zone, "Lancer le test") { lancerTestConnexion(zone, suite) }
        }
        bouton(c, "Historique des tests") { ouvrir("Historique des tests", { historiqueConnexion() }) }
    }

    private fun lancerTestConnexion(zone: LinearLayout, suite: (() -> Unit)?) {
        if (testEnCours) return
        testEnCours = true
        zone.removeAllViews()
        val att = attente(zone, "Préparation du test…") as LinearLayout
        val msg = att.getChildAt(1) as TextView
        val ecran = ecranActuel
        val prof = pile.size
        thread {
            var res: ResultatTest? = null
            try {
                val pcs = pcsDisponibles({ t -> ui.post { if (courant(ecran, prof)) msg.text = t } }, true)
                // un fichier connu de chaque PC (de la bibliothèque rétro) pour mesurer le débit
                val fichiers = HashMap<String, String>()
                retro.etat()?.jeux?.groupBy { it.ip }?.forEach { (ip, l) -> l.maxByOrNull { it.taille }?.let { if (it.taille >= 1_000_000) fichiers[ip] = it.chemin } }
                res = connexion.tester(pcs, fichiers) { t -> ui.post { if (courant(ecran, prof)) msg.text = t } }
            } catch (e: Throwable) {
                Log.i(Connexion.ETIQUETTE, "test en erreur : $e")
            }
            val fin: ResultatTest? = res
            ui.post {
                testEnCours = false
                if (fin != null) dernierResultat = fin
                if (!courant(ecran, prof)) return@post
                zone.removeAllViews()
                if (fin == null) {
                    texte(zone, "Le test n'a pas pu se faire. Vérifie que cet appareil est sur le Wi-Fi, puis réessaie.", 15f, cTexte)
                    bouton(zone, "Lancer le test") { lancerTestConnexion(zone, suite) }
                } else afficherResultat(zone, fin, suite)
            }
        }
    }

    private fun ligneMesure(m: MesureCible): String =
        if (!m.joignable) "${m.nom} : ne répond pas"
        else m.nom + " : réponse ${"%.0f".format(m.rttMs)} ms · gigue ${"%.0f".format(m.gigueMs)} ms · pertes ${"%.0f".format(m.pertePct)} % · débit " +
            (if (m.debitMbps < 0) "non mesuré" else "${"%.0f".format(m.debitMbps)} Mb/s")

    private fun afficherResultat(zone: LinearLayout, r: ResultatTest, suite: (() -> Unit)?) {
        zone.removeAllViews()
        val couleur = when (r.verdict) { 2 -> cVert; 1 -> cAccent; else -> cRouge }
        texte(zone, ResultatTest.libelle(r.verdict), 26f, couleur)
        texte(zone, r.raison, 15f, cTexte)
        val w = r.wifi
        texte(zone, "Cet appareil : " + w.texteBande() + (if (w.texteSignal().isNotEmpty()) ", " + w.texteSignal() else "") + (if (w.lienMbps > 0 && !w.cable) ", liaison " + w.lienMbps + " Mb/s" else ""), 14f, cTexte)
        entete(zone, "Mesures", null)
        for (m in r.pcs) texte(zone, ligneMesure(m), 13f, cTexte)
        if (r.pcs.isEmpty()) texte(zone, "Aucun PC allumé trouvé sur le Wi-Fi.", 13f)
        r.internet?.let { texte(zone, ligneMesure(it), 13f, cTexte) }
        entete(zone, "Réglages conseillés dans Moonlight", null)
        texte(zone, r.reglage.texte(), 16f, cAccent)
        texte(zone, "Moonlight ne peut pas être réglé par une autre appli : ouvre Moonlight > Réglages > Réglages vidéo de base, puis recopie ces trois valeurs (résolution, images par seconde, débit).", 13f)
        if (packageManager.getLaunchIntentForPackage("com.limelight") != null) bouton(zone, "Ouvrir Moonlight") { ouvrirJeu("Moonlight", "com.limelight", "") }
        entete(zone, "Conseils", null)
        for (t in r.conseils) texte(zone, "• $t", 14f, cTexte)
        if (suite != null) bouton(zone, "Continuer vers Moonlight") { suite() }
        bouton(zone, "Refaire le test") { lancerTestConnexion(zone, suite) }
    }

    private fun historiqueConnexion() {
        val c = page("Historique des tests", "Les derniers tests de connexion")
        val l = connexion.historique()
        if (l.isEmpty()) { texte(c, "Aucun test pour l'instant. Lance un test depuis la page Jeux.", 15f, cTexte); return }
        val zone = LinearLayout(this)
        zone.orientation = LinearLayout.VERTICAL
        val noms = listOf("Plus récents d'abord", "Meilleurs résultats d'abord", "Par appareil")
        lateinit var b: Button
        fun remplir() {
            zone.removeAllViews()
            val tri = when (triHisto) {
                1 -> l.sortedWith(compareBy<Connexion.Historique>({ -it.verdict }, { -it.date }))
                2 -> l.sortedWith(compareBy<Connexion.Historique>({ it.appareil.lowercase() }, { -it.date }))
                else -> l.sortedByDescending { it.date }
            }
            val fmt = SimpleDateFormat("d MMM yyyy 'à' HH:mm", Locale.FRANCE)
            for (h in tri) {
                val carte = LinearLayout(this)
                carte.orientation = LinearLayout.VERTICAL
                carte.background = rond(cCarte, dp(12))
                carte.setPadding(dp(14), dp(12), dp(14), dp(12))
                val a = TextView(this)
                a.text = ResultatTest.libelle(h.verdict)
                a.setTextColor(when (h.verdict) { 2 -> cVert; 1 -> cAccent; else -> cRouge })
                a.textSize = taille(17f)
                a.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                carte.addView(a)
                texte(carte, fmt.format(Date(h.date)) + " · " + h.appareil, 13f, cTexte)
                texte(carte, h.bande + (if (h.rtt >= 0) " · réponse ${"%.0f".format(h.rtt)} ms" else "") + (if (h.debit >= 0) " · ${"%.0f".format(h.debit)} Mb/s" else ""), 12f)
                val lp = LinearLayout.LayoutParams(-1, -2)
                lp.setMargins(dp(4), dp(5), dp(4), dp(5))
                zone.addView(carte, lp)
            }
        }
        b = bouton(c, "Tri : " + noms[triHisto] + " (toucher pour changer)") { triHisto = (triHisto + 1) % 3; b.text = "Tri : " + noms[triHisto] + " (toucher pour changer)"; remplir() }
        c.addView(zone, LinearLayout.LayoutParams(-1, -2))
        remplir()
    }

    private fun teleEnceintes() {
        val c = page("Télé et enceintes")
        texte(c, "Envoyer tes vidéos, musiques et photos du PC", 18f, cAccent)
        texte(c, "Ouvre Vidéos, Musique ou Photos, choisis un dossier, puis touche « Envoyer sur la télé » ou « Envoyer sur une enceinte ou la télé ». Ça marche avec l'enceinte Google, la Freebox Player et les télés qui acceptent la diffusion Google.", 15f, cTexte)
        bouton(c, "Télécommande de l'envoi en cours") { diffusion.telecommande() }
        bouton(c, "Vidéos") { ouvrir("Vidéos", { medias("videos", "Vidéos") }) }
        bouton(c, "Musique") { ouvrir("Musique", { medias("musique", "Musique") }) }
        texte(c, "Autres réglages des enceintes et télés", 18f, cAccent)
        bouton(c, "Ouvrir Google Home") { ouvrirAppli("com.google.android.apps.chromecast.app", "Google Home") }
        if (moteur.pret) {
            bouton(c, "Appareils du moteur de la maison") { ouvrir("Télé moteur", { appareilsDe("Télé et enceintes", setOf("media_player"), "télé ou enceinte") }) }
        }
    }

    private fun cameras() {
        val c = page("Caméras")
        chargerAppareils(c) { tous ->
            val l = tous.filter { it.domaine == "camera" }
            if (l.isEmpty()) {
                texte(c, "Aucune caméra branchée pour l'instant.", 16f, cTexte)
                texte(c, "Va dans « Ajouter un appareil » depuis l'accueil.")
                return@chargerAppareils
            }
            grille(c, l.map { a ->
                if (smartLife.estSmartLife(a)) tuile(a.nom, "S'ouvre dans Smart Life") { ouvrirAppli("com.tuya.smartlife", "Smart Life") }
                else tuile(a.nom, libelleEtat(a)) { ouvrir("Caméra", { camera(a) }) }
            })
        }
    }

    private fun camera(a: Appareil) {
        arreterMinuteur()
        val racine = FrameLayout(this)
        racine.tag = "sansRobot"
        racine.setBackgroundColor(Color.BLACK)
        val image = ImageView(this)
        image.scaleType = ImageView.ScaleType.FIT_CENTER
        racine.addView(image, FrameLayout.LayoutParams(-1, -1))
        val nom = TextView(this)
        nom.text = a.nom + "  ·  en direct"
        nom.setTextColor(Color.WHITE)
        nom.textSize = 16f
        nom.setShadowLayer(6f, 0f, 0f, Color.BLACK)
        nom.setPadding(dp(16), dp(16), dp(16), dp(16))
        racine.addView(nom, FrameLayout.LayoutParams(-1, -2))
        setContentView(racine)
        val r = object : Runnable {
            var occupe = false
            override fun run() {
                if (!occupe) {
                    occupe = true
                    thread {
                        val o = moteur.image(a)
                        val bmp = try { o?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } } catch (e: Throwable) { null }
                        ui.post {
                            occupe = false
                            if (bmp != null) image.setImageBitmap(bmp)
                            else nom.text = a.nom + "  ·  pas d'image"
                        }
                    }
                }
                ui.postDelayed(this, 1000)
            }
        }
        minuteur = r
        r.run()
    }

    private fun capteurs() {
        val c = page("Capteurs", "Température, humidité, qualité de l'air, ouvertures, présence…")
        chargerAppareils(c) { tous ->
            val l = tous.filter { it.domaine in setOf("sensor", "binary_sensor", "weather", "climate") && it.etat != "unavailable" }
            if (l.isEmpty()) {
                texte(c, "Aucun capteur branché pour l'instant.", 16f, cTexte)
                return@chargerAppareils
            }
            val ordre = listOf("temperature", "humidity", "carbon_dioxide", "pm25", "pm10", "volatile_organic_compounds", "aqi", "illuminance", "pressure", "battery")
            val noms = mapOf(
                "temperature" to "Température", "humidity" to "Humidité", "carbon_dioxide" to "Qualité de l'air (CO₂)",
                "pm25" to "Particules fines", "pm10" to "Particules", "volatile_organic_compounds" to "Polluants de l'air",
                "aqi" to "Indice de l'air", "illuminance" to "Lumière", "pressure" to "Pression", "battery" to "Piles et batteries",
                "door" to "Portes", "window" to "Fenêtres", "motion" to "Mouvements", "occupancy" to "Présence",
                "smoke" to "Fumée", "moisture" to "Fuites d'eau", "" to "Autres"
            )
            val groupes = l.groupBy { if (it.domaine == "weather") "meteo" else it.genre }
            val cles = groupes.keys.sortedBy { k -> ordre.indexOf(k).let { if (it < 0) 99 else it } }
            for (k in cles) {
                texte(c, if (k == "meteo") "Météo" else (noms[k] ?: k), 17f, cAccent)
                grille(c, groupes[k]!!.map { a ->
                    val v = when {
                        a.domaine == "binary_sensor" -> if (a.etat == "on") "Détecté / ouvert" else "Rien / fermé"
                        a.domaine == "weather" -> a.attributs.optString("temperature", "") + " °  " + a.etat
                        a.domaine == "climate" -> "Consigne " + a.attributs.optString("temperature", "?") + " °"
                        else -> libelleEtat(a)
                    }
                    tuile(a.nom, v, a.domaine == "binary_sensor" && a.etat == "on") { }
                })
            }
            minuteur = Runnable { rafraichir() }.also { ui.postDelayed(it, 30000) }
        }
    }

    private fun consommation() {
        val c = page("Consommation")
        chargerAppareils(c) { tous ->
            val prises = tous.filter { it.attributs.has("puissance") }
                .map { Appareil(it.id, it.nom, "%.1f".format(Locale.FRANCE, it.attributs.optDouble("puissance")), "W", "power", it.attributs) }
            val l = tous.filter { it.domaine == "sensor" && it.genre in setOf("energy", "power", "gas", "water", "current", "voltage") } + prises
            if (l.isEmpty()) {
                texte(c, "Aucun compteur ni prise mesurante branché pour l'instant.", 16f, cTexte)
                texte(c, "Dès qu'une prise qui mesure, un compteur ou un module de consommation sera branché, ses chiffres s'afficheront ici.")
                return@chargerAppareils
            }
            val maintenant = l.filter { it.genre == "power" }
            if (maintenant.isNotEmpty()) {
                val total = maintenant.mapNotNull { it.etat.replace(',', '.').toDoubleOrNull() }.sum()
                texte(c, "En ce moment : %.0f W".format(Locale.FRANCE, total), 26f, cTexte)
            }
            val noms = mapOf("energy" to "Électricité consommée", "power" to "Puissance en ce moment", "gas" to "Gaz", "water" to "Eau", "current" to "Courant", "voltage" to "Tension")
            for ((k, g) in l.groupBy { it.genre }) {
                texte(c, noms[k] ?: k, 17f, cAccent)
                grille(c, g.map { tuile(it.nom, libelleEtat(it)) { } })
            }
            minuteur = Runnable { rafraichir() }.also { ui.postDelayed(it, 30000) }
        }
    }

    // ---------- plannings ----------

    private fun plannings() {
        val c = page("Plannings", "Exemple : chaque jour à 17 h, allumer la lumière du salon.")
        chargerAppareils(c) { tous ->
            val pilotables = tous.filter { !smartLife.estSmartLife(it) && it.domaine in setOf("light", "switch", "cover", "lock", "media_player", "scene", "script", "fan", "climate") }
            if (pilotables.isNotEmpty() || moteur.pret) bouton(c, "Nouveau planning") {
                if (pilotables.isEmpty()) message("Aucun appareil à programmer pour l'instant.") else nouveauPlanning(pilotables)
            }
            if (tous.any { smartLife.estSmartLife(it) }) {
                texte(c, "Appareils Smart Life", 17f, cAccent)
                texte(c, "Leurs plannings se règlent dans l'appli Smart Life : ils marchent même quand ton téléphone est éteint.")
                bouton(c, "Créer un planning dans Smart Life") { ouvrirAppli("com.tuya.smartlife", "Smart Life") }
            }
            val l = tous.filter { it.domaine == "automation" }
            if (l.isEmpty() && moteur.pret) texte(c, "Aucun planning pour l'instant.")
            for (a in l) {
                val actif = a.etat == "on"
                ligne(c, a.nom, if (actif) "Actif — toucher pour mettre en pause" else "En pause — toucher pour activer") {
                    enFond({ moteur.service("automation", if (actif) "turn_off" else "turn_on", JSONObject().put("entity_id", a.id)) }) {
                        ui.postDelayed({ rafraichir() }, 600)
                    }
                }
            }
        }
    }

    private fun nouveauPlanning(pilotables: List<Appareil>) {
        val boite = LinearLayout(this)
        boite.orientation = LinearLayout.VERTICAL
        boite.setPadding(dp(16), dp(8), dp(16), dp(8))
        val heure = TimePicker(this)
        heure.setIs24HourView(true)
        heure.hour = 17
        heure.minute = 0
        boite.addView(heure)
        val jours = listOf("mon" to "Lun", "tue" to "Mar", "wed" to "Mer", "thu" to "Jeu", "fri" to "Ven", "sat" to "Sam", "sun" to "Dim")
        val cases = jours.map { (_, lib) -> CheckBox(this).also { it.text = lib; it.isChecked = true } }
        val rang1 = LinearLayout(this)
        val rang2 = LinearLayout(this)
        cases.forEachIndexed { i, cb -> (if (i < 4) rang1 else rang2).addView(cb) }
        boite.addView(rang1)
        boite.addView(rang2)
        val defil = ScrollView(this)
        defil.addView(boite)
        var choix = 0
        AlertDialog.Builder(this)
            .setTitle("Quel appareil ?")
            .setSingleChoiceItems(pilotables.map { it.nom }.toTypedArray(), 0) { _, w -> choix = w }
            .setPositiveButton("Suivant") { _, _ ->
                val cible = pilotables[choix]
                val allumerLib = if (cible.domaine == "cover") "Ouvrir" else if (cible.domaine == "lock") "Déverrouiller" else "Allumer"
                val eteindreLib = if (cible.domaine == "cover") "Fermer" else if (cible.domaine == "lock") "Verrouiller" else "Éteindre"
                AlertDialog.Builder(this)
                    .setTitle("Quand ? (${cible.nom})")
                    .setView(defil)
                    .setPositiveButton(allumerLib) { _, _ -> enregistrerPlanning(cible, heure, cases, jours, true, allumerLib) }
                    .setNeutralButton(eteindreLib) { _, _ -> enregistrerPlanning(cible, heure, cases, jours, false, eteindreLib) }
                    .setNegativeButton("Annuler", null)
                    .afficher()
            }
            .setNegativeButton("Annuler", null)
            .afficher()
    }

    private fun enregistrerPlanning(cible: Appareil, h: TimePicker, cases: List<CheckBox>, jours: List<Pair<String, String>>, allumer: Boolean, verbe: String) {
        val hh = "%02d:%02d".format(h.hour, h.minute)
        val choisis = jours.filterIndexed { i, _ -> cases[i].isChecked }.map { it.first }
        if (choisis.isEmpty()) { message("Choisis au moins un jour."); return }
        val nom = "$verbe ${cible.nom} à $hh" + if (choisis.size < 7) " (" + jours.filterIndexed { i, _ -> cases[i].isChecked }.joinToString(" ") { it.second } + ")" else " (tous les jours)"
        enFond({ moteur.creerPlanning(nom, hh, choisis, cible, allumer) }) { ok ->
            message(if (ok) "Planning enregistré : $nom" else "Le planning n'a pas pu être enregistré.")
            rafraichir()
        }
    }

    // ---------- ajouter un appareil ----------

    private fun ajouter() {
        val c = page("Ajouter un appareil")
        texte(c, "Appareils Smart Life", 18f, cAccent)
        if (smartLife.pret) {
            texte(c, "Ton compte Smart Life est relié. Pour un nouvel appareil : installe-le dans l'appli Smart Life, il apparaîtra tout seul ici dans la bonne rubrique.", 15f, cTexte)
            bouton(c, "Ouvrir Smart Life pour ajouter un appareil") { ouvrirAppli("com.tuya.smartlife", "Smart Life") }
            bouton(c, "Revoir la liaison Smart Life") { ouvrir("Relier Smart Life", { relierSmartLife() }) }
        } else {
            texte(c, "Relie une seule fois ton compte Smart Life : tous ses appareils arrivent dans Ma Maison.", 15f, cTexte)
            bouton(c, "Relier Smart Life") { ouvrir("Relier Smart Life", { relierSmartLife() }) }
        }
        texte(c, "Appareils Google Home", 18f, cAccent)
        texte(c, "Les appareils Smart Life que tu vois dans Google Home arrivent ici par la liaison Smart Life. Pour les autres appareils Google (enceintes, télé), utilise la tuile Google Home de l'accueil.")
        bouton(c, "Ouvrir Google Home") { ouvrirAppli("com.google.android.apps.chromecast.app", "Google Home") }
        texte(c, "Plus tard", 18f, cAccent)
        texte(c, "Quand le boîtier de la maison sera installé, il ajoutera des milliers d'autres marques, sans Internet.")
    }

    /** Assistant pas à pas pour relier le compte Smart Life (une seule fois). */
    private fun relierSmartLife() {
        val c = page("Relier Smart Life", "À faire une seule fois, sur le site gratuit de Tuya (le fabricant derrière Smart Life).")
        val etapes = listOf(
            "1. Crée un compte gratuit sur le site de Tuya pour les particuliers (bouton ci-dessous). Ce n'est pas le même que ton compte Smart Life.",
            "2. Va dans « Cloud », puis « Créer un projet de développement ». Choisis « Maison intelligente » et le centre de données « Europe centrale ».",
            "3. Dans le projet, onglet « Appareils », puis « Lier le compte de l'appli » : un code apparaît. Scanne-le avec l'appli Smart Life (bouton de scan en haut à droite de l'accueil) et confirme.",
            "4. Dans l'onglet « Aperçu » du projet, copie l'identifiant d'accès et le secret d'accès, puis colle-les ici."
        )
        for (e in etapes) texte(c, e, 15f, cTexte)
        bouton(c, "Ouvrir le site de Tuya") {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://iot.tuya.com"))) } catch (e: Exception) { message("Aucun navigateur trouvé.") }
        }
        texte(c, "Identifiant d'accès", 15f, cAccent)
        val champId = EditText(this)
        champId.setText(smartLife.identifiant)
        champId.setTextColor(cTexte)
        champId.isSingleLine = true
        c.addView(champId)
        texte(c, "Secret d'accès", 15f, cAccent)
        val champSecret = EditText(this)
        champSecret.setText(smartLife.secret)
        champSecret.setTextColor(cTexte)
        champSecret.isSingleLine = true
        champSecret.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        c.addView(champSecret)
        texte(c, "Région du projet", 15f, cAccent)
        val regions = SmartLife.REGIONS.keys.toList()
        var choix = SmartLife.REGIONS.values.indexOf(smartLife.hote).coerceAtLeast(0)
        val boutonRegion = bouton(c, "Région : " + regions[choix]) { }
        boutonRegion.setOnClickListener {
            AlertDialog.Builder(this).setTitle("Région du projet")
                .setSingleChoiceItems(regions.toTypedArray(), choix) { d, w -> choix = w; boutonRegion.text = "Région : " + regions[w]; d.dismiss() }
                .afficher()
        }
        val resultat = texte(c, "", 16f, cTexte)
        bouton(c, "Relier et tester") {
            smartLife.identifiant = champId.text.toString()
            smartLife.secret = champSecret.text.toString()
            smartLife.hote = SmartLife.REGIONS.getValue(regions[choix])
            if (!smartLife.pret) { resultat.text = "Remplis l'identifiant et le secret."; return@bouton }
            resultat.text = "Test en cours…"
            enFond({ smartLife.appareils() }) { l ->
                if (l == null) {
                    resultat.text = "Ça ne marche pas encore : " + smartLife.erreur
                    resultat.setTextColor(cAccent)
                } else {
                    appareilsCache = null
                    resultat.text = "C'est relié : ${l.size} appareil(s) trouvé(s)." + (if (l.isEmpty()) " As-tu bien scanné le code avec Smart Life (étape 3) ?" else "")
                    resultat.setTextColor(cVert)
                }
            }
        }
        if (smartLife.pret) bouton(c, "Délier Smart Life de cet appareil") {
            smartLife.identifiant = ""
            smartLife.secret = ""
            appareilsCache = null
            message("Smart Life n'est plus relié sur cet appareil.")
            rafraichir()
        }
    }

    // ---------- Dyson (ventilateur, aspirateur) ----------

    private fun champ(c: LinearLayout, titre: String, valeur: String, type: Int): EditText {
        texte(c, titre, 15f, cAccent)
        val e = EditText(this)
        e.setText(valeur)
        e.setTextColor(cTexte)
        e.setHintTextColor(cGris)
        e.isSingleLine = true
        e.inputType = type
        c.addView(e)
        return e
    }

    private fun ouvrirMyDyson() {
        packageManager.getLaunchIntentForPackage("com.dyson.mobile.android")?.let { startActivity(it); return }
        try {
            val lanceur = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            for (r in packageManager.queryIntentActivities(lanceur, 0)) {
                val p = r.activityInfo?.packageName ?: continue
                if (p == packageName) continue
                if (r.loadLabel(packageManager).toString().lowercase().contains("dyson")) {
                    packageManager.getLaunchIntentForPackage(p)?.let { startActivity(it); return }
                }
            }
        } catch (e: Exception) { }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=MyDyson")))
        } catch (e: Exception) {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=MyDyson"))) } catch (x: Exception) { message("L'appli MyDyson n'est pas installée sur cet appareil.") }
        }
    }

    private fun dysonAccueil() {
        val c = page("Dyson", "Ventilateur et aspirateur, par le Wi-Fi de la maison")
        val tele = Tv.isTv(this)
        if (!dyson.relie) {
            texte(c, "Relie une seule fois ton compte MyDyson : tes appareils arrivent ici tout seuls, sans nouvel appairage.", 16f, cTexte)
            if (tele) bouton(c, "Recevoir du téléphone (rien à taper)") { ouvrir("Recevoir Dyson", { recevoirDyson() }) }
            bouton(c, "Relier mon compte Dyson") { ouvrir("Relier Dyson", { relierDyson() }) }
            if (!tele) bouton(c, "Recevoir d'un autre téléphone") { ouvrir("Recevoir Dyson", { recevoirDyson() }) }
            bouton(c, "Autre façon : l'étiquette de l'appareil") { ouvrir("Étiquette Dyson", { dysonEtiquette() }) }
            bouton(c, "Ouvrir l'appli MyDyson") { ouvrirMyDyson() }
            return
        }
        val tuiles = dyson.machines.map { m ->
            val info = when {
                !m.pilotable -> "Se pilote dans l'appli MyDyson"
                m.robot -> "Aspirateur robot"
                else -> "Ventilateur, purificateur"
            }
            tuile(m.nom, info) { if (m.pilotable) ouvrir("Dyson " + m.serie, { dysonMachine(m.serie) }) else ouvrirMyDyson() }
        }
        grille(c, tuiles)
        texte(c, "Le pilotage direct marche sur le Wi-Fi de la maison. Ailleurs, utilise l'appli MyDyson.")
        bouton(c, "Ouvrir l'appli MyDyson") { ouvrirMyDyson() }
        if (!tele) {
            val etat = TextView(this)
            bouton(c, "Envoyer à la télé (ou à une tablette)") {
                etat.visibility = View.VISIBLE
                etat.text = "Recherche de la télé qui attend…"
                enFond({ dyson.envoyerALaTele() }) { ok ->
                    etat.text = if (ok) "C'est envoyé : la télé a tes appareils Dyson." else dyson.erreur
                    etat.setTextColor(if (ok) cVert else cAccent)
                }
            }
            etat.visibility = View.GONE
            etat.setTextColor(cGris)
            etat.textSize = taille(15f)
            etat.setPadding(dp(6), dp(6), dp(6), dp(6))
            c.addView(etat)
        }
        bouton(c, "Recevoir du téléphone") { ouvrir("Recevoir Dyson", { recevoirDyson() }) }
        bouton(c, "Relier à nouveau (nouvel appareil Dyson)") { ouvrir("Relier Dyson", { relierDyson() }) }
        bouton(c, "Délier Dyson de cet appareil") {
            AlertDialog.Builder(this)
                .setTitle("Délier Dyson ?")
                .setMessage("Tes appareils Dyson ne seront plus pilotés depuis Ma Maison sur cet appareil. Ils restent dans l'appli MyDyson.")
                .setPositiveButton("Délier") { _, _ -> dyson.delier(); rafraichir() }
                .setNegativeButton("Annuler", null)
                .afficher()
        }
    }

    private fun relierDyson() {
        val c = page("Relier Dyson", "Une seule fois. Tes appareils restent appairés dans MyDyson.")
        if (dyson.relie) texte(c, "Déjà relié : " + dyson.machines.joinToString(", ") { it.nom } + ". Pas besoin de recommencer, sauf pour ajouter un nouvel appareil Dyson.", 15f, cVert)
        texte(c, "1. Écris l'e-mail de ton compte MyDyson, puis touche « Recevoir le code ».", 15f, cTexte)
        val champMail = champ(c, "E-mail du compte MyDyson", dyson.email, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        var demande: String? = null
        val etape1 = texte(c, "", 15f, cTexte)
        bouton(c, "Recevoir le code par e-mail") {
            etape1.text = "Demande en cours…"
            etape1.setTextColor(cGris)
            val mail = champMail.text.toString()
            enFond({ dyson.demanderCode(mail) }) { id ->
                demande = id
                etape1.text = if (id != null) "Code envoyé : regarde tes e-mails (et les indésirables)." else dyson.erreur
                etape1.setTextColor(if (id != null) cVert else cAccent)
            }
        }
        texte(c, "2. Recopie le code reçu et ton mot de passe Dyson, puis touche « Relier ».", 15f, cTexte)
        val champCode = champ(c, "Code reçu par e-mail", "", InputType.TYPE_CLASS_NUMBER)
        val champMdp = champ(c, "Mot de passe Dyson", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val resultat = texte(c, "", 16f, cTexte)
        bouton(c, "Relier") {
            val d = demande
            if (d == null) { resultat.text = "Touche d'abord « Recevoir le code par e-mail » : chaque liaison demande un nouveau code."; resultat.setTextColor(cAccent); return@bouton }
            val code = champCode.text.toString()
            val mdp = champMdp.text.toString()
            if (code.isBlank() || mdp.isBlank()) { resultat.text = "Remplis le code et le mot de passe."; resultat.setTextColor(cAccent); return@bouton }
            resultat.text = "Liaison en cours…"
            resultat.setTextColor(cGris)
            enFond({ dyson.valider(mdp, d, code) }) { ok ->
                champMdp.setText("")
                if (!ok) {
                    if (dyson.codeUse) { demande = null; champCode.setText(""); etape1.text = "" }
                    resultat.text = dyson.erreur; resultat.setTextColor(cAccent); return@enFond
                }
                demande = null
                champCode.setText("")
                etape1.text = ""
                val l = dyson.machines
                resultat.text = if (l.isEmpty()) dyson.erreur else "C'est relié : " + l.joinToString(", ") { it.nom } + "."
                resultat.setTextColor(if (l.isEmpty()) cAccent else cVert)
                if (l.isNotEmpty()) bouton(c, "Voir mes appareils Dyson") { onBackPressed() }
            }
        }
        texte(c, "Ton mot de passe n'est pas gardé : seules les clés de tes appareils restent sur cet appareil.")
        texte(c, "Tu te connectes à MyDyson avec Google ou Apple, sans mot de passe ? Utilise plutôt l'étiquette de l'appareil.")
        bouton(c, "Utiliser l'étiquette de l'appareil") { ouvrir("Étiquette Dyson", { dysonEtiquette() }) }
    }

    private fun dysonEtiquette() {
        val c = page("Étiquette de l'appareil", "Sans compte : avec l'étiquette Wi-Fi collée sur l'appareil")
        texte(c, "Sur l'appareil (souvent dessous ou derrière le filtre) et dans son manuel, une étiquette donne le nom du Wi-Fi de l'appareil (il commence par DYSON- ou 360EYE-) et son mot de passe.", 15f, cTexte)
        val ssid = champ(c, "Nom du Wi-Fi de l'appareil", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        val mdp = champ(c, "Mot de passe Wi-Fi de l'appareil", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        val resultat = texte(c, "", 16f, cTexte)
        bouton(c, "Ajouter l'appareil") {
            if (dyson.ajouterParEtiquette(ssid.text.toString(), mdp.text.toString())) {
                message("Appareil Dyson ajouté.")
                onBackPressed()
            } else {
                resultat.text = dyson.erreur
                resultat.setTextColor(cAccent)
            }
        }
    }

    private fun recevoirDyson() {
        val c = page("Recevoir du téléphone", "Tes appareils Dyson arrivent ici sans rien taper")
        texte(c, "Sur ton téléphone (sur le Wi-Fi de la maison) : ouvre Ma Maison, puis Dyson, puis « Envoyer à la télé ». Cet écran attend 3 minutes.", 16f, cTexte)
        val att = attente(c, "En attente du téléphone…")
        enFond({ dyson.recevoir() }) { n ->
            c.removeView(att)
            if (n > 0) {
                message("Reçu : $n appareil(s) Dyson.")
                onBackPressed()
            } else {
                texte(c, dyson.erreur, 16f, cAccent)
                bouton(c, "Attendre encore") { rafraichir() }
            }
        }
    }

    private fun nombre(t: String): Double? = t.trim().toDoubleOrNull()

    private fun etatRobot(e: DysonEtat): String {
        val s = e.p("state").ifEmpty { e.p("newstate") }
        return when {
            s.startsWith("FAULT") -> "Problème signalé : regarde l'appli MyDyson"
            s in setOf("FULL_CLEAN_RUNNING", "FULL_CLEAN_TRAVERSING", "FULL_CLEAN_DISCOVERING", "FULL_CLEAN_INITIATED", "MAPPING_RUNNING", "MAPPING_INITIATED") -> "Ménage en cours"
            s.endsWith("PAUSED") -> "En pause"
            s.endsWith("NEEDS_CHARGE") -> "Batterie faible : il retourne à la base"
            s.endsWith("CHARGING") -> "En charge sur la base"
            s in setOf("INACTIVE_CHARGED", "FULL_CLEAN_FINISHED", "MAPPING_FINISHED") -> "Sur la base, prêt"
            s.endsWith("ABORTED") || s.endsWith("ABANDONED") -> "Ménage arrêté"
            s == "MACHINE_OFF" -> "Éteint"
            s.isEmpty() -> "État inconnu"
            else -> s
        }
    }

    private fun dysonMachine(serie: String) {
        val m0 = dyson.machines.firstOrNull { it.serie == serie } ?: run { onBackPressed(); return }
        val c = page(m0.nom, if (m0.robot) "Aspirateur robot Dyson" else "Ventilateur Dyson")
        val att = attente(c, "Lecture de l'appareil…")
        enFond({ dyson.etat(m0) }) { e ->
            c.removeView(att)
            fun m() = dyson.machines.firstOrNull { it.serie == serie } ?: m0
            fun agir(fait: String, action: () -> Boolean) {
                message("Envoi…")
                enFond({ action() }) { ok ->
                    message(if (ok) fait else dyson.erreur)
                    if (ok) ui.postDelayed({ if (!isFinishing && ecranActuel == "Dyson $serie") rafraichir() }, 1500)
                }
            }
            if (e == null) {
                texte(c, dyson.erreur, 16f, cAccent)
                bouton(c, "Réessayer") { rafraichir() }
                bouton(c, "Ouvrir l'appli MyDyson") { ouvrirMyDyson() }
                return@enFond
            }
            if (m().robot) {
                texte(c, etatRobot(e), 20f, cTexte)
                val batterie = e.p("batteryChargeLevel")
                if (batterie.isNotEmpty()) texte(c, "Batterie : $batterie %", 16f, cTexte)
                bouton(c, "Lancer le ménage") { agir("Ménage lancé.") { dyson.robot(m(), "START") } }
                bouton(c, "Pause") { agir("En pause.") { dyson.robot(m(), "PAUSE") } }
                bouton(c, "Reprendre") { agir("Ménage repris.") { dyson.robot(m(), "RESUME") } }
                bouton(c, "Arrêter et retourner à la base") { agir("Retour à la base.") { dyson.robot(m(), "ABORT") } }
            } else {
                val allume = dyson.allume(m(), e)
                val vit = e.p("fnsp")
                val auto = if (m().ancienModele) e.p("fmod") == "AUTO" else e.p("auto") == "ON"
                val osc = e.p("oson") in setOf("ON", "OION")
                val nuit = e.p("nmod") == "ON"
                val lignes = ArrayList<String>()
                lignes.add(if (allume) "Allumé" else "Éteint")
                if (allume) lignes.add(if (auto || vit == "AUTO") "Vitesse : automatique" else "Vitesse : " + (vit.toIntOrNull()?.toString() ?: vit) + " sur 10")
                nombre(e.e("tact"))?.let { lignes.add(String.format(Locale.FRANCE, "Température : %.1f °C", it / 10 - 273.15)) }
                nombre(e.e("hact"))?.let { lignes.add("Humidité : ${it.toInt()} %") }
                (nombre(e.e("pm25")) ?: nombre(e.e("p25r")))?.let { lignes.add("Particules fines : ${it.toInt()} µg/m³") }
                if (nombre(e.e("pm25")) == null && nombre(e.e("p25r")) == null) nombre(e.e("pact"))?.let { lignes.add("Particules : ${it.toInt()} (indice)") }
                texte(c, lignes.joinToString("\n"), 18f, cTexte)
                bouton(c, if (allume) "Éteindre" else "Allumer") { agir(if (allume) "Éteint." else "Allumé.") { dyson.allumer(m(), !allume) } }
                val v = vit.toIntOrNull() ?: 5
                bouton(c, "Vitesse moins forte") { agir("Vitesse ${(v - 1).coerceAtLeast(1)}.") { dyson.vitesse(m(), v - 1) } }
                bouton(c, "Vitesse plus forte") { agir("Vitesse ${(v + 1).coerceAtMost(10)}.") { dyson.vitesse(m(), v + 1) } }
                bouton(c, if (auto) "Mode automatique : oui (toucher pour arrêter)" else "Mode automatique : non (toucher pour l'activer)") { agir("C'est fait.") { dyson.auto(m(), !auto) } }
                bouton(c, if (osc) "Oscillation : oui (toucher pour arrêter)" else "Oscillation : non (toucher pour l'activer)") { agir("C'est fait.") { dyson.oscillation(m(), e, !osc) } }
                bouton(c, if (nuit) "Mode nuit : oui (toucher pour arrêter)" else "Mode nuit : non (toucher pour l'activer)") { agir("C'est fait.") { dyson.nuit(m(), !nuit) } }
            }
            bouton(c, "Actualiser") { rafraichir() }
            bouton(c, "Ouvrir l'appli MyDyson") { ouvrirMyDyson() }
        }
    }

    // ---------- tablette de salon ----------

    private fun heureActuelle(): Int {
        val essai = prefs.getInt("salon_heure_essai", -1)
        return if (essai >= 0) essai else Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    }

    private fun heureDans(debut: Int, fin: Int): Boolean {
        val h = heureActuelle()
        return if (debut == fin) false else if (debut < fin) h in debut until fin else (h >= debut || h < fin)
    }

    private fun enCharge(): Boolean {
        val i = try { registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (e: Throwable) { null } ?: return true
        if (!i.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)) return true
        return i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    private fun creerRobotEtVeille() {
        val r = RobotVert(this)
        val t = if (modeTablette) 92 else 76
        val lp = FrameLayout.LayoutParams(dp(t), dp(t + t / 5))
        lp.gravity = Gravity.BOTTOM or Gravity.END
        lp.setMargins(0, 0, dp(14), dp(14))
        r.setOnClickListener { versModeAndroid() }
        r.visibility = View.GONE
        hote.addView(r, lp)
        robot = r
        veille = Veille(this, hote, passerelle, { infoMeteo() }, { dernierToucher = System.currentTimeMillis() })
    }

    private fun majRobot(permis: Boolean) {
        robot?.let {
            it.visibility = if (salon && permis) View.VISIBLE else View.GONE
        }
    }

    /** Un toucher sur le robot : le mode Android est mémorisé et l'autre écran d'accueil s'ouvre. */
    private fun versModeAndroid() {
        Log.i("MaisonSalon", "robot touché ; autre accueil : " + Salon.autreAccueil(this))
        Salon.poserModeAndroid(this, true)
        if (!Salon.lancerAccueilAndroid(this)) {
            Salon.poserModeAndroid(this, false)
            message("Aucun autre écran d'accueil n'est installé sur cet appareil.")
        }
    }

    private fun infoMeteo(): String {
        Meteo.retenue(this)?.let { return it.libelle + " " + it.temperature + " °C · " + it.vent }
        val l = appareilsCache ?: return ""
        val meteo = l.firstOrNull { it.domaine == "weather" }
        if (meteo != null) return meteo.nom + " : " + meteo.etat + (if (meteo.unite.isNotEmpty()) " " + meteo.unite else "")
        val temp = l.firstOrNull { it.genre == "temperature" && it.etat.toDoubleOrNull() != null }
        return if (temp != null) "Température : " + temp.etat + " " + temp.unite else ""
    }

    private val tictacSalon = object : Runnable {
        override fun run() {
            salonTic()
            ui.postDelayed(this, 8000)
        }
    }

    /** Fenêtre : plein écran, écran allumé en charge, sens bloqué, robot. */
    @Suppress("DEPRECATION")
    private fun salonAppliquer() {
        if (!::hote.isInitialized) return
        if (salon) {
            requestedOrientation = if (prefs.getString("salon_orientation", "paysage") == "portrait")
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            if (prefs.getBoolean("salon_immersif", true)) window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            else { window.decorView.systemUiVisibility = 0; appliquerBarres() }
        } else {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            window.decorView.systemUiVisibility = 0
            appliquerBarres()
        }
        majRobot(contenuActuel?.tag != "sansRobot")
        majEcranAllume()
    }

    private fun majEcranAllume() {
        val garder = if (salon) (!prefs.getBoolean("salon_charge", true) || enCharge())
                     else prefs.getBoolean("allume", false) && modeTablette
        if (garder) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun delaiVeilleMs(): Long {
        val s = prefs.getInt("salon_veille_s", 0)
        return if (s > 0) s * 1000L else prefs.getInt("salon_veille_min", 2) * 60_000L
    }

    /** Toutes les 8 secondes : luminosité de nuit, écran noir la nuit, veille après un moment sans toucher. */
    private fun salonTic() {
        val v = veille ?: return
        if (!salon) { if (v.visible) v.cacher(); return }
        majEcranAllume()
        val eteint = prefs.getBoolean("salon_eteint", true) && heureDans(prefs.getInt("salon_eteint_debut", 0), prefs.getInt("salon_eteint_fin", 7))
        val nuit = heureDans(prefs.getInt("salon_nuit_debut", 21), prefs.getInt("salon_eteint_fin", 7))
        val lp = window.attributes
        val cible = if (eteint && v.visible) 0f else if (nuit) 0.12f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        if (lp.screenBrightness != cible) { lp.screenBrightness = cible; window.attributes = lp }
        val inactif = System.currentTimeMillis() - dernierToucher > delaiVeilleMs()
        if (v.visible) v.changerNoir(eteint)
        else if (inactif) v.montrer(eteint)
    }

    private fun changerSalon(oui: Boolean) {
        prefs.edit().putBoolean("salon", oui).apply()
        Salon.proposerCommeAccueil(this, oui)
        if (!oui) {
            Salon.poserModeAndroid(this, false)
            veille?.cacher()
            val lp = window.attributes
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
        }
        dernierToucher = System.currentTimeMillis()
        salonAppliquer()
    }

    private fun choisirHeure(titre: String, cle: String, defaut: Int) {
        val l = (0..23).map { "$it h" }.toTypedArray()
        AlertDialog.Builder(this).setTitle(titre)
            .setItems(l) { _, i -> prefs.edit().putInt(cle, i).apply(); rafraichir() }
            .setNegativeButton("Annuler", null).afficher()
    }

    private fun choisirAccueil() {
        try {
            startActivity(Intent(android.provider.Settings.ACTION_HOME_SETTINGS))
        } catch (e: Throwable) {
            try { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) }
            catch (e2: Throwable) { message("Ouvre les réglages d'Android > Applications > roue dentée > Application d'accueil, puis choisis Ma Maison.") }
        }
    }

    private fun ecranSalon() {
        val c = page("Tablette de salon", "Ma Maison devient l'écran d'accueil de la tablette : grosses tuiles, plein écran, horloge et photos quand on n'y touche pas.")
        val actif = salon
        bouton(c, if (actif) "Tablette de salon : activée (toucher pour désactiver)" else "Tablette de salon : désactivée (toucher pour activer)") {
            changerSalon(!actif)
            rafraichir()
        }
        if (!actif) {
            texte(c, "Une fois activée, Ma Maison peut remplacer l'accueil d'Android. Le petit robot vert, toujours visible dans un coin, ramène à l'accueil d'Android en un toucher.", 14f)
            return
        }
        val defaut = Salon.estAccueilParDefaut(this)
        texte(c, if (defaut) "Ma Maison est l'écran d'accueil de cette tablette." else "Ma Maison n'est pas encore l'écran d'accueil : touche le bouton ci-dessous, choisis « Ma Maison » puis « Toujours ».", 15f, if (defaut) cVert else cTexte)
        bouton(c, "Choisir Ma Maison comme écran d'accueil") { choisirAccueil() }
        if (Salon.modeAndroid(this)) texte(c, "Mode Android mémorisé : l'accueil d'Android s'ouvre quand on appuie sur Accueil. Ouvre l'icône Ma Maison pour revenir.", 13f)

        texte(c, "Affichage", 18f, cAccent)
        val paysage = prefs.getString("salon_orientation", "paysage") != "portrait"
        bouton(c, if (paysage) "Sens de l'écran : paysage bloqué (toucher pour portrait)" else "Sens de l'écran : portrait bloqué (toucher pour paysage)") {
            prefs.edit().putString("salon_orientation", if (paysage) "portrait" else "paysage").apply(); salonAppliquer(); rafraichir()
        }
        val imm = prefs.getBoolean("salon_immersif", true)
        bouton(c, if (imm) "Plein écran sans barres : oui" else "Plein écran sans barres : non") {
            prefs.edit().putBoolean("salon_immersif", !imm).apply(); salonAppliquer(); rafraichir()
        }
        val charge = prefs.getBoolean("salon_charge", true)
        bouton(c, if (charge) "Écran toujours allumé quand la tablette charge : oui" else "Écran toujours allumé quand la tablette charge : non") {
            prefs.edit().putBoolean("salon_charge", !charge).apply(); majEcranAllume(); rafraichir()
        }

        texte(c, "Veille et nuit", 18f, cAccent)
        bouton(c, "Veille après " + prefs.getInt("salon_veille_min", 2) + " min sans toucher") {
            val v = intArrayOf(1, 2, 5, 10, 15, 30)
            AlertDialog.Builder(this).setTitle("Veille après combien de temps ?")
                .setItems(v.map { "$it min" }.toTypedArray()) { _, i -> prefs.edit().putInt("salon_veille_min", v[i]).remove("salon_veille_s").apply(); rafraichir() }
                .setNegativeButton("Annuler", null).afficher()
        }
        bouton(c, "Voir la veille maintenant") { dernierToucher = System.currentTimeMillis(); veille?.montrer(false) }
        val eteint = prefs.getBoolean("salon_eteint", true)
        bouton(c, if (eteint) "Écran éteint la nuit : oui" else "Écran éteint la nuit : non") {
            prefs.edit().putBoolean("salon_eteint", !eteint).apply(); rafraichir()
        }
        bouton(c, "Écran éteint de " + prefs.getInt("salon_eteint_debut", 0) + " h à " + prefs.getInt("salon_eteint_fin", 7) + " h") {
            choisirHeure("L'écran s'éteint à partir de…", "salon_eteint_debut", 0)
        }
        bouton(c, "Écran rallumé à " + prefs.getInt("salon_eteint_fin", 7) + " h") { choisirHeure("L'écran se rallume à…", "salon_eteint_fin", 7) }
        bouton(c, "Luminosité baissée à partir de " + prefs.getInt("salon_nuit_debut", 21) + " h") { choisirHeure("La luminosité baisse à partir de…", "salon_nuit_debut", 21) }
        texte(c, "La nuit, l'écran devient noir à la luminosité minimale (Android ne permet pas à une appli de l'éteindre vraiment). Un toucher le rallume.", 12f)
    }

    // ---------- applis installées, en grosses icônes ----------

    private fun ecranApplis() {
        val c = page("Applis", "Les applis installées sur cet appareil")
        attente(c, "Lecture des applis…")
        enFond({
            val pm = packageManager
            val l = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .filter { it.activityInfo.packageName != packageName }
            val priorite = listOf("com.android.chrome", "org.telegram.messenger", "fr.hadesdray.youpub", "fr.hadesdray.youpub.tv")
            l.map { Triple(it.activityInfo.packageName, it.loadLabel(pm).toString(), try { it.loadIcon(pm) } catch (e: Throwable) { null }) }
                .distinctBy { it.first }
                .sortedWith(compareBy({ priorite.indexOf(it.first).let { i -> if (i < 0) 99 else i } }, { it.second.lowercase() }))
        }) { apps ->
            c.removeAllViews()
            if (apps.isEmpty()) texte(c, "Aucune appli trouvée.", 16f, cTexte)
            val vues = apps.map { (paquet, nom, icone) ->
                val t = LinearLayout(this)
                t.orientation = LinearLayout.VERTICAL
                t.gravity = Gravity.CENTER_HORIZONTAL
                t.background = rond(cCarte, dp(18))
                t.setPadding(dp(8), dp(14), dp(8), dp(12))
                val im = ImageView(this)
                im.setImageDrawable(icone)
                t.addView(im, LinearLayout.LayoutParams(grosse(64), grosse(64)))
                val a = TextView(this)
                a.text = nom
                a.setTextColor(cTexte)
                a.textSize = taille(13f)
                a.gravity = Gravity.CENTER
                a.maxLines = 2
                a.ellipsize = android.text.TextUtils.TruncateAt.END
                a.setPadding(0, dp(8), 0, 0)
                t.addView(a, LinearLayout.LayoutParams(-1, -2))
                t.isClickable = true
                t.contentDescription = nom
                t.setOnClickListener {
                    val i = packageManager.getLaunchIntentForPackage(paquet)
                    if (i != null) try { startActivity(i) } catch (e: Throwable) { message("$nom ne peut pas s'ouvrir.") } else message("$nom ne peut pas s'ouvrir.")
                }
                effetAppui(t)
                t as View
            }
            val large = resources.configuration.screenWidthDp
            rangees(c, vues, if (large >= 900) 6 else if (large >= 600) 5 else 3)
        }
    }

    // ---------- toutes les vidéos de tous les supports ----------

    private var cacheVideos: ToutesVideos.Resultat? = null
    private var collecteEnCours = false
    private var progresCollecte = ""
    private var surCollecte: ((ToutesVideos.Resultat?) -> Unit)? = null
    private var triVideos = 0
    private var rechercheVideos = ""
    private var supportChoisi = ""
    private var filtreCategorie = ""
    private var filtreAge = ""
    private val collecteur by lazy { ToutesVideos(this, passerelle, partages) }

    private fun texteTriVideos() = "Tri : " + listOf("Nom A à Z", "Nom Z à A", "Par support", "Plus lourdes d'abord")[triVideos] + " (toucher pour changer)"

    private fun triees(l: List<VideoTrouvee>): List<VideoTrouvee> = when (triVideos) {
        1 -> l.sortedByDescending { norm(it.nom) }
        2 -> l.sortedWith(compareBy<VideoTrouvee>({ norm(it.support) }, { norm(it.nom) }))
        3 -> l.sortedByDescending { it.taille }
        else -> l.sortedBy { norm(it.nom) }
    }

    private fun lancerCollecte() {
        if (collecteEnCours) return
        collecteEnCours = true
        progresCollecte = "Recherche des vidéos…"
        val appareils = (dernierScan ?: reseau.connus()).filter { it.genre != "camera" }
        thread {
            val r = try {
                collecteur.collecter(appareils, reseau.monIp(), { a -> a.present || reseau.repond(a) },
                    { t -> progresCollecte = t; ui.post { surCollecte?.invoke(null) } }, { isFinishing })
            } catch (e: Throwable) { null }
            ui.post {
                collecteEnCours = false
                if (r != null) cacheVideos = r
                if (!isFinishing) surCollecte?.invoke(r)
            }
        }
    }

    private fun toutesVideos() {
        val c = page("Toutes les vidéos", defilant = false)
        val etat = texte(c, "", 13f)
        var tous: List<VideoTrouvee> = cacheVideos?.videos ?: emptyList()
        var affiches: List<VideoTrouvee> = emptyList()
        var supports: List<SupportVu> = cacheVideos?.supports ?: emptyList()
        val liste = ListView(this)
        val adaptateur = object : BaseAdapter() {
            override fun getCount() = affiches.size
            override fun getItem(i: Int): Any = i
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, ancienne: View?, parent: ViewGroup?): View {
                val v = affiches[i]
                val ext = LinearLayout(this@MainActivity)
                ext.orientation = LinearLayout.VERTICAL
                ext.setPadding(dp(4), dp(4), dp(4), dp(4))
                ext.layoutParams = AbsListView.LayoutParams(-1, -2)
                val carte = LinearLayout(this@MainActivity)
                carte.orientation = LinearLayout.VERTICAL
                carte.background = rond(cCarte, dp(12))
                carte.setPadding(dp(14), dp(12), dp(14), dp(12))
                val a = TextView(this@MainActivity)
                a.text = v.nom
                a.setTextColor(cTexte)
                a.textSize = taille(16f)
                a.maxLines = 2
                a.ellipsize = android.text.TextUtils.TruncateAt.END
                carte.addView(a)
                val infos = ArrayList<String>()
                infos.add(v.support)
                if (v.dossier.isNotEmpty()) infos.add(v.dossier)
                if (v.taille >= 1024 * 1024) infos.add("${v.taille / (1024 * 1024)} Mo")
                val age = infosFilm(v.nom, v.parents.ifEmpty { v.dossier }, infos)
                val b = TextView(this@MainActivity)
                b.text = infos.joinToString("   ·   ")
                b.setTextColor(if (age != null) Color.parseColor(age.third) else cGris)
                b.textSize = taille(12f)
                carte.addView(b)
                ext.addView(carte, LinearLayout.LayoutParams(-1, -2))
                return ext
            }
        }
        fun filtrer() {
            val q = norm(rechercheVideos.trim())
            var l = tous
            if (supportChoisi.isNotEmpty()) l = l.filter { it.cle == supportChoisi }
            if (q.isNotEmpty()) l = l.filter { norm(it.nom).contains(q) || norm(it.support).contains(q) || norm(it.dossier).contains(q) }
            if (filtreCategorie.isNotEmpty()) l = l.filter { (Rangement.categorie(this@MainActivity, it.nom, it.parents.ifEmpty { it.dossier }) ?: "Autre") == filtreCategorie }
            if (filtreAge.isNotEmpty()) l = l.filter { (Rangement.codeAge(this@MainActivity, it.nom, it.parents.ifEmpty { it.dossier }) ?: "aucun") == filtreAge }
            affiches = triees(l)
            adaptateur.notifyDataSetChanged()
        }
        fun resume() {
            val branches = supports.count { it.connecte }
            val t = StringBuilder()
            if (collecteEnCours) t.append(progresCollecte).append("\n")
            t.append("${affiches.size} vidéo(s) affichée(s) sur ${tous.size} — ${supports.size} support(s), $branches connecté(s)")
            if (cacheVideos == null && !collecteEnCours) t.append("\nAucune vidéo trouvée pour l'instant.")
            etat.text = t.toString()
        }
        fun montrer(r: ToutesVideos.Resultat?) {
            if (r != null) { tous = r.videos; supports = r.supports }
            if (supportChoisi.isNotEmpty() && supports.none { it.cle == supportChoisi }) supportChoisi = ""
            filtrer()
            resume()
        }
        liste.divider = null
        liste.dividerHeight = 0
        liste.cacheColorHint = Color.TRANSPARENT
        liste.clipToPadding = false
        liste.setPadding(0, 0, 0, dp(24))
        liste.isFastScrollEnabled = true
        val choisi = GradientDrawable()
        choisi.cornerRadius = dp(12).toFloat()
        choisi.setColor(if (th.clair) Color.argb(30, 0, 0, 0) else Color.argb(40, 255, 255, 255))
        if (Tv.isTv(this)) choisi.setStroke(dp(3), if (th.clair) cTexte else Color.WHITE)
        liste.selector = choisi
        if (Tv.isTv(this)) {
            choisi.alpha = 0
            liste.setOnFocusChangeListener { _, dedans -> choisi.alpha = if (dedans) 255 else 0; liste.invalidate() }
        }
        liste.setDrawSelectorOnTop(true)
        liste.adapter = adaptateur
        liste.setOnItemClickListener { _, _, i, _ ->
            if (i in affiches.indices) lire(Array(affiches.size) { affiches[it].lien }, Array(affiches.size) { affiches[it].nom }, i, false)
        }
        liste.setOnItemLongClickListener { _, _, i, _ ->
            if (i in affiches.indices) {
                val v = affiches[i]
                val fin = { filtrer(); resume() }
                val choix = ArrayList<Pair<String, () -> Unit>>()
                choix.add("Âge conseillé du film" to { choisirAge(v.nom) { fin() } })
                choix.add("Catégorie du film" to { choisirCategorie(v.nom) { fin() } })
                if (v.dossier.isNotEmpty()) {
                    choix.add("Âge de tout le dossier « ${v.dossier} »" to { choisirAge(v.dossier) { fin() } })
                    choix.add("Catégorie de tout le dossier « ${v.dossier} »" to { choisirCategorie(v.dossier) { fin() } })
                }
                AlertDialog.Builder(this).setTitle(v.nom)
                    .setItems(choix.map { it.first }.toTypedArray()) { _, w -> choix[w].second() }
                    .setNegativeButton("Annuler", null).afficher()
            }
            true
        }

        val recherche = champ(c, "Chercher une vidéo (titre, support, dossier)", rechercheVideos, InputType.TYPE_CLASS_TEXT)
        recherche.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val t = s?.toString() ?: ""
                if (t != rechercheVideos) { rechercheVideos = t; filtrer(); resume() }
            }
        })
        val ligne = LinearLayout(this)
        ligne.orientation = LinearLayout.HORIZONTAL
        fun moitie(b: Button) {
            b.textSize = taille(13f)
            val lp = LinearLayout.LayoutParams(0, -2, 1f)
            lp.setMargins(dp(4), dp(4), dp(4), dp(4))
            b.layoutParams = lp
        }
        lateinit var bTri: Button
        lateinit var bSupport: Button
        fun texteSupport() = "Support : " + (supports.firstOrNull { it.cle == supportChoisi }?.nom ?: "Tous") + " (toucher pour changer)"
        bTri = bouton(ligne, texteTriVideos()) { triVideos = (triVideos + 1) % 4; bTri.text = texteTriVideos(); filtrer() }
        bSupport = bouton(ligne, texteSupport()) {
            val cles = listOf("") + supports.filter { it.nb > 0 }.map { it.cle }
            supportChoisi = cles[(cles.indexOf(supportChoisi).coerceAtLeast(0) + 1) % cles.size]
            bSupport.text = texteSupport()
            filtrer(); resume()
        }
        moitie(bTri); moitie(bSupport)
        c.addView(ligne, LinearLayout.LayoutParams(-1, -2))
        val ligne2 = LinearLayout(this)
        ligne2.orientation = LinearLayout.HORIZONTAL
        val bVoir = bouton(ligne2, "Voir les supports") { dialogueSupports(supports) { rafraichir() } }
        val bAct = bouton(ligne2, "Actualiser") { cacheVideos = null; rafraichir() }
        moitie(bVoir); moitie(bAct)
        c.addView(ligne2, LinearLayout.LayoutParams(-1, -2))
        puces(c, listOf("" to "Toutes catégories") + Rangement.CATEGORIES.map { it to it }, { filtreCategorie }) { filtreCategorie = it; filtrer(); resume() }
        puces(c, listOf("" to "Tous âges", "tous" to "Tous publics", "10" to "-10", "12" to "-12", "16" to "-16", "18" to "-18", "aucun" to "Âge non indiqué"), { filtreAge }) { filtreAge = it; filtrer(); resume() }
        c.addView(liste, LinearLayout.LayoutParams(-1, 0, 1f))

        montrer(cacheVideos)
        val ecran = ecranActuel
        val prof = pile.size
        surCollecte = { r -> if (courant(ecran, prof)) montrer(r) }
        val vieux = cacheVideos == null || System.currentTimeMillis() - (cacheVideos?.date ?: 0) > 600_000
        if (vieux) { if (!collecteEnCours) lancerCollecte() else resume() }
    }

    // ---------- état des vidéos : lesquelles s'ouvrent, lesquelles non ----------

    private var progresVerif = ""
    private var verifEnCoursUi = false
    private var surVerif: (() -> Unit)? = null
    private var etatVerifFrais: VerifVideos.Etat? = null

    private fun lancerVerif() {
        if (verifEnCoursUi || VerifVideos.enCours) return
        verifEnCoursUi = true
        progresVerif = "Recherche des vidéos…"
        thread {
            val r = try { VerifVideos.verifier(this, false, { t -> progresVerif = t; ui.post { surVerif?.invoke() } }, { isFinishing }) } catch (e: Throwable) { null }
            ui.post {
                verifEnCoursUi = false
                if (r != null) { etatVerifFrais = r; r.resultat?.let { cacheVideos = it } }
                Surveillance.assurer(this)   // la vérification de chaque jour démarre après la première
                if (!isFinishing) surVerif?.invoke()
            }
        }
    }

    private fun etatVideos() {
        val c = page("État des vidéos", "Chaque vidéo est essayée (les premiers octets sont lus) pour vérifier qu'elle s'ouvre. Les nouveaux films ajoutés sur les disques sont trouvés tout seuls.")
        val corps = LinearLayout(this)
        corps.orientation = LinearLayout.VERTICAL
        fun montrer() {
            corps.removeAllViews()
            val e = etatVerifFrais ?: VerifVideos.lire(this)
            val enCours = verifEnCoursUi || VerifVideos.enCours
            if (enCours) texte(corps, if (verifEnCoursUi) progresVerif else "Contrôle en cours…", 15f, cAccent)
            bouton(corps, if (enCours) "Vérification en cours…" else "Vérifier maintenant") { if (!enCours) { lancerVerif(); montrer() } }
            if (e == null) {
                texte(corps, "Aucune vérification pour l'instant. Touche « Vérifier maintenant » (le PC doit être allumé, sur le Wi-Fi de la maison).", 15f, cTexte)
            } else {
                val quand = java.text.SimpleDateFormat("EEEE d MMMM 'à' HH'h'mm", java.util.Locale.FRANCE).format(java.util.Date(e.date))
                texte(corps, "Dernière vérification : $quand", 13f)
                entete(corps, "${e.ok} vidéo(s) s'ouvrent bien", if (e.mauvaises.isEmpty() && e.supports.any { it.connecte }) 1 else if (e.mauvaises.isEmpty()) null else 0,
                    if (e.mauvaises.isEmpty()) "tout est bon" else "${e.mauvaises.size} inaccessible(s)")
                if (e.nonControlees > 0) texte(corps, "${e.nonControlees} vidéo(s) n'ont pas pu être contrôlées (temps écoulé) : refais une vérification.", 13f)
                if (!e.supports.any { it.connecte }) texte(corps, "Aucun disque ni serveur n'était connecté : allume le PC (même Wi-Fi) puis recommence.", 14f, cTexte)
                texte(corps, "Disques et serveurs", 18f, cAccent)
                for (s in e.supports) {
                    ligne(corps, s.nom, if (s.connecte) "Connecté — ${s.ok} vidéo(s) sur ${s.nb} s'ouvrent bien" + (if (s.note.isNotEmpty()) " (${s.note})" else "")
                        else "Non connecté" + (if (s.note.isNotEmpty()) " (${s.note})" else "") + " — ses vidéos ne sont pas comptées comme perdues") { }
                }
                if (e.mauvaises.isNotEmpty()) {
                    texte(corps, "Vidéos qui ne s'ouvrent pas", 18f, cAccent)
                    for (m in e.mauvaises.take(200)) ligne(corps, m.nom, m.support + (if (m.dossier.isNotEmpty()) "  ·  " + m.dossier else "")) { }
                    if (e.mauvaises.size > 200) texte(corps, "… et ${e.mauvaises.size - 200} autre(s).", 13f)
                }
            }
            texte(corps, "Contrôle automatique", 18f, cAccent)
            corps.addView(Habillage.ligneCase(this, th, "Vérifier chaque jour", "Une fois par jour, Ma Maison contrôle les vidéos en arrière-plan quand tu es chez toi, et te prévient seulement si des vidéos ne s'ouvrent plus.", VerifVideos.autoActive(this), { taille(it) }) { v ->
                VerifVideos.regler(this, v)
                if (v) demanderNotifications()
                Surveillance.assurer(this)
            })
        }
        c.addView(corps)
        montrer()
        val ecran = ecranActuel
        val prof = pile.size
        surVerif = { if (courant(ecran, prof)) montrer() }
    }

    /** Liste des supports avec leur état ; toucher un support pour le renommer. */
    private fun dialogueSupports(l: List<SupportVu>, ensuite: () -> Unit) {
        if (l.isEmpty()) { message("Aucun support trouvé pour l'instant. Allume le PC (même Wi-Fi) puis touche « Actualiser »."); return }
        val textes = l.map { s ->
            s.nom + " : " + (if (s.connecte) "connecté, ${s.nb} vidéo(s)" else "non connecté") + (if (s.note.isNotEmpty()) " (${s.note})" else "")
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Supports (toucher pour renommer)")
            .setItems(textes) { _, i ->
                val s = l[i]
                saisir("Nom de « ${s.defaut} » (vide = nom d'origine)", if (Supports.personnalise(s.cle)) s.nom else "") { Supports.renommer(s.cle, it); ensuite() }
            }
            .setNegativeButton("Fermer", null)
            .afficher()
    }

    // ---------- noms des supports ----------

    private fun nomsSupports() {
        val c = page("Noms des supports", "Donne un nom clair à chaque disque, serveur ou téléphone : il est repris partout (Vidéos, Photos, Musique, Réseau, Toutes les vidéos).")
        fun montrer(l: List<Pair<String, String>>) {
            c.removeAllViews()
            if (l.isEmpty()) texte(c, "Aucun support connu pour l'instant. Allume le PC (même Wi-Fi) : les disques apparaissent ici tout seuls.", 15f, cTexte)
            for ((cle, defaut) in l) {
                val actuel = Supports.nom(cle, defaut)
                val perso = Supports.personnalise(cle)
                val genre = if (cle.startsWith("pc:")) "Disque du PC" else "Appareil du réseau"
                ligne(c, actuel, genre + (if (perso) " — nom d'origine : $defaut" else "") + "  ·  toucher pour renommer") {
                    saisir("Nom de « $defaut » (vide = nom d'origine)", if (perso) actuel else "") { Supports.renommer(cle, it); rafraichir() }
                }
            }
            if (l.any { Supports.personnalise(it.first) }) bouton(c, "Remettre tous les noms d'origine") { Supports.toutOublier(); rafraichir() }
            bouton(c, "Chercher les supports maintenant") { cacheVideos = null; ouvrir("Toutes les vidéos", { toutesVideos() }) }
        }
        // Appareils du réseau déjà vus (serveurs, PC partagés, téléphones) + disques déjà connus
        for (a in (dernierScan ?: reseau.connus())) {
            if (a.dlna.isNotEmpty() || a.genre == "telephone" || (a.genre == "pc" && (445 in a.ports || 139 in a.ports))) Supports.retenir(Supports.cleAppareil(a), a.nom)
        }
        montrer(Supports.vus())
        enFond({
            val p = passerelle.trouver()
            p?.let { Reseau.lire("$it/racines?type=videos", 25000) }
        }) { t ->
            if (t == null) return@enFond
            val tab = try { JSONObject(t).optJSONArray("racines") } catch (e: Exception) { null } ?: return@enFond
            for (i in 0 until tab.length()) {
                val o = tab.optJSONObject(i) ?: continue
                val lettre = o.optString("disque", "")
                Supports.retenir(Supports.cleDisque(lettre), Supports.defautDisque(lettre, o.optString("nomDisque")))
            }
            montrer(Supports.vus())
        }
    }

    // ---------- mises à jour ----------

    private fun pageMiseAJour() {
        val c = page("Mises à jour", "Ma Maison se met à jour toute seule, sans rien retélécharger.")
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
        texte(c, "Version installée : $version", 17f, cTexte)
        val derniere = prefs.getLong("maj_verifiee", 0)
        texte(c, if (derniere == 0L) "Pas encore vérifié." else "Dernière vérification : " + SimpleDateFormat("d MMM yyyy 'à' HH:mm", Locale.FRANCE).format(Date(derniere)), 14f)
        val dispo = MiseAJour.disponible(this)
        if (dispo != null) {
            texte(c, "Une nouvelle version est disponible : " + dispo.optString("nom"), 17f, cVert)
            bouton(c, "Voir ce qui change et mettre à jour") { miseAJour.proposerDisponible() }
        } else texte(c, "Tu as la dernière version.", 15f, cVert)
        bouton(c, "Vérifier maintenant") { miseAJour.verifier(true); ui.postDelayed({ if (!isFinishing && ecranActuel == "Mises à jour") rafraichir() }, 3000) }
        texte(c, "Vérification automatique", 18f, cAccent)
        texte(c, "Ma Maison regarde toute seule, même fermée, s'il existe une nouvelle version (toutes les 6 heures environ, avec du réseau). Elle te la propose ici, sur l'accueil et par une notification.", 14f)
    }

    // ---------- réglages ----------

    private fun reglages() {
        val c = page("Réglages")
        texte(c, "Tablette de salon", 18f, cAccent)
        texte(c, if (salon) "Activée : Ma Maison peut être l'écran d'accueil de la tablette." else "Pour une tablette posée dans le salon : accueil, plein écran, veille avec horloge et photos.", 15f, cTexte)
        bouton(c, "Régler la tablette de salon") { ouvrir("Tablette de salon", { ecranSalon() }) }
        texte(c, "Supports", 18f, cAccent)
        texte(c, "Disques, serveurs et téléphones de la maison : un nom clair pour chacun.", 15f, cTexte)
        bouton(c, "Noms des supports") { ouvrir("Noms des supports", { nomsSupports() }) }
        texte(c, "Apparence", 18f, cAccent)
        texte(c, "Thème actuel : " + th.nom, 15f, cTexte)
        bouton(c, "Changer le visuel de Ma Maison") { ouvrir("Apparence", { apparence() }) }
        texte(c, "Voix de l'IA", 18f, cAccent)
        texte(c, "La voix qui lit les réponses de l'IA : à choisir et à écouter.", 15f, cTexte)
        bouton(c, "Choisir la voix") { ouvrir("Voix de l'IA", { ecranVoix() }) }
        texte(c, "Météo", 18f, cAccent)
        texte(c, "Ville : " + (prefs.getString("meteo_ville", "")?.ifEmpty { null } ?: "position du téléphone (ou à choisir)"), 15f, cTexte)
        bouton(c, "Choisir la ville de la météo") { choisirVilleMeteo { reglages() } }
        texte(c, "Manettes et appareils Bluetooth", 18f, cAccent)
        bouton(c, "Chercher et connecter une manette ou un appareil") { ouvrir("Bluetooth", { ecranBluetooth() }) }
        texte(c, "Affichage", 18f, cAccent)
        c.addView(Habillage.ligneCase(this, th, "Mode tablette", "Grands textes et colonnes pour une tablette", modeTablette, { taille(it) }) { v ->
            prefs.edit().putBoolean("tablette", v).apply()
            reglages()
        })
        c.addView(Habillage.ligneCase(this, th, "Écran toujours allumé en mode tablette", null, prefs.getBoolean("allume", false), { taille(it) }) { v ->
            prefs.edit().putBoolean("allume", v).apply()
        })
        texte(c, "Maison", 18f, cAccent)
        bouton(c, "Alertes (appareil ou disque coupé)") { ouvrir("Alertes", { pageAlertes() }) }
        bouton(c, "Automatismes (si… alors…)") { ouvrir("Automatismes", { pageAutomatismes() }) }
        bouton(c, "Cadres de l'écran d'accueil") { ouvrir("Cadres", { pageCadres() }) }
        texte(c, "PC de la maison", 18f, cAccent)
        val etat = texte(c, "Recherche…", 15f, cTexte)
        enFond({ passerelle.trouver() }) { p -> etat.text = if (p != null) "Connecté : " + p.removePrefix("http://") else "Introuvable sur ce réseau." }
        bouton(c, "Indiquer l'adresse du PC à la main") {
            saisir("Adresse du PC (ex. 192.168.1.41)", prefs.getString("passerelle_manuelle", "") ?: "") {
                prefs.edit().putString("passerelle_manuelle", it.trim()).remove("passerelle").remove("passerelles").apply()
                Passerelle.adresse = null
                reglages()
            }
        }
        texte(c, "Partager ce téléphone", 18f, cAccent)
        texte(c, if (Relais.partageActif(this)) "Activé : code " + Relais.codePartage(this) else "Arrêté.", 15f, cTexte)
        bouton(c, "Partager les photos et vidéos de ce téléphone") { ouvrir("Partager", { partagerCeTelephone() }) }
        texte(c, "Smart Life", 18f, cAccent)
        texte(c, if (smartLife.pret) "Relié." else "Pas encore relié.", 15f, cTexte)
        bouton(c, if (smartLife.pret) "Revoir la liaison Smart Life" else "Relier Smart Life") { ouvrir("Relier Smart Life", { relierSmartLife() }) }
        texte(c, "Dyson", 18f, cAccent)
        texte(c, if (dyson.relie) "Relié : ${dyson.machines.size} appareil(s)." else "Pas encore relié.", 15f, cTexte)
        bouton(c, if (dyson.relie) "Ouvrir Dyson" else "Relier Dyson") { ouvrir("Dyson", { dysonAccueil() }) }
        texte(c, "Moteur de la maison (plus tard)", 18f, cAccent)
        texte(c, if (moteur.pret) "Réglé : " + moteur.adresse else "Pas encore installé.", 15f, cTexte)
        bouton(c, "Régler le moteur à la main") {
            saisir("Adresse du moteur (ex. http://192.168.1.41:8123)", moteur.adresse) { a ->
                moteur.adresse = a
                saisir("Clé d'accès du moteur", "") { j -> moteur.jeton = j; reglages() }
            }
        }
        texte(c, "Application", 18f, cAccent)
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
        texte(c, "Version $version", 15f, cTexte)
        bouton(c, "Mises à jour") { ouvrir("Mises à jour", { pageMiseAJour() }) }
    }

    /** Choix du thème : appliqué tout de suite à toute l'appli, et retenu. */
    private fun apparence() {
        val c = page("Apparence", "Touche un style : toute l'appli change tout de suite. Les trois premiers ont des images ; « Nuit » est le visuel d'origine.")
        val tuiles = Theme.tous.map { t ->
            val actif = t.id == th.id
            val v = LinearLayout(this)
            v.orientation = LinearLayout.VERTICAL
            val fond = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(t.carteHaute, t.carte))
            fond.cornerRadius = dp(18).toFloat()
            fond.setStroke(dp(if (actif) 3 else 1), if (actif) t.accent else t.fond)
            v.background = fond
            v.setPadding(dp(16), dp(14), dp(16), dp(14))
            v.minimumHeight = dp(if (modeTablette) 130 else 104)
            val trait = View(this)
            trait.background = rond(t.accent, dp(2))
            val lpt = LinearLayout.LayoutParams(dp(30), dp(4))
            lpt.setMargins(0, 0, 0, dp(10))
            v.addView(trait, lpt)
            val a = TextView(this)
            a.text = if (actif) t.nom + "  (choisi)" else t.nom
            a.setTextColor(t.texte)
            a.textSize = taille(18f)
            a.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            v.addView(a)
            val b = TextView(this)
            b.text = t.description
            b.setTextColor(t.gris)
            b.textSize = taille(13f)
            b.setPadding(0, dp(4), 0, 0)
            v.addView(b)
            v.isClickable = true
            v.contentDescription = "Thème " + t.nom
            v.setOnClickListener {
                prefs.edit().putString("theme", t.id).apply()
                appliquerBarres()
                rafraichir()
                message("Thème « ${t.nom} » appliqué.")
            }
            effetAppui(v)
            v
        }
        grille(c, tuiles)
    }

    // ---------- 1.17 : pièces, automatismes, alertes, cadres de l'écran d'accueil ----------

    private val domainesSuivis = setOf("light", "switch", "cover", "lock", "fan", "media_player", "climate")
    private val domainesInter = setOf("light", "switch", "fan", "climate")

    private fun voyantAppareil(a: Appareil): Int = if (a.etat == "unavailable") 0 else if (a.allume) 1 else -1

    private fun demanderNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
    }

    /** Tuile d'un appareil : toucher = allumer / éteindre (avec l'interrupteur du style), appui long = pièce et alerte. */
    private fun tuileAppareil(a: Appareil, avecPiece: Boolean): View {
        val info = libelleEtat(a) + (if (avecPiece) " · " + Pieces.par(Pieces.de(prefs, a)).nom else "")
        val t = tuile(a.nom, info, a.allume, MOYENNE, voyantAppareil(a)) {
            if (a.etat == "unavailable") { message("${a.nom} est injoignable (éteint ou hors Wi-Fi)."); return@tuile }
            enFond({ agir(a, null) }) { ok ->
                if (!ok) message(if (smartLife.estSmartLife(a) && smartLife.erreur.isNotEmpty()) smartLife.erreur else "L'appareil n'a pas répondu.")
                ui.postDelayed({ if (pile.isNotEmpty()) rafraichir() }, 700)
            }
        }
        if (a.domaine in domainesInter) {
            val s = Habillage.interrupteur(this, th, a.allume)
            val lp = (s.layoutParams as? LinearLayout.LayoutParams) ?: LinearLayout.LayoutParams(-2, -2)
            lp.topMargin = dp(8)
            t.addView(s, lp)
        }
        t.isLongClickable = true
        t.setOnLongClickListener { reglerAppareil(a); true }
        return t
    }

    private fun reglerAppareil(a: Appareil) {
        val cle = "app:" + a.id
        val alerte = Surveillance.alerteActive(this, cle)
        val noms = arrayOf(
            "Pièce : " + Pieces.par(Pieces.de(prefs, a)).nom + " (changer)",
            if (alerte) "Alerte active : toucher pour la couper" else "Alerte quand il se coupe ou revient : toucher pour l'activer"
        )
        AlertDialog.Builder(this).setTitle(a.nom).setItems(noms) { _, i ->
            if (i == 0) choisirPiece(a) else basculerAlerte(cle)
        }.setNegativeButton("Fermer", null).afficher()
    }

    private fun choisirPiece(a: Appareil) {
        AlertDialog.Builder(this).setTitle("Dans quelle pièce ?").setItems(Pieces.toutes.map { it.nom }.toTypedArray()) { _, i ->
            Pieces.choisir(prefs, a, Pieces.toutes[i].id)
            message(a.nom + " : " + Pieces.toutes[i].nom)
            rafraichir()
        }.setNegativeButton("Annuler", null).afficher()
    }

    private fun basculerAlerte(cle: String) {
        val v = !Surveillance.alerteActive(this, cle)
        prefs.edit().putBoolean("alerte|$cle", v).apply()
        if (v) demanderNotifications()
        Surveillance.assurer(this)
        message(if (v) "Alerte activée." else "Alerte coupée.")
        rafraichir()
    }

    private fun pagePieces() {
        val c = page("Pièces", "Touche une pièce pour voir ses appareils")
        chargerAppareils(c) { tous ->
            val suivis = tous.filter { it.domaine in domainesSuivis }
            val tuiles = ArrayList<View>()
            for (p in Pieces.toutes) {
                val l = suivis.filter { Pieces.de(prefs, it) == p.id }
                if (l.isEmpty() && p.id == "autre") continue
                val etat = if (l.any { it.etat == "unavailable" }) 0 else if (l.any { it.allume }) 1 else -1
                val info = if (l.isEmpty()) "Aucun appareil" else "${l.size} appareil(s), ${l.count { it.allume }} allumé(s)"
                val t = tuile(p.nom, info, l.any { it.allume }, MOYENNE, etat) { ouvrir(p.nom, { pagePiece(p.id) }) }
                if (th.images != null) Visuels.icone(this, th, p.icone)?.let { bm ->
                    val ic = ImageView(this)
                    ic.setImageBitmap(bm)
                    ic.scaleType = ImageView.ScaleType.FIT_CENTER
                    t.addView(ic, 0, LinearLayout.LayoutParams(dp(46), dp(46)))
                }
                tuiles.add(t)
            }
            grille(c, tuiles)
            texte(c, "Pour ranger un appareil : appui long sur lui, puis « Pièce ».", 12f)
        }
    }

    private fun pagePiece(id: String) {
        val p = Pieces.par(id)
        val c = page(p.nom, "Appui long sur un appareil : changer de pièce, régler l'alerte")
        chargerAppareils(c) { tous ->
            val l = tous.filter { it.domaine in domainesSuivis && Pieces.de(prefs, it) == id }
            if (l.isEmpty()) texte(c, "Aucun appareil dans cette pièce. Dans une autre page, appui long sur un appareil, puis « Pièce ».", 16f, cTexte)
            else grille(c, l.map { tuileAppareil(it, false) })
            minuteur = Runnable { rafraichir() }.also { ui.postDelayed(it, 20000) }
        }
    }

    private fun choisirDans(titre: String, noms: List<String>, suite: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(titre).setItems(noms.toTypedArray()) { _, i -> suite(i) }.setNegativeButton("Annuler", null).afficher()
    }

    private fun choisirAppareil(titre: String, domaines: Set<String>, suite: (Appareil) -> Unit) {
        message("Chargement des appareils…")
        enFond({ appareilsMaison() }) { l ->
            val liste = l?.filter { it.domaine in domaines } ?: emptyList()
            if (liste.isEmpty()) { message("Aucun appareil trouvé : relie d'abord Smart Life ou le moteur de la maison."); return@enFond }
            choisirDans(titre, liste.map { it.nom + " (" + Pieces.par(Pieces.de(prefs, it)).nom + ")" }) { i -> suite(liste[i]) }
        }
    }

    private fun choisirPc(suite: (String) -> Unit) {
        choisirDans("Quel PC ?", listOf("PC fixe", "PC portable (ROG)")) { suite(if (it == 0) "fixe" else "rog") }
    }

    private fun choisirHeureJours(suite: (Int, Int, Int) -> Unit) {
        val h = TimePicker(this)
        h.setIs24HourView(true)
        h.hour = 18
        h.minute = 0
        AlertDialog.Builder(this).setTitle("À quelle heure ?").setView(h).setPositiveButton("Suivant") { _, _ ->
            val hh = h.hour
            val mm = h.minute
            val coches = BooleanArray(7) { true }
            AlertDialog.Builder(this).setTitle("Quels jours ?")
                .setMultiChoiceItems(Autos.JOURS.toTypedArray(), coches) { _, i, cochee -> coches[i] = cochee }
                .setPositiveButton("Valider") { _, _ ->
                    var m = 0
                    for (i in 0 until 7) if (coches[i]) m = m or (1 shl i)
                    suite(hh, mm, if (m == 0) 127 else m)
                }
                .setNegativeButton("Annuler", null).afficher()
        }.setNegativeButton("Annuler", null).afficher()
    }

    private fun assistantAuto() {
        val types = listOf("app_on", "app_off", "pc_on", "pc_off", "heure", "part", "arrive")
        val noms = listOf("Un appareil s'allume", "Un appareil s'éteint", "Un PC se connecte", "Un PC se déconnecte", "À une heure précise", "Je pars de la maison", "J'arrive à la maison")
        choisirDans("Si… (quand ?)", noms) { i ->
            val t = types[i]
            when (t) {
                "app_on", "app_off" -> choisirAppareil("Quel appareil ?", domainesSuivis) { a -> suiteAction(JSONObject().put("t", t).put("ref", a.id).put("nom", a.nom)) }
                "pc_on", "pc_off" -> choisirPc { s -> suiteAction(JSONObject().put("t", t).put("ref", s).put("nom", Autos.nomSlot(s))) }
                "heure" -> choisirHeureJours { h, m, j -> suiteAction(JSONObject().put("t", "heure").put("h", h).put("m", m).put("jours", j)) }
                else -> {
                    if (!WifiMaison.reglee(this)) {
                        if (WifiMaison.enregistrer(this)) message("Le Wi-Fi actuel est retenu comme Wi-Fi de la maison.")
                        else { message("Connecte-toi d'abord au Wi-Fi de la maison, puis recommence."); return@choisirDans }
                    }
                    suiteAction(JSONObject().put("t", t))
                }
            }
        }
    }

    private fun suiteAction(decl: JSONObject) {
        val noms = listOf("Allumer un appareil", "Éteindre un appareil", "Réveiller un PC", "Lancer une ambiance", "M'envoyer une notification")
        choisirDans("Alors… (que faire ?)", noms) { i ->
            when (i) {
                0, 1 -> choisirAppareil("Quel appareil ?", domainesSuivis) { a -> enregistrerAuto(decl, JSONObject().put("t", if (i == 0) "allumer" else "eteindre").put("ref", a.id).put("nom", a.nom)) }
                2 -> choisirPc { s -> enregistrerAuto(decl, JSONObject().put("t", "reveiller").put("ref", s).put("nom", Autos.nomSlot(s))) }
                3 -> choisirAppareil("Quelle ambiance ?", setOf("scene", "script")) { a -> enregistrerAuto(decl, JSONObject().put("t", "ambiance").put("ref", a.id).put("nom", a.nom)) }
                else -> enregistrerAuto(decl, JSONObject().put("t", "notifier"))
            }
        }
    }

    private fun enregistrerAuto(decl: JSONObject, act: JSONObject) {
        Autos.ecrire(prefs, Autos.lire(prefs) + Auto("a" + System.currentTimeMillis(), true, decl, act))
        demanderNotifications()
        Surveillance.assurer(this)
        message("Automatisme enregistré.")
        rafraichir()
    }

    private fun pageAutomatismes() {
        val c = page("Automatismes", "Si… alors… : la maison réagit toute seule. Touche une ligne pour l'activer ou la couper, appui long pour la supprimer.")
        val liste = Autos.lire(prefs)
        if (liste.isEmpty()) texte(c, "Aucun automatisme pour l'instant. Exemple : si j'arrive à la maison, alors allumer le salon.", 15f, cTexte)
        for (x in liste) {
            val ligne = LinearLayout(this)
            ligne.orientation = LinearLayout.HORIZONTAL
            ligne.gravity = Gravity.CENTER_VERTICAL
            ligne.setPadding(dp(14), dp(12), dp(14), dp(12))
            ligne.background = rond(if (x.actif) cCarteActive else cCarte, dp(16))
            val tv = TextView(this)
            val dernier = prefs.getLong("auto_dernier|" + x.id, 0)
            tv.text = Autos.titre(x) + (if (dernier > 0) "\nDernier déclenchement : " + SimpleDateFormat("d MMM HH:mm:ss", Locale.FRANCE).format(Date(dernier)) else "")
            tv.setTextColor(if (x.actif) cTexte else cGris)
            tv.textSize = taille(15f)
            ligne.addView(tv, LinearLayout.LayoutParams(0, -2, 1f))
            ligne.addView(Habillage.interrupteur(this, th, x.actif))
            ligne.isClickable = true
            ligne.setOnClickListener {
                Autos.ecrire(prefs, Autos.lire(prefs).map { if (it.id == x.id) Auto(it.id, !it.actif, it.decl, it.act) else it })
                Surveillance.assurer(this)
                rafraichir()
            }
            ligne.setOnLongClickListener {
                AlertDialog.Builder(this).setTitle("Supprimer cet automatisme ?").setMessage(Autos.titre(x))
                    .setPositiveButton("Supprimer") { _, _ ->
                        Autos.ecrire(prefs, Autos.lire(prefs).filter { it.id != x.id })
                        Surveillance.assurer(this)
                        rafraichir()
                    }.setNegativeButton("Garder", null).afficher()
                true
            }
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.setMargins(dp(4), dp(5), dp(4), dp(5))
            c.addView(ligne, lp)
        }
        bouton(c, "Nouvel automatisme") { assistantAuto() }
        texte(c, "Wi-Fi de la maison : " + WifiMaison.libelle(this) + " (sert à « je pars » et « j'arrive »).", 14f, cTexte)
        bouton(c, "Ce Wi-Fi est celui de la maison") {
            if (WifiMaison.enregistrer(this)) { message("Wi-Fi de la maison retenu."); rafraichir() }
            else message("Connecte-toi d'abord au Wi-Fi de la maison.")
        }
        texte(c, "Les automatismes tournent en arrière-plan : une petite notification « Ma Maison veille » reste affichée.", 12f)
    }

    private fun disquesPc(): List<String> {
        val base = passerelle.rapide().firstOrNull { it.connecte && it.passerelleOk }?.base
        if (base == null) return (prefs.getString("disques_connus", "") ?: "").split(",").filter { it.isNotEmpty() }
        val t = Reseau.lire("$base/racines?type=videos", 20000) ?: return emptyList()
        val noms = LinkedHashSet<String>()
        try {
            val arr = JSONObject(t).optJSONArray("racines")
            if (arr != null) for (i in 0 until arr.length()) {
                val nomDisque = arr.getJSONObject(i).optString("disque")
                if (nomDisque.isNotEmpty()) noms.add(nomDisque)
            }
        } catch (e: Exception) { }
        if (noms.isNotEmpty()) prefs.edit().putString("disques_connus", noms.joinToString(",")).apply()
        return noms.toList()
    }

    private fun pageAlertes() {
        val c = page("Alertes", "Une notification quand un appareil, un PC ou un disque se coupe ou revient. Coche ce que tu veux surveiller.")
        fun ligneAlerte(parent: LinearLayout, titre: String, cle: String) {
            parent.addView(Habillage.ligneCase(this, th, titre, null, Surveillance.alerteActive(this, cle), { taille(it) }) { v ->
                prefs.edit().putBoolean("alerte|$cle", v).apply()
                if (v) demanderNotifications()
                Surveillance.assurer(this)
            })
        }
        texte(c, "Ordinateurs", 18f, cAccent)
        ligneAlerte(c, "PC fixe", "pc:fixe")
        ligneAlerte(c, "PC portable", "pc:rog")
        texte(c, "Disques", 18f, cAccent)
        val zoneDisques = LinearLayout(this)
        zoneDisques.orientation = LinearLayout.VERTICAL
        c.addView(zoneDisques)
        texte(c, "Appareils de la maison", 18f, cAccent)
        val zoneApp = LinearLayout(this)
        zoneApp.orientation = LinearLayout.VERTICAL
        c.addView(zoneApp)
        enFond({ disquesPc() }) { l ->
            if (l.isEmpty()) texte(zoneDisques, "Aucun disque connu pour l'instant (PC éteint ?).")
            for (d in l) ligneAlerte(zoneDisques, "Disque $d", "disque:$d")
        }
        chargerAppareils(zoneApp) { tous ->
            val l = tous.filter { it.domaine in domainesSuivis }
            if (l.isEmpty()) texte(zoneApp, "Aucun appareil à surveiller.")
            for (a in l) ligneAlerte(zoneApp, a.nom, "app:" + a.id)
        }
    }

    private fun apercuCadre(c: LinearLayout, ambiance: Boolean) {
        val zone = FrameLayout(this)
        val lp = LinearLayout.LayoutParams(-1, dp(if (ambiance) 84 else 150))
        lp.setMargins(dp(4), dp(6), dp(4), dp(10))
        c.addView(zone, lp)
        thread {
            val v = if (ambiance) Cadres.vueAmbiance(this) else Cadres.vuePc(this, passerelle.rapide())
            ui.post { try { zone.addView(v.apply(this, zone)) } catch (e: Throwable) { } }
        }
    }

    private fun poserCadre(cl: Class<*>) {
        prefs.edit().putBoolean("veille_cadres", true).apply()
        Surveillance.assurer(this)
        if (Build.VERSION.SDK_INT >= 26) {
            val am = android.appwidget.AppWidgetManager.getInstance(this)
            if (am.isRequestPinAppWidgetSupported) { am.requestPinAppWidget(android.content.ComponentName(this, cl), null, null); return }
        }
        message("Appui long sur l'écran d'accueil du téléphone, puis « Widgets » et « Ma Maison ».")
    }

    private fun pageCadres() {
        val c = page("Cadres de l'écran d'accueil", "Petits cadres à poser sur l'écran d'accueil du téléphone, aux couleurs du style choisi")
        texte(c, "Cadre PC : voyants du PC fixe et du PC portable, et bouton « Allumer le PC fixe ».", 15f, cTexte)
        apercuCadre(c, false)
        bouton(c, "Poser le cadre PC sur l'écran d'accueil") { poserCadre(CadrePc::class.java) }
        texte(c, "Cadre ambiance : un toucher lance l'ambiance choisie.", 15f, cTexte)
        apercuCadre(c, true)
        texte(c, "Ambiance du cadre : " + ((prefs.getString("cadre_ambiance_nom", "") ?: "").ifEmpty { "aucune" }), 14f)
        bouton(c, "Choisir l'ambiance du cadre") {
            choisirAppareil("Quelle ambiance ?", setOf("scene", "script")) { a ->
                prefs.edit().putString("cadre_ambiance_id", a.id).putString("cadre_ambiance_nom", a.nom).apply()
                thread { Cadres.majTous(this) }
                rafraichir()
            }
        }
        bouton(c, "Poser le cadre ambiance sur l'écran d'accueil") { poserCadre(CadreAmbiance::class.java) }
        c.addView(Habillage.ligneCase(this, th, "Garder les cadres à jour", "Une petite notification « Ma Maison veille » reste affichée.", prefs.getBoolean("veille_cadres", Surveillance.cadresPresents(this)), { taille(it) }) { v ->
            prefs.edit().putBoolean("veille_cadres", v).apply()
            Surveillance.assurer(this)
        })
        texte(c, "Sinon : appui long sur l'écran d'accueil du téléphone, « Widgets », puis « Ma Maison ».", 13f)
    }

    // ---------- manettes et appareils Bluetooth ----------

    private var recepteurBt: android.content.BroadcastReceiver? = null
    private val trouvesBt = LinkedHashMap<String, android.bluetooth.BluetoothDevice>()

    private fun permissionsBt(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun btAutorise(): Boolean = Build.VERSION.SDK_INT < 23 ||
        permissionsBt().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun arreterRechercheBt() {
        recepteurBt?.let { try { unregisterReceiver(it) } catch (e: Exception) { } }
        recepteurBt = null
        try { adaptateurBt()?.cancelDiscovery() } catch (e: SecurityException) { }
    }

    private fun adaptateurBt(): android.bluetooth.BluetoothAdapter? = try {
        (getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter
    } catch (e: Throwable) { null }

    /** Manettes reconnues par Android en ce moment (Bluetooth ou câble). */
    private fun manettesBranchees(): List<String> {
        val l = ArrayList<String>()
        for (id in android.view.InputDevice.getDeviceIds()) {
            val d = android.view.InputDevice.getDevice(id) ?: continue
            val s = d.sources
            if ((s and android.view.InputDevice.SOURCE_GAMEPAD) == android.view.InputDevice.SOURCE_GAMEPAD ||
                (s and android.view.InputDevice.SOURCE_JOYSTICK) == android.view.InputDevice.SOURCE_JOYSTICK) {
                if (!l.contains(d.name)) l.add(d.name)
            }
        }
        return l
    }

    private fun estConnecte(d: android.bluetooth.BluetoothDevice): Boolean = try {
        d.javaClass.getMethod("isConnected").invoke(d) as Boolean
    } catch (e: Throwable) { false }

    private fun genreBt(d: android.bluetooth.BluetoothDevice): String = try {
        when (d.bluetoothClass?.majorDeviceClass) {
            android.bluetooth.BluetoothClass.Device.Major.PERIPHERAL -> "Manette, clavier ou souris"
            android.bluetooth.BluetoothClass.Device.Major.AUDIO_VIDEO -> "Casque ou enceinte"
            android.bluetooth.BluetoothClass.Device.Major.PHONE -> "Téléphone"
            android.bluetooth.BluetoothClass.Device.Major.COMPUTER -> "Ordinateur"
            android.bluetooth.BluetoothClass.Device.Major.WEARABLE -> "Montre ou bracelet"
            android.bluetooth.BluetoothClass.Device.Major.TOY -> "Jouet"
            android.bluetooth.BluetoothClass.Device.Major.HEALTH -> "Appareil de santé"
            else -> "Appareil"
        }
    } catch (e: SecurityException) { "Appareil" }

    private fun nomBt(d: android.bluetooth.BluetoothDevice): String = try { d.name ?: d.address } catch (e: SecurityException) { d.address }

    private fun ouvrirReglagesBt() {
        try { startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }
        catch (e: Exception) { message("Les réglages Bluetooth d'Android ne s'ouvrent pas sur cet appareil.") }
    }

    private fun ecranBluetooth() {
        val c = page("Bluetooth", "Manettes, casques, enceintes, objets : chercher, reconnaître et connecter. Les objets du Wi-Fi sont dans la tuile Réseau.")
        val bt = adaptateurBt()
        val manettes = manettesBranchees()
        texte(c, "Manettes reconnues maintenant", 18f, cAccent)
        if (manettes.isEmpty()) texte(c, "Aucune manette branchée pour l'instant. Allume la manette en mode association (souvent un bouton à maintenir jusqu'à ce que la lumière clignote vite), puis touche « Chercher ».")
        else {
            texte(c, "Prêtes pour les jeux :", 15f, cTexte)
            grille(c, manettes.map { tuile(it, "Manette reconnue", voyant = 1) { message("$it est connectée et prête.") } })
        }
        if (bt == null) {
            texte(c, "Cet appareil n'a pas de Bluetooth.", 15f, cTexte)
            return
        }
        if (!btAutorise()) {
            texte(c, "Ma Maison a besoin de l'accès « Appareils à proximité » pour chercher les appareils Bluetooth.", 15f, cTexte)
            bouton(c, "Autoriser") { if (Build.VERSION.SDK_INT >= 23) requestPermissions(permissionsBt(), 88) }
            bouton(c, "Ouvrir les réglages Bluetooth d'Android") { ouvrirReglagesBt() }
            return
        }
        val actif = try { bt.isEnabled } catch (e: SecurityException) { false }
        if (!actif) {
            texte(c, "Le Bluetooth est éteint.", 15f, cTexte)
            bouton(c, "Allumer le Bluetooth") {
                try { startActivity(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                catch (e: Exception) { ouvrirReglagesBt() }
            }
            return
        }
        // Appareils déjà associés
        val associes = try { bt.bondedDevices?.toList() ?: emptyList() } catch (e: SecurityException) { emptyList() }
        texte(c, "Déjà associés à cet appareil", 18f, cAccent)
        if (associes.isEmpty()) texte(c, "Aucun pour l'instant.")
        else grille(c, associes.map { d ->
            val co = estConnecte(d)
            tuile(nomBt(d), genreBt(d) + (if (co) " — connecté" else " — non connecté"), voyant = if (co) 1 else 0) {
                if (co) message("${nomBt(d)} est déjà connecté.")
                else {
                    message("Rallume ${nomBt(d)} : il se reconnecte tout seul. Sinon, ouvre les réglages Bluetooth d'Android.")
                }
            }
        })
        // Recherche des appareils autour
        texte(c, "Appareils trouvés autour", 18f, cAccent)
        val zone = LinearLayout(this)
        zone.orientation = LinearLayout.VERTICAL
        c.addView(zone)
        fun montrerTrouves(enCours: Boolean) {
            zone.removeAllViews()
            val nouveaux = trouvesBt.values.filter { d -> associes.none { it.address == d.address } }
            if (nouveaux.isEmpty()) texte(zone, if (enCours) "Recherche en cours… (environ 12 secondes)" else "Rien de nouveau trouvé. Mets l'appareil en mode association puis relance la recherche.")
            else grille(zone, nouveaux.map { d ->
                tuile(nomBt(d), genreBt(d) + " — toucher pour connecter", voyant = -1) {
                    try {
                        bt.cancelDiscovery()
                        if (d.createBond()) message("Connexion à ${nomBt(d)}… valide si Android le demande.")
                        else message("${nomBt(d)} refuse la connexion. Remets-le en mode association.")
                    } catch (e: SecurityException) { message("Accès Bluetooth refusé.") }
                }
            })
        }
        trouvesBt.clear()
        montrerTrouves(false)
        bouton(c, "Chercher les appareils autour") {
            arreterRechercheBt()
            trouvesBt.clear()
            val r = object : android.content.BroadcastReceiver() {
                override fun onReceive(ctx: Context, i: Intent) {
                    when (i.action) {
                        android.bluetooth.BluetoothDevice.ACTION_FOUND -> {
                            @Suppress("DEPRECATION")
                            val d = i.getParcelableExtra<android.bluetooth.BluetoothDevice>(android.bluetooth.BluetoothDevice.EXTRA_DEVICE) ?: return
                            trouvesBt[d.address] = d
                            montrerTrouves(true)
                        }
                        android.bluetooth.BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> { montrerTrouves(false); arreterRechercheBt() }
                        android.bluetooth.BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                            @Suppress("DEPRECATION")
                            val d = i.getParcelableExtra<android.bluetooth.BluetoothDevice>(android.bluetooth.BluetoothDevice.EXTRA_DEVICE) ?: return
                            if (d.bondState == android.bluetooth.BluetoothDevice.BOND_BONDED) { message("${nomBt(d)} est connecté."); rafraichir() }
                        }
                    }
                }
            }
            val f = android.content.IntentFilter()
            f.addAction(android.bluetooth.BluetoothDevice.ACTION_FOUND)
            f.addAction(android.bluetooth.BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            f.addAction(android.bluetooth.BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_EXPORTED) else registerReceiver(r, f)
            recepteurBt = r
            val ok = try { bt.startDiscovery() } catch (e: SecurityException) { false }
            if (ok) montrerTrouves(true) else { message("La recherche n'a pas pu démarrer : ouverture des réglages Bluetooth d'Android."); arreterRechercheBt(); ouvrirReglagesBt() }
        }
        bouton(c, "Ouvrir les réglages Bluetooth d'Android") { ouvrirReglagesBt() }
        texte(c, "Une fois connectée, la manette sert dans les jeux et pour se déplacer dans Ma Maison.", 12f)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, resultats: IntArray) {
        super.onRequestPermissionsResult(code, permissions, resultats)
        if (code == 88) rafraichir()
        if (code == 1 && enAccueil()) rafraichir()
    }

    override fun onDestroy() {
        try { voix.liberer() } catch (e: Throwable) { }
        arreterRechercheBt()
        super.onDestroy()
    }

    internal fun saisir(titre: String, valeur: String, ok: (String) -> Unit) {
        val e = EditText(this)
        e.setText(valeur)
        e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        val cadre = FrameLayout(this)
        cadre.setPadding(dp(20), dp(8), dp(20), 0)
        cadre.addView(e)
        AlertDialog.Builder(this)
            .setTitle(titre)
            .setView(cadre)
            .setPositiveButton("Valider") { _, _ -> ok(e.text.toString()) }
            .setNegativeButton("Annuler", null)
            .afficher()
    }

    private fun signaler() {
        val e = EditText(this)
        e.hint = "Qu'est-ce qui ne va pas ?"
        val cadre = FrameLayout(this)
        cadre.setPadding(dp(20), dp(8), dp(20), 0)
        cadre.addView(e)
        AlertDialog.Builder(this)
            .setTitle("Signaler un problème (page : $ecranActuel)")
            .setView(cadre)
            .setPositiveButton("Envoyer") { _, _ ->
                // Adresse de signalement : à compléter quand elle sera créée
                val adresse = ""
                val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$adresse"))
                i.putExtra(Intent.EXTRA_SUBJECT, "Ma Maison — signalement — $ecranActuel")
                i.putExtra(Intent.EXTRA_TEXT, e.text.toString())
                try { startActivity(i) } catch (x: Exception) { message("Aucune appli de courrier sur cet appareil.") }
            }
            .setNegativeButton("Annuler", null)
            .afficher()
    }

    // ---------- la voix ----------

    private fun ecouter() {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
        i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Exemple : « fais voir la caméra du salon », « allume la lumière de la cuisine »")
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, 42)
        } catch (e: Exception) {
            message("La reconnaissance de la voix n'est pas disponible sur cet appareil.")
        }
    }

    @Deprecated("Résultat de la voix")
    override fun onActivityResult(code: Int, res: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(code, res, data)
        if (code == 43 && res == RESULT_OK && data != null) { ajouterChansons(data); return }
        if (code != 42 || res != RESULT_OK) return
        val phrase = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return
        executerPhrase(phrase)
    }

    private fun sansAccents(t: String): String = java.text.Normalizer.normalize(t.lowercase(Locale.FRANCE), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** Comprend les ordres simples et agit sur l'appareil dont le nom ressemble le plus. */
    private fun executerPhrase(phrase: String) {
        val p = sansAccents(phrase)
        when {
            p.contains("video") && !p.contains("camera") -> { ouvrir("Vidéos", { medias("videos", "Vidéos") }); return }
            p.contains("photo") -> { ouvrir("Photos", { medias("photos", "Photos") }); return }
            p.contains("musique") || p.contains("chanson") -> { ouvrir("Musique", { musique() }); return }
            p.contains("planning") -> { ouvrir("Plannings", { plannings() }); return }
        }
        enFond({ appareilsMaison() }) { l ->
            if (l == null) { message("« $phrase » : aucun appareil de la maison n'est relié ou ils ne répondent pas."); return@enFond }
            appareilsCache = l
            val domaines = when {
                p.contains("camera") -> setOf("camera")
                p.contains("volet") || p.contains("store") || p.contains("portail") || p.contains("garage") -> setOf("cover")
                p.contains("porte") -> setOf("lock", "cover")
                p.contains("prise") -> setOf("switch")
                p.contains("tele") || p.contains("enceinte") -> setOf("media_player")
                p.contains("lumiere") || p.contains("lampe") || p.contains("plafonnier") -> setOf("light")
                else -> setOf("light", "switch", "cover", "camera", "media_player", "scene", "script", "lock")
            }
            val candidats = l.filter { it.domaine in domaines }
            val mots = p.split(" ").filter { it.length > 2 && it !in setOf("allume", "eteins", "eteint", "ouvre", "ferme", "fais", "voir", "montre", "les", "des", "la", "le", "camera", "lumiere", "lampe", "volet", "volets", "prise", "dans", "du", "de", "moi") }
            val cible = candidats.maxByOrNull { a -> val n = sansAccents(a.nom); mots.count { n.contains(it) } }
            if (cible == null) { message("Je n'ai trouvé aucun appareil pour « $phrase »."); return@enFond }
            when {
                cible.domaine == "camera" && smartLife.estSmartLife(cible) -> ouvrirAppli("com.tuya.smartlife", "Smart Life")
                cible.domaine == "camera" -> ouvrir("Caméra", { camera(cible) })
                smartLife.estSmartLife(cible) -> {
                    val allumer: Boolean? = when {
                        p.contains("eteins") || p.contains("eteint") || p.contains("coupe") || p.contains("arrete") || p.contains("ferm") -> false
                        p.contains("allume") || p.contains("lance") || p.contains("active") || p.contains("ouvr") -> true
                        else -> null
                    }
                    enFond({ smartLife.agir(cible, allumer) }) { ok ->
                        message(if (ok) "C'est fait : ${cible.nom}" else "${cible.nom} n'a pas répondu. " + smartLife.erreur)
                    }
                }
                else -> {
                    val d = JSONObject().put("entity_id", cible.id)
                    val srv: Pair<String, String> = when {
                        cible.domaine == "cover" && p.contains("ouvr") -> "cover" to "open_cover"
                        cible.domaine == "cover" && p.contains("ferm") -> "cover" to "close_cover"
                        cible.domaine == "lock" && p.contains("ouvr") -> "lock" to "unlock"
                        cible.domaine == "lock" && (p.contains("ferm") || p.contains("verrouill")) -> "lock" to "lock"
                        p.contains("eteins") || p.contains("eteint") || p.contains("coupe") || p.contains("arrete") -> "homeassistant" to "turn_off"
                        p.contains("allume") || p.contains("lance") || p.contains("active") -> "homeassistant" to "turn_on"
                        else -> "homeassistant" to "toggle"
                    }
                    enFond({ moteur.service(srv.first, srv.second, d) }) { ok ->
                        message(if (ok) "C'est fait : ${cible.nom}" else "${cible.nom} n'a pas répondu.")
                    }
                }
            }
        }
    }
}
