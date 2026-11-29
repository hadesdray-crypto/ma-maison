package fr.hadesdray.entiti

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Region
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Ce que montre une tablette du bureau partagé : sa portion du grand « bureau » (fenêtres, écosystème de fond),
 * calculée d'après le plan et l'horloge commune. Un écran qui disparaît ne gêne pas les autres.
 * Les vidéos sont lues par chaque tablette (même source, même instant) et recadrées à la portion de l'écran.
 */
class MurVue(ctx: Context, val moteur: MurMoteur) : FrameLayout(ctx) {
    private val ui = Handler(Looper.getMainLooper())
    private val cadre = FrameLayout(ctx)
    private var tex: TextureView? = null
    var lecteurV: MurLecteur? = null
        private set
    private var lecteurM: MurLecteur? = null
    private var urlV = ""
    private var urlM = ""
    // fenêtre d'appli : flux H.264 d'une autre tablette (ou de celle-ci), décodé sur une surface
    private var texA: TextureView? = null
    private var lecteurA: AppliLecteur? = null
    private var hoteA = ""
    private val dessin = MurDessin(ctx, moteur)
    private val remettre = android.widget.TextView(ctx)
    private var sceneVue: View? = null
    private var sceneNom = "bureau"
    private var tete: TeteCamera? = null
    private var teteEchec = false
    private var actif = false
    // pastille discrète de qualité de la liaison (verte : bonne, ambre : moyenne, rouge : coupée ou mauvaise)
    private val pastille = View(ctx)
    private var niveauPastille = -9

    init {
        setBackgroundColor(Color.BLACK)
        keepScreenOn = true
        addView(cadre, LayoutParams(-1, -1))
        addView(dessin, LayoutParams(-1, -1))
        remettre.text = "Remettre la vue normale"
        remettre.setTextColor(Color.WHITE); remettre.textSize = 15f
        remettre.setPadding(34, 18, 34, 18)
        remettre.background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.argb(190, 20, 24, 34)); cornerRadius = 40f; setStroke(2, Color.argb(200, 242, 181, 68)) }
        remettre.visibility = View.GONE
        remettre.setOnClickListener {
            Log.i("EntitiZoom", "bouton Remettre : échelle 1 partout")
            moteur.zoom = 1.0; moteur.zoomLocalJusqua = 0L; moteur.surGeom?.invoke()
            val ch = Mur.chef
            if (ch != null) ch.fixerZoom(1.0, 0.0, 0.0) else Mur.client?.envoyer(JSONObject().put("t", "zoom").put("s", 1.0).put("ax", 0.0).put("ay", 0.0))
        }
        val lpr = LayoutParams(-2, -2); lpr.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; lpr.bottomMargin = 40 + (ctx.resources.displayMetrics.heightPixels - ZoneAbimee.hauteurUtile(ctx, ctx.resources.displayMetrics.heightPixels))
        addView(remettre, lpr)
        val dp = ctx.resources.displayMetrics.density
        pastille.background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Color.argb(120, 80, 200, 120)) }
        pastille.visibility = View.GONE
        val lpp = LayoutParams((9 * dp).toInt(), (9 * dp).toInt()); lpp.gravity = Gravity.TOP or Gravity.END; lpp.topMargin = (8 * dp).toInt(); lpp.rightMargin = (8 * dp).toInt()
        addView(pastille, lpp)
    }

    private fun majPastille() {
        val n = QualiteLiaison.niveau()
        if (n == niveauPastille) return
        niveauPastille = n
        pastille.visibility = if (n < 0) View.GONE else View.VISIBLE
        (pastille.background as? android.graphics.drawable.GradientDrawable)?.setColor(when (n) { 0 -> Color.argb(120, 80, 200, 120); 1 -> Color.argb(200, 242, 181, 68); else -> Color.argb(220, 230, 70, 70) })
    }

    private val tic = object : Runnable {
        override fun run() {
            if (!actif) return
            try { suivre() } catch (e: Throwable) { }
            try { majScene() } catch (e: Throwable) { Log.i("EntitiScene", "scène : " + e) }
            try { majPastille() } catch (e: Throwable) { }
            remettre.visibility = if (moteur.zoom < 0.999) View.VISIBLE else View.GONE
            ui.postDelayed(this, 200)
        }
    }

    /** Met la vue en accord avec la scène du mur (bureau, hublot, circuit, robot) et avec la caméra de suivi de tête. */
    private fun majScene() {
        val n = moteur.scene
        if (n != sceneNom) {
            Log.i("EntitiScene", "cette tablette montre la scène : " + n)
            sceneVue?.let { removeView(it) }
            sceneVue = when (n) { "hublot" -> HublotVue(context, moteur); "circuit" -> CircuitVue(context, moteur); "robot" -> RobotVue(context, moteur); else -> null }
            sceneVue?.let { addView(it, indexOfChild(dessin) + 1, LayoutParams(-1, -1)) }
            dessin.visibility = if (sceneVue == null) View.VISIBLE else View.INVISIBLE
            cadre.visibility = if (sceneVue == null) View.VISIBLE else View.INVISIBLE
            sceneNom = n
        }
        val voulue = n == "hublot" && moteur.hub.camId == moteur.monId && moteur.hub.camId.isNotEmpty()
        if (voulue && tete == null && !teteEchec) {
            val a = context as? android.app.Activity
            if (a != null && TeteCamera.droitCamera(a)) {
                val t = TeteCamera(context, moteur)
                if (t.demarrer()) tete = t else teteEchec = true
            }
        } else if (!voulue) { tete?.arreter(); tete = null; teteEchec = false }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        actif = true
        moteur.surScene2 = { try { majScene() } catch (e: Throwable) { } }
        moteur.surScene = { reconcilier() }
        moteur.surGeom = { geometrie(); dessin.invalidate() }
        moteur.surPlan = { geometrie(); dessin.invalidate() }
        reconcilier()
        ui.removeCallbacks(tic)
        ui.post(tic)
    }

    override fun onDetachedFromWindow() {
        actif = false
        ui.removeCallbacks(tic)
        moteur.surScene = null; moteur.surGeom = null; moteur.surPlan = null; moteur.surScene2 = null
        tete?.arreter(); tete = null
        libererVideo(); libererMusique(); libererAppli()
        dessin.viderPhotos()
        super.onDetachedFromWindow()
    }

    private fun libererVideo() {
        lecteurV?.liberer(); lecteurV = null; urlV = ""
        tex?.let { cadre.removeView(it) }; tex = null
        dessin.trou = null
    }

    private fun libererAppli() {
        lecteurA?.liberer(); lecteurA = null; hoteA = ""
        texA?.let { cadre.removeView(it) }; texA = null
        dessin.trouA = null; dessin.lecteurA = null
    }

    private fun libererMusique() { lecteurM?.liberer(); lecteurM = null; urlM = "" }

    /** Met les lecteurs en accord avec les fenêtres ouvertes (une vidéo, une musique, un diaporama au plus). */
    private fun reconcilier() {
        val b = moteur.bureau
        try {
            val fv = b?.parType("video")
            if (fv == null || fv.url.isEmpty()) { if (lecteurV != null || tex != null) libererVideo() }
            else if (lecteurV == null || urlV != fv.url) {
                libererVideo()
                val t = TextureView(context)
                cadre.addView(t, LayoutParams(2, 2))
                tex = t
                urlV = fv.url
                Log.i("MaisonMur", "video ouverte (" + (if (moteur.estChef) "chef" else "ecran") + ")")
                lecteurV = MurLecteur(context, t) { _, _ -> post { geometrie() } }.also { it.ouvrir(fv.url, moteur.estChef || fv.sonTous) }
            } else lecteurV?.volume(moteur.estChef || fv.sonTous)
            val fm = b?.parType("musique")
            if (fm == null || fm.url.isEmpty()) { if (lecteurM != null) libererMusique() }
            else if ((lecteurM == null && (moteur.estChef || fm.sonTous)) || (lecteurM != null && urlM != fm.url)) {
                libererMusique()
                urlM = fm.url
                lecteurM = MurLecteur(context, null) { _, _ -> }.also {
                    it.ouvrir(fm.url, true)
                    if (moteur.estChef) it.ecouterSpectre(24)
                }
            }
            val fa = b?.parType("appli")
            if (fa == null || fa.hote.isEmpty()) { if (lecteurA != null || texA != null) libererAppli() }
            else if (lecteurA == null || hoteA != fa.hote) {
                libererAppli()
                val t = TextureView(context)
                var lec: AppliLecteur? = null
                t.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { lec?.surfaceDisponible(Surface(st)) }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { lec?.surfaceDisponible(null); return true }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
                cadre.addView(t, LayoutParams(2, 2))
                texA = t
                hoteA = fa.hote
                Log.i("MaisonMur", "appli : fenêtre ouverte (" + (if (moteur.estChef) "chef" else "ecran") + "), hôte " + fa.hote)
                lec = AppliLecteur(context, fa.hote) { _, _ -> post { geometrie(); dessin.invalidate() } }
                lecteurA = lec
                dessin.lecteurA = lec
                // la surface existe peut-être déjà
                t.surfaceTexture?.let { lecteurA?.surfaceDisponible(Surface(it)) }
            }
            dessin.initPhotos(b?.parType("photos"))
            dessin.initFlux(b)
        } catch (e: Throwable) { Log.i("MaisonMur", "lecteur : " + e) }
        geometrie()
        dessin.invalidate()
    }

    /** Place la vidéo : cadre tourné comme la tablette, image au bon endroit et à la bonne taille réelle. */
    /** Rectangle du mur (mm) tel qu'il s'affiche, avec le zoom partagé. */
    private fun zoome(c: DoubleArray): DoubleArray {
        if (moteur.zoom >= 0.999) return c
        val b = moteur.boite(); val z = moteur.zoom; val ce = moteur.zoomCentre()
        val p = VueMur.versPhysique(b, z, ce, c[0], c[1]); val q = VueMur.versPhysique(b, z, ce, c[2], c[3])
        return doubleArrayOf(p[0], p[1], q[0], q[1])
    }

    fun geometrie() {
        val moi = moteur.moi() ?: return
        val cp = MurGeo.cadrePx(moi)
        cadre.layoutParams = LayoutParams(cp[0], cp[1], Gravity.CENTER)
        cadre.rotation = -moi.rot.toFloat()
        val ta = texA
        val fa = moteur.bureau?.parType("appli")
        val la = lecteurA
        if (ta != null && fa != null && la != null && la.largeur > 0 && la.hauteur > 0) {
            if (fa.vw != la.largeur || fa.vh != la.hauteur) { fa.vw = la.largeur; fa.vh = la.hauteur }
            val c = MurAppli.contenu(fa)
            val p = MurGeo.placer(moi, zoome(c))
            ta.layoutParams = LayoutParams(p.largeur.toInt().coerceIn(2, 12000), p.hauteur.toInt().coerceIn(2, 12000))
            ta.translationX = p.gauche.toFloat()
            ta.translationY = p.haut.toFloat()
            ta.visibility = View.VISIBLE
            if (la.images > 0) { dessin.trouA = c; dessin.trouAZ = fa.z } else dessin.trouA = null
        } else dessin.trouA = null   // la vue reste visible (2 × 2 pixels sous le dessin) : sans cela Android ne lui donne pas de surface
        val t = tex ?: return
        val l = lecteurV
        val fv = moteur.bureau?.parType("video")
        if (fv != null && l != null && l.largeur > 0 && l.hauteur > 0) {
            val c = MurGeo.contenu(fv.corps(), l.largeur.toDouble() / l.hauteur, fv.remplir)
            val p = MurGeo.placer(moi, zoome(c))
            t.layoutParams = LayoutParams(p.largeur.toInt().coerceIn(2, 12000), p.hauteur.toInt().coerceIn(2, 12000))
            t.translationX = p.gauche.toFloat()
            t.translationY = p.haut.toFloat()
            t.visibility = View.VISIBLE
            dessin.trou = c
            dessin.trouZ = fv.z
        } else {
            // la vue reste visible (2 × 2 pixels sous le dessin) : une vue invisible n'a pas de surface et le décodeur n'a nulle part où afficher
            t.layoutParams = LayoutParams(2, 2); t.translationX = 0f; t.translationY = 0f
            t.visibility = View.VISIBLE; dessin.trou = null
        }
    }

    private fun suivre() {
        val b = moteur.bureau
        val now = moteur.maintenant()
        val fv = b?.parType("video")
        if (fv != null) {
            val att = MurSynchro.posAttendue(fv.pos0, fv.t0, now, fv.lecture)
            lecteurV?.suivre(att, fv.lecture, now >= fv.t0)
        }
        val fm = b?.parType("musique")
        if (fm != null) {
            val att = MurSynchro.posAttendue(fm.pos0, fm.t0, now, fm.lecture)
            lecteurM?.suivre(att, fm.lecture, now >= fm.t0)
            if (moteur.estChef) {
                val bandes = lecteurM?.bandes ?: (if (fm.lecture && now >= fm.t0) SpectreSimule.bandes(now, 24) else FloatArray(24) { 0.04f })
                Mur.chef?.spectre(bandes)
            }
        }
        dessin.majPhotos()
        if (!moteur.estChef && b == null) dessin.invalidate()
    }

    fun duree(): Long = lecteurV?.duree ?: 0L
    fun spectreReel(): Boolean = lecteurM?.spectreReel ?: false
}

/**
 * Protection : si le processus est mort pendant que le dessin était visible (plantage natif du pilote graphique sur certaines
 * tablettes, ex. MT6580), le dessin passe pour toujours en mode logiciel (sans le processeur graphique). Les tablettes à puce MT65xx
 * y passent d'office.
 */
object Protection {
    @Volatile private var verifie = false
    @Volatile var logiciel = false
        private set

    @Synchronized fun verifier(c: Context) {
        if (verifie) return
        verifie = true
        try {
            val p = c.getSharedPreferences("entiti", Context.MODE_PRIVATE)
            if (p.getBoolean("dessin_actif", false) && !p.getBoolean("dessin_logiciel", false)) {
                p.edit().putBoolean("dessin_logiciel", true).apply()
                Log.i("MaisonMur", "protection : la tablette s'est arrêtée pendant le dessin, passage en dessin logiciel")
                Journal.ajouter("Protection : dessin logiciel activé (l'application s'était arrêtée en dessinant)")
            }
            p.edit().putBoolean("dessin_actif", false).apply()
            val h = (android.os.Build.HARDWARE + " " + android.os.Build.BOARD).lowercase()
            logiciel = p.getBoolean("dessin_logiciel", false) || h.contains("mt6580") || h.contains("mt65")
        } catch (e: Throwable) { }
    }

    fun visible(c: Context, oui: Boolean) {
        try { c.getSharedPreferences("entiti", Context.MODE_PRIVATE).edit().putBoolean("dessin_actif", oui).apply() } catch (e: Throwable) { }
    }
}

/** Dessin du bureau (fond vivant, fenêtres, photos, musique) dans le repère du grand écran, et toucher. */
class MurDessin(ctx: Context, private val moteur: MurMoteur) : View(ctx) {
    private val ui = Handler(Looper.getMainLooper())
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val texte = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val chemin = Path()
    private val r = RectF()
    private var lisse = FloatArray(24)
    var trou: DoubleArray? = null     // zone de la vidéo (mur, mm) : laissée libre pour la voir à travers
    var trouZ = 0
    var trouA: DoubleArray? = null    // zone de l'appli d'une autre tablette (mur, mm)
    var trouAZ = 0
    var lecteurA: AppliLecteur? = null
    private var dernierMouvement = 0L

    init {
        Protection.verifier(ctx)
        if (Protection.logiciel) setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onWindowVisibilityChanged(v: Int) {
        super.onWindowVisibilityChanged(v)
        Protection.visible(context, v == VISIBLE)
    }

    // photos
    private var cur: Bitmap? = null
    private var prev: Bitmap? = null
    private var suiv: Bitmap? = null
    private var curIdx = -1
    private var suivIdx = -1
    private var tChange = 0L
    private var charge = false
    private var urls: List<String> = emptyList()
    private var cleUrls = ""

    private val palette = intArrayOf(Color.parseColor("#FF8A3D"), Color.parseColor("#F2B544"), Color.parseColor("#3FD0C9"), Color.parseColor("#F07AB8"), Color.parseColor("#8BD46A"), Color.parseColor("#6FA8FF"))
    private val cPanneau = Color.parseColor("#E61E2533")
    private val cBarre = Color.parseColor("#2A3550")
    private val cOr = Color.parseColor("#F2B544")

    // écrans de PC / caméras (flux d'images lu directement par chaque tablette)
    private val flux = HashMap<String, FluxPc>()

    fun initFlux(b: Bureau?) {
        val voulus = b?.fenetres?.filter { it.type == "flux" }?.map { it.url }?.toSet() ?: emptySet()
        for (u in voulus) if (!flux.containsKey(u)) flux[u] = FluxPc(u) { postInvalidate() }
        val sortis = flux.keys.filter { it !in voulus }
        for (u in sortis) { flux.remove(u)?.arreter() }
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); for (f in flux.values) f.arreter(); flux.clear() }

    private fun fluxPc(cv: Canvas, f: Fenetre, c: DoubleArray) {
        val fl = flux[f.url]
        fl?.minimum = if (moteur.qualiteEffets >= 2) 2 else 1
        val bm = fl?.image
        if (bm == null) { ecrire(cv, if (fl?.enLigne == true) "Image en route…" else "Connexion à l'écran distant…", ((c[0] + c[2]) / 2).toFloat(), ((c[1] + c[3]) / 2).toFloat(), 6f, Color.WHITE, Paint.Align.CENTER); return }
        val q = MurGeo.contenu(c, bm.width.toDouble() / bm.height, f.remplir)
        cv.save()
        cv.clipRect(RectF(c[0].toFloat(), c[1].toFloat(), c[2].toFloat(), c[3].toFloat()))
        p.isFilterBitmap = true; p.alpha = 255
        cv.drawBitmap(bm, null, RectF(q[0].toFloat(), q[1].toFloat(), q[2].toFloat(), q[3].toFloat()), p)
        cv.restore()
    }

    fun initPhotos(f: Fenetre?) {
        val l = f?.urls ?: emptyList()
        val cle = l.joinToString("|")
        if (cle == cleUrls) return
        cleUrls = cle
        viderPhotos(false)
        urls = l
    }

    fun viderPhotos(toutes: Boolean = true) {
        cur = null; prev = null; suiv = null; curIdx = -1; suivIdx = -1; charge = false; echecIdx = -1
        if (toutes) { urls = emptyList(); cleUrls = "" }
    }

    fun majPhotos() {
        val f = moteur.bureau?.parType("photos") ?: return
        val n = urls.size
        if (n == 0) return
        val idx = MurSynchro.indicePhoto(f.t0, moteur.maintenant(), f.iv, n)
        val now = System.currentTimeMillis()
        if (idx != curIdx) {
            if (suivIdx == idx && suiv != null) {
                prev = cur; cur = suiv; curIdx = idx; suiv = null; suivIdx = -1; tChange = System.currentTimeMillis()
            } else if (!charge && !(idx == echecIdx && now - echecT < 6000)) charger(idx, true)
            else if (idx == echecIdx && now - echecT < 6000) { curIdx = idx; prev = cur; cur = null }   // image illisible : on le dit, on réessaiera dans 6 s
        } else if (cur == null && !charge && now - echecT >= 6000) {
            charger(idx, true)
        } else if (n > 1) {
            val nx = (idx + 1) % n
            if (suivIdx != nx && !charge && !(nx == echecIdx && now - echecT < 6000)) charger(nx, false)
        }
        invalidate()
    }

    // dernière image qui n'a pas pu être lue (réseau coupé, fichier abîmé ou format inconnu) : pas de nouvel essai avant 6 s
    private var echecIdx = -1
    private var echecT = 0L

    private fun charger(idx: Int, courante: Boolean) {
        charge = true
        val lien = urls.getOrNull(idx) ?: run { charge = false; return }
        val cible = Sante.cibleImage(moteur.qualiteEffets)
        val cle = cleUrls
        thread {
            val o = Reseau.octets(lien, 20000)
            val bmp = if (o == null || o.size > 14_000_000) null else try {
                val b = BitmapFactory.Options(); b.inJustDecodeBounds = true
                BitmapFactory.decodeByteArray(o, 0, o.size, b)
                var ech = 1
                while (Math.max(b.outWidth, b.outHeight) / (ech * 2) >= cible) ech *= 2
                // png, gif et webp peuvent être transparents : couleurs complètes (le fond du mur les traverse) ; jpg : 16 bits suffisent
                val mime = (b.outMimeType ?: "").lowercase()
                val transparent = mime.contains("png") || mime.contains("gif") || mime.contains("webp")
                val b2 = BitmapFactory.Options(); b2.inSampleSize = ech
                b2.inPreferredConfig = if (transparent && Runtime.getRuntime().maxMemory() > 200L * 1024 * 1024) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
                BitmapFactory.decodeByteArray(o, 0, o.size, b2)
            } catch (e: Throwable) { null }
            ui.post {
                charge = false
                if (cle != cleUrls) return@post
                if (bmp == null) {
                    echecIdx = idx; echecT = System.currentTimeMillis()
                    Log.i("MaisonMur", "photo illisible (" + idx + ") : " + lien.substringAfterLast('/').take(60) + (if (o == null) " (téléchargement impossible)" else " (format ou fichier)"))
                    return@post
                }
                if (idx == echecIdx) echecIdx = -1
                Log.i("MaisonMur", "photo chargée " + idx + " : " + bmp.width + "x" + bmp.height + " " + lien.substringAfterLast('.').take(5).lowercase())
                if (courante) { prev = cur; cur = bmp; curIdx = idx; tChange = System.currentTimeMillis() }
                else { suiv = bmp; suivIdx = idx }
                invalidate()
            }
        }
    }

    // ---------- dessin ----------

    private var tempsDessin = 0L

    override fun onDraw(cv: Canvas) {
        val t0 = android.os.SystemClock.uptimeMillis()
        dessiner(cv)
        val bande = ZoneAbimee.fraction(context)
        if (bande > 0f) { p.style = Paint.Style.FILL; p.color = Color.BLACK; cv.drawRect(0f, height * (1f - bande), width.toFloat(), height.toFloat(), p) }
        // dessin trop lent (petite tablette) : on espace les images pour que le toucher réponde toujours tout de suite
        val d = android.os.SystemClock.uptimeMillis() - t0
        tempsDessin = (tempsDessin * 3 + d) / 4
        if (tempsDessin > 45 && moteur.qualiteEffets < 2) { Log.i("EntitiGeste", "dessin lent (" + tempsDessin + " ms) : effets allégés"); moteur.qualiteEffets = 2 }
    }

    private fun dessiner(cv: Canvas) {
        val moi = moteur.moi()
        val b = moteur.bureau
        if (moi == null || b == null) { attente(cv); return }
        cv.save()
        cv.translate(width / 2f, height / 2f)
        cv.rotate(-moi.rot.toFloat())
        val e = moi.pxParMm.toFloat()
        cv.scale(e, e)
        cv.translate(-moi.cx.toFloat(), -moi.cy.toFloat())
        val box = moteur.boite()
        val zm = moteur.zoom
        if (zm < 0.999) {
            // zoom arrière partagé : le mur entier rétrécit vers la tablette-ancre ; tout ce qui est hors du mur reste noir
            val ce = moteur.zoomCentre()
            cv.translate(ce[0].toFloat(), ce[1].toFloat()); cv.scale(zm.toFloat(), zm.toFloat())
            cv.translate(-((box[0] + box[2]) / 2).toFloat(), -((box[1] + box[3]) / 2).toFloat())
            cv.clipRect(RectF(box[0].toFloat(), box[1].toFloat(), box[2].toFloat(), box[3].toFloat()))
        }
        val niv = moteur.qualiteEffets
        Sante.image()
        try {
            // fond : écosystème vivant (la vidéo, si elle est là, reste visible à travers son rectangle)
            cv.save()
            trou?.let { cv.clipRect(RectF(it[0].toFloat(), it[1].toFloat(), it[2].toFloat(), it[3].toFloat()), Region.Op.DIFFERENCE) }
            trouA?.let { cv.clipRect(RectF(it[0].toFloat(), it[1].toFloat(), it[2].toFloat(), it[3].toFloat()), Region.Op.DIFFERENCE) }
            fond(cv, box, b.fond && niv < 2)
            cv.restore()
            for (f in b.fenetres.sortedBy { it.z }) {
                cv.save()
                val t = trou
                if (t != null && f.type != "video" && trouZ > f.z) cv.clipRect(RectF(t[0].toFloat(), t[1].toFloat(), t[2].toFloat(), t[3].toFloat()), Region.Op.DIFFERENCE)
                val ta = trouA
                if (ta != null && f.type != "appli" && trouAZ > f.z) cv.clipRect(RectF(ta[0].toFloat(), ta[1].toFloat(), ta[2].toFloat(), ta[3].toFloat()), Region.Op.DIFFERENCE)
                fenetre(cv, f, b, box)
                cv.restore()
            }
            recouvrements(cv, moi)
            effets(cv, niv)
            bulles(cv, niv)
            if (zm < 0.999) rectanglesTablettes(cv, moi, zm)
        } catch (ex: Throwable) { Log.i("MaisonMur", "dessin : " + ex) }
        cv.restore()
        identification(cv)
        val anime = b.fond || b.parType("appli") != null || b.parType("flux") != null || b.parType("photos") != null || b.parType("musique") != null || moteur.effets.isNotEmpty() || moteur.plan.any { it.detache && it.connecte }
        postInvalidateDelayed(Math.max(tempsDessin * 3, if (anime) (when (niv) { 0 -> 40L; 1 -> 66L; 2 -> 100L; else -> 150L }) else 120L))
    }

    /** Vue réduite : le contour de chaque tablette (nom compris) se voit, pour pouvoir le glisser et recaler le mur. */
    private fun rectanglesTablettes(cv: Canvas, moi: EcranMur, zm: Double) {
        // vue d'ensemble : chaque tablette à sa place, son nom, son état (connectée, en retard, absente) ; ce qu'elle montre en direct est déjà dessiné à l'intérieur
        val chefId = Mur.chef?.monId ?: ""
        for (e in moteur.plan) {
            if (e.detache) continue
            val a = e.actif()
            val etat = if (e.id == chefId) "chef" else if (!e.connecte) "absente" else if (RenduChef.etat(e.id) == "en retard") "en retard" else "connectée"
            val c = when (etat) { "absente" -> Color.rgb(200, 90, 90); "en retard" -> Color.rgb(242, 181, 68); "chef" -> Color.rgb(120, 170, 255); else -> Color.rgb(111, 207, 151) }
            p.style = Paint.Style.FILL; p.color = Color.argb(if (etat == "absente") 70 else 28, Color.red(c), Color.green(c), Color.blue(c))
            cv.drawRect(a[0].toFloat(), a[1].toFloat(), a[2].toFloat(), a[3].toFloat(), p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = (4.0 / (moi.pxParMm * zm)).toFloat()
            p.color = if (e.id == moi.id) Color.argb(240, 242, 181, 68) else c
            cv.drawRect(a[0].toFloat(), a[1].toFloat(), a[2].toFloat(), a[3].toFloat(), p)
            // bandeau lisible : nom et état, gros caractères
            val h = (a[3] - a[1]).toFloat()
            p.style = Paint.Style.FILL; p.color = Color.argb(190, 10, 14, 24)
            cv.drawRect(a[0].toFloat(), a[1].toFloat(), a[2].toFloat(), a[1].toFloat() + h * 0.24f, p)
            texte.textSize = Math.max(7f, h * 0.10f); texte.color = Color.WHITE
            cv.drawText(e.nom + (if (e.id == moi.id) " (ici)" else ""), ((a[0] + a[2]) / 2).toFloat(), a[1].toFloat() + h * 0.11f, texte)
            texte.textSize = Math.max(6f, h * 0.075f); texte.color = c
            cv.drawText(etat + " — touchez pour y aller", ((a[0] + a[2]) / 2).toFloat(), a[1].toFloat() + h * 0.21f, texte)
        }
        p.style = Paint.Style.FILL
    }

    private fun attente(cv: Canvas) {
        cv.drawColor(Color.BLACK)
        identification(cv)
        if (moteur.estChef) return
        texte.textSize = Math.min(width, height) * 0.045f
        texte.color = Color.argb(150, 255, 255, 255)
        val t = if (moteur.lie) "Connecté au chef" + (if (moteur.nomChef.isNotEmpty()) " (" + moteur.nomChef + ")" else "") + " — en attente du bureau…" else "En attente du chef…"
        cv.drawText(t, width / 2f, height / 2f, texte)
        postInvalidateDelayed(1000)
    }

    private fun identification(cv: Canvas) {
        if (System.currentTimeMillis() >= moteur.identifierJusqua) return
        val moi = moteur.moi() ?: return
        val n = moteur.plan.indexOfFirst { it.id == moi.id } + 1
        cv.drawColor(Color.argb(210, 10, 14, 30))
        p.style = Paint.Style.STROKE; p.strokeWidth = 14f; p.color = cOr
        cv.drawRect(7f, 7f, width - 7f, height - 7f, p)
        p.style = Paint.Style.FILL
        texte.color = cOr
        texte.textAlign = Paint.Align.CENTER
        texte.textSize = Math.min(width, height) * 0.62f
        cv.drawText(n.toString(), width / 2f, height / 2f + texte.textSize * 0.35f, texte)
        texte.color = Color.WHITE
        texte.textSize = Math.min(width, height) * 0.06f
        cv.drawText(moi.nom, width / 2f, height * 0.93f, texte)
    }

    // ----- bulles d'eau, vagues, tablettes superposées -----

    /** Une tablette sans bord posée par-dessus celle-ci la cache : la partie recouverte reste noire (rien à y montrer). */
    private fun recouvrements(cv: Canvas, moi: EcranMur) {
        val a = moi.actif()
        p.style = Paint.Style.FILL; p.color = Color.BLACK
        for (o in moteur.plan) {
            if (o.id == moi.id || o.detache || o.couche <= moi.couche) continue
            val q = o.actif()
            val x0 = Math.max(a[0], q[0]); val y0 = Math.max(a[1], q[1]); val x1 = Math.min(a[2], q[2]); val y1 = Math.min(a[3], q[3])
            if (x1 > x0 && y1 > y0) cv.drawRect(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), p)
        }
    }

    private fun effets(cv: Canvas, niv: Int) {
        val now = moteur.maintenant()
        val it = moteur.effets.iterator()
        while (it.hasNext()) {
            val f = it.next()
            val age = (now - f.t0) / 1000.0
            if (age < 0) continue
            if (age > 4.0) { it.remove(); continue }
            if (f.genre == "vague") vague(cv, f, age, niv) else if (f.genre == "detache") detache(cv, f, age) else if (f.genre == "saisie") saisie(cv, f, age)
        }
    }

    /** Fenêtre attrapée par un appui long : un anneau se resserre autour du doigt. */
    private fun saisie(cv: Canvas, f: Effet, age: Double) {
        if (age > 0.6) return
        val k = (age / 0.6).toFloat()
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.2f; p.color = Color.argb(((1 - k) * 230).toInt().coerceIn(0, 255), 242, 181, 68)
        cv.drawCircle(f.x.toFloat(), f.y.toFloat(), 26f - 16f * k, p)
        p.style = Paint.Style.FILL
    }

    /** Vague d'intégration : une lueur à l'endroit de la fusion, puis des ronds qui traversent tout le mur. */
    private fun vague(cv: Canvas, f: Effet, age: Double, niv: Int) {
        val dur = 3.6
        if (age > dur) return
        val x = f.x.toFloat(); val y = f.y.toFloat()
        val k = (age / dur).toFloat()
        if (age < 0.8) {
            val a = ((1 - age / 0.8) * 160).toInt().coerceIn(0, 255)
            val rr = 40f + (age * 70).toFloat()
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(x, y, rr, intArrayOf(Color.argb(a, 210, 248, 255), Color.argb(0, 210, 248, 255)), null, Shader.TileMode.CLAMP)
            cv.drawCircle(x, y, rr, p)
            p.shader = null
        }
        p.style = Paint.Style.STROKE
        val rayon = (age * 190.0).toFloat()
        for (i in 0 until (if (niv >= 1) 1 else 3)) {
            val r = rayon - i * 22f
            if (r <= 0f) continue
            p.color = Color.argb(((1 - k) * (230 - i * 60)).toInt().coerceIn(0, 255), 190, 240, 255)
            p.strokeWidth = 7f - i * 2f
            cv.drawCircle(x, y, r, p)
        }
        p.style = Paint.Style.FILL
    }

    /** Détachement doux : la bulle s'étire, un goulot se forme, puis elle se sépare en deux gouttes qui s'arrondissent. */
    private fun detache(cv: Canvas, f: Effet, age: Double) {
        val dur = 1.8
        if (age > dur) return
        val k = (age / dur).toFloat()
        val x = f.x.toFloat(); val y = f.y.toFloat()
        val dx = if (f.vx != 0.0 || f.vy != 0.0) f.vx.toFloat() else 1f; val dy = f.vy.toFloat()
        val n = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(0.001f)
        val ux = dx / n; val uy = dy / n
        val r = 16f
        val ecart = k * 46f
        val a = ((1 - k) * 170).toInt().coerceIn(0, 255)
        p.style = Paint.Style.FILL
        p.color = Color.argb(a, 170, 225, 255)
        val r1 = r * (1f - 0.3f * k); val r2 = r * (0.7f + 0.2f * k)
        cv.drawCircle(x, y, r1, p)
        cv.drawCircle(x + ux * ecart, y + uy * ecart, r2, p)
        if (k < 0.75f) {   // le goulot entre les deux gouttes s'amincit
            val e = r * 0.9f * (1f - k / 0.75f)
            chemin.reset()
            chemin.moveTo(x - uy * e, y + ux * e)
            chemin.lineTo(x + ux * ecart - uy * e * 0.5f, y + uy * ecart + ux * e * 0.5f)
            chemin.lineTo(x + ux * ecart + uy * e * 0.5f, y + uy * ecart - ux * e * 0.5f)
            chemin.lineTo(x + uy * e, y - ux * e)
            chemin.close()
            cv.drawPath(chemin, p)
        }
    }

    /** Les tablettes qui attendent : des bulles d'eau, plus étirées quand la tablette est loin du chef. */
    private fun bulles(cv: Canvas, niv: Int) {
        val t = moteur.maintenant()
        val bx = moteur.boite()
        for (e in moteur.plan) {
            if (!e.detache || !e.connecte) continue
            val rb = e.rayonBulle().toFloat()
            val ph = (e.id.hashCode() % 100) / 15.0
            val cx = (e.cx + Math.sin(t / 900.0 + ph) * 2.0).toFloat(); val cy = (e.cy + Math.cos(t / 1100.0 + ph) * 2.5).toFloat()
            val loin = (100 - e.proximite).coerceIn(0, 100) / 100f
            val s = 1f + loin * 0.8f
            val ang = Math.toDegrees(Math.atan2((bx[1] + bx[3]) / 2 - cy, (bx[0] + bx[2]) / 2 - cx)).toFloat()
            cv.save()
            cv.translate(cx, cy); cv.rotate(ang); cv.scale(s, 1f / Math.sqrt(s.toDouble()).toFloat())
            p.style = Paint.Style.FILL
            if (niv >= 1) { p.color = Color.argb(110, 160, 225, 255); cv.drawCircle(0f, 0f, rb, p) }
            else {
                p.shader = RadialGradient(0f, 0f, rb, intArrayOf(Color.argb(25, 170, 230, 255), Color.argb(80, 150, 220, 255), Color.argb(170, 215, 245, 255)), floatArrayOf(0f, 0.72f, 1f), Shader.TileMode.CLAMP)
                cv.drawCircle(0f, 0f, rb, p)
                p.shader = null
                p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f; p.color = Color.argb(200, 235, 252, 255)
                cv.drawCircle(0f, 0f, rb, p)
                p.color = Color.argb(190, 255, 255, 255); p.strokeWidth = 1.6f
                r.set(-rb * 0.62f, -rb * 0.62f, rb * 0.62f, rb * 0.62f)
                cv.drawArc(r, 200f, 60f, false, p)
                p.style = Paint.Style.FILL
            }
            cv.restore()
            ecrire(cv, e.nom, cx, cy + 1.5f, 5.2f, Color.WHITE, Paint.Align.CENTER, rb * 1.7f)
            ecrire(cv, "glisse-moi dans le mur", cx, cy + rb + 7f, 4.2f, Color.argb(200, 230, 250, 255), Paint.Align.CENTER)
        }
    }

    // ----- fond vivant -----

    private fun fond(cv: Canvas, b: DoubleArray, vivant: Boolean) {
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, b[1].toFloat(), 0f, b[3].toFloat(), Color.parseColor("#0B4A6F"), Color.parseColor("#031521"), Shader.TileMode.CLAMP)
        cv.drawRect(b[0].toFloat() - 400f, b[1].toFloat() - 400f, b[2].toFloat() + 400f, b[3].toFloat() + 400f, p)
        p.shader = null
        if (!vivant) return
        moteur.avancerEco()
        val sim = moteur.sim ?: return
        val t = moteur.maintenant()
        val w = b[2] - b[0]; val h = b[3] - b[1]
        p.color = Color.argb(70, 200, 240, 255)
        for (i in 0 until 26) {
            val fx = ((i * 7919) % 97) / 97.0
            val vit = 6.0 + (i * 13 % 11)
            val y = b[3] - ((t / 1000.0 * vit + i * h / 26.0 * 3) % h)
            val x = b[0] + fx * w + Math.sin(t / 900.0 + i) * 4
            cv.drawCircle(x.toFloat(), y.toFloat(), 1.2f + (i % 4), p)
        }
        p.style = Paint.Style.STROKE
        for (o in sim.etat.ondes) {
            val age = (sim.etat.pas - o.pasDebut) / 150f
            p.strokeWidth = 1.6f
            p.color = Color.argb(((1f - age) * 200).toInt().coerceIn(0, 255), 180, 235, 255)
            cv.drawCircle(o.x.toFloat(), o.y.toFloat(), 8f + age * 140f, p)
        }
        p.style = Paint.Style.FILL
        for (o in sim.etat.objets) {
            p.color = Color.argb(60, 255, 220, 120); cv.drawCircle(o.x.toFloat(), o.y.toFloat(), 14f, p)
            p.color = Color.argb(140, 255, 220, 120); cv.drawCircle(o.x.toFloat(), o.y.toFloat(), 8f, p)
            p.color = Color.WHITE; cv.drawCircle(o.x.toFloat(), o.y.toFloat(), 3.5f, p)
        }
        for (f in sim.etat.poissons) {
            cv.save()
            cv.translate(f.x.toFloat(), f.y.toFloat())
            cv.rotate(Math.toDegrees(f.cap).toFloat())
            val l = f.taille.toFloat()
            p.color = palette[f.teinte % palette.size]
            val bat = Math.sin(f.bat).toFloat() * l * 0.18f
            chemin.reset()
            chemin.moveTo(-l * 0.35f, 0f)
            chemin.lineTo(-l * 0.72f, -l * 0.28f + bat)
            chemin.lineTo(-l * 0.72f, l * 0.28f + bat)
            chemin.close()
            cv.drawPath(chemin, p)
            r.set(-l * 0.5f, -l * 0.22f, l * 0.5f, l * 0.22f)
            cv.drawOval(r, p)
            p.color = Color.argb(90, 255, 255, 255)
            r.set(-l * 0.3f, -l * 0.16f, l * 0.35f, 0f)
            cv.drawOval(r, p)
            p.color = Color.WHITE; cv.drawCircle(l * 0.28f, -l * 0.05f, l * 0.07f, p)
            p.color = Color.BLACK; cv.drawCircle(l * 0.30f, -l * 0.05f, l * 0.035f, p)
            cv.restore()
        }
    }

    // ----- fenêtres -----

    private fun ecrire(cv: Canvas, t: String, x: Float, y: Float, taille: Float, couleur: Int, align: Paint.Align = Paint.Align.LEFT, max: Float = 0f) {
        texte.textSize = taille
        texte.color = couleur
        texte.textAlign = align
        var s = t
        if (max > 0f && texte.measureText(s) > max) {
            while (s.length > 1 && texte.measureText(s + "…") > max) s = s.dropLast(1)
            s += "…"
        }
        cv.drawText(s, x, y, texte)
        texte.textAlign = Paint.Align.CENTER
    }

    private fun fenetre(cv: Canvas, f: Fenetre, b: Bureau, box: DoubleArray) {
        val x = f.x.toFloat(); val y = f.y.toFloat(); val w = f.w.toFloat(); val h = f.h.toFloat()
        val haut = f.z == b.zMax()
        val barre = MurBureau.BARRE.toFloat()
        p.style = Paint.Style.FILL
        if (f.type == "appli") {
            // fond noir, avec un trou à l'endroit où l'image de l'appli apparaît (elle est dessinée sous cette vue)
            p.color = Color.BLACK
            cv.save()
            trouA?.let { cv.clipRect(RectF(it[0].toFloat(), it[1].toFloat(), it[2].toFloat(), it[3].toFloat()), Region.Op.DIFFERENCE) }
            r.set(x, y, x + w, y + h)
            cv.drawRoundRect(r, 3f, 3f, p)
            cv.restore()
        } else if (f.type != "video") {
            p.color = if (f.type == "photos" || f.type == "musique" || f.type == "flux") Color.BLACK else cPanneau
            r.set(x, y, x + w, y + h)
            cv.drawRoundRect(r, 3f, 3f, p)
        } else {
            p.color = Color.BLACK
            r.set(x, y + barre, x + w, y + h)
            cv.drawRect(r, p)
        }
        cv.save()
        r.set(x, y, x + w, y + h)
        cv.clipRect(r)
        val c = f.corps()
        when (f.type) {
            "accueil" -> accueil(cv, f)
            "nav" -> navigateur(cv, f)
            "photos" -> photos(cv, f, c)
            "flux" -> fluxPc(cv, f, c)
            "appli" -> appli(cv, f, c)
            "applis" -> navigateur(cv, f)
            "musique" -> musique(cv, f, c)
            "horloge" -> {
                val d = java.util.Date()
                ecrire(cv, java.text.SimpleDateFormat("HH:mm", java.util.Locale.FRANCE).format(d), x + w / 2, y + barre + h * 0.5f, h * 0.42f, Color.WHITE, Paint.Align.CENTER)
            }
            "aide" -> aide(cv, f)
        }
        cv.restore()
        // barre de titre
        p.style = Paint.Style.FILL
        p.color = if (haut) Color.parseColor("#3A4A70") else cBarre
        r.set(x, y, x + w, y + barre)
        cv.drawRoundRect(r, 3f, 3f, p)
        var titre = f.titre
        if (f.type == "video" || f.type == "musique") titre += if (f.lecture) "" else "  (pause)"
        ecrire(cv, titre, x + 4f, y + 7.6f, 5.6f, Color.WHITE, Paint.Align.LEFT, w - 3f * barre - 6f)
        val bx = x + w
        // fermer : une croix
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.1f; p.color = Color.parseColor("#EB5757"); p.strokeCap = Paint.Cap.ROUND
        val cx = bx - 5.5f; val cy = y + 5.5f
        cv.drawLine(cx - 2.6f, cy - 2.6f, cx + 2.6f, cy + 2.6f, p); cv.drawLine(cx - 2.6f, cy + 2.6f, cx + 2.6f, cy - 2.6f, p)
        if (f.redimensionnable) {
            // plein mur : un carré
            p.color = Color.WHITE
            r.set(bx - 16.5f, y + 3f, bx - 11.5f, y + 8f)
            cv.drawRect(r, p)
        }
        if (f.type == "accueil") ecrire(cv, "?", bx - 3f * barre + 5.5f, y + 8f, 6.5f, cOr, Paint.Align.CENTER)
        // poignée de redimensionnement
        if (f.redimensionnable) {
            p.style = Paint.Style.FILL; p.color = Color.argb(200, 242, 181, 68)
            chemin.reset()
            chemin.moveTo(x + w - 1f, y + h - 11f); chemin.lineTo(x + w - 1f, y + h - 1f); chemin.lineTo(x + w - 11f, y + h - 1f); chemin.close()
            cv.drawPath(chemin, p)
        }
        p.style = Paint.Style.STROKE; p.strokeWidth = if (haut) 0.9f else 0.5f; p.color = if (haut) cOr else Color.argb(120, 255, 255, 255)
        r.set(x, y, x + w, y + h)
        cv.drawRoundRect(r, 3f, 3f, p)
        p.style = Paint.Style.FILL
    }

    /** Texte d'attente tant que l'image de l'appli n'est pas là (une fois là, elle est affichée par la vue vidéo placée dessous). */
    private fun appli(cv: Canvas, f: Fenetre, c: DoubleArray) {
        if (trouA != null) return
        val l = lecteurA
        val t = if (l == null || !l.enLigne) "Connexion à l'appli…" else "L'appli démarre…"
        ecrire(cv, t, ((c[0] + c[2]) / 2).toFloat(), ((c[1] + c[3]) / 2).toFloat(), 6f, Color.WHITE, Paint.Align.CENTER)
        if (moteur.estChef && f.hote == moteur.monId) ecrire(cv, "Sur cette tablette, l'appli s'ouvre en plein écran.", ((c[0] + c[2]) / 2).toFloat(), ((c[1] + c[3]) / 2).toFloat() + 9f, 4.4f, Color.argb(190, 255, 255, 255), Paint.Align.CENTER)
    }

    private fun accueil(cv: Canvas, f: Fenetre) {
        val b = moteur.bureau
        for (i in MurBureau.TUILES.indices) {
            val q = MurBureau.rectTuile(f, i)
            p.style = Paint.Style.FILL
            p.color = if (i == 6) Color.parseColor("#3A3220") else Color.parseColor("#2A3550")
            r.set(q[0].toFloat(), q[1].toFloat(), q[2].toFloat(), q[3].toFloat())
            cv.drawRoundRect(r, 4f, 4f, p)
            val nom = MurBureau.TUILES[i]
            val sous = if (i == 3) (if (b?.fond == true) "allumé" else "éteint") else ""
            val cx = ((q[0] + q[2]) / 2).toFloat(); val cy = ((q[1] + q[3]) / 2).toFloat()
            ecrire(cv, nom, cx, cy + (if (sous.isEmpty()) 2.2f else -0.5f), 6.0f, if (i == 6) cOr else Color.WHITE, Paint.Align.CENTER, (q[2] - q[0]).toFloat() - 4f)
            if (sous.isNotEmpty()) ecrire(cv, sous, cx, cy + 6f, 4.6f, Color.parseColor("#9AA4B5"), Paint.Align.CENTER)
        }
    }

    private fun navigateur(cv: Canvas, f: Fenetre) {
        val c = f.corps()
        val x0 = c[0].toFloat(); val x1 = c[2].toFloat(); val y0 = c[1].toFloat(); val y1 = c[3].toFloat()
        ecrire(cv, if (f.type == "applis") "Touche l'appli à ouvrir" else if (f.chemin.isEmpty()) "Disques et dossiers du PC" else "‹ Retour", x0 + 4f, y0 + 8.4f, 5.6f, cOr, Paint.Align.LEFT, x1 - x0 - 8f)
        val par = MurBureau.lignesParPage(f)
        if (f.attente) ecrire(cv, "Chargement…", (x0 + x1) / 2, (y0 + y1) / 2, 6.5f, Color.WHITE, Paint.Align.CENTER)
        else if (f.entrees.isEmpty()) ecrire(cv, if (f.info.isNotEmpty()) f.info else "Rien ici.", (x0 + x1) / 2, (y0 + y1) / 2, 6f, Color.parseColor("#9AA4B5"), Paint.Align.CENTER, x1 - x0 - 10f)
        for (k in 0 until par) {
            val i = f.page * par + k
            if (i >= f.entrees.size) break
            val e = f.entrees[i]
            val ry = y0 + MurBureau.ENTETE.toFloat() + k * MurBureau.RANGEE.toFloat()
            p.style = Paint.Style.FILL
            p.color = if (k % 2 == 0) Color.argb(60, 255, 255, 255) else Color.argb(25, 255, 255, 255)
            r.set(x0 + 2f, ry + 0.6f, x1 - 2f, ry + MurBureau.RANGEE.toFloat() - 0.6f)
            cv.drawRoundRect(r, 2f, 2f, p)
            ecrire(cv, (if (e.dossier) "› " else "") + e.nom, x0 + 5f, ry + 8.2f, 5.6f, if (e.dossier) cOr else Color.WHITE, Paint.Align.LEFT, x1 - x0 - 10f)
        }
        val pages = Math.max(1, (f.entrees.size + par - 1) / par)
        ecrire(cv, "Précédent", x0 + 4f, y1 - 3.6f, 5.2f, Color.WHITE, Paint.Align.LEFT)
        ecrire(cv, "Suivant", x1 - 4f, y1 - 3.6f, 5.2f, Color.WHITE, Paint.Align.RIGHT)
        ecrire(cv, (f.page + 1).toString() + " / " + pages, (x0 + x1) / 2, y1 - 3.6f, 5.2f, Color.parseColor("#9AA4B5"), Paint.Align.CENTER)
    }

    private fun aide(cv: Canvas, f: Fenetre) {
        val l = listOf("Un seul bureau sur tous les écrans (Entiti).", "Touche et fais glisser une fenêtre : elle passe d'un écran à l'autre.", "Le carré de la barre met la fenêtre sur tout le mur ;", "le coin doré en bas à droite l'agrandit.", "Touche le fond : des remous. Lance du doigt : un objet.", "« Séparer » : chaque tablette redevient indépendante.")
        for ((i, t) in l.withIndex()) ecrire(cv, t, f.x.toFloat() + 5f, f.y.toFloat() + MurBureau.BARRE.toFloat() + 10f + i * 9f, 5f, Color.WHITE, Paint.Align.LEFT, f.w.toFloat() - 10f)
    }

    private fun photos(cv: Canvas, f: Fenetre, c: DoubleArray) {
        val bm = cur ?: run { ecrire(cv, if (echecIdx >= 0 && echecIdx == curIdx) "Image illisible, nouvel essai…" else "Chargement des photos…", ((c[0] + c[2]) / 2).toFloat(), ((c[1] + c[3]) / 2).toFloat(), 6f, Color.WHITE, Paint.Align.CENTER); return }
        fun zone(m: Bitmap): RectF {
            val q = MurGeo.contenu(c, m.width.toDouble() / m.height, f.remplir)
            return RectF(q[0].toFloat(), q[1].toFloat(), q[2].toFloat(), q[3].toFloat())
        }
        cv.save()
        cv.clipRect(RectF(c[0].toFloat(), c[1].toFloat(), c[2].toFloat(), c[3].toFloat()))
        p.isFilterBitmap = true
        val dt = System.currentTimeMillis() - tChange
        val pr = prev
        if (pr != null && dt < 900) {
            p.alpha = 255; cv.drawBitmap(pr, null, zone(pr), p)
            p.alpha = (255 * dt / 900).toInt().coerceIn(0, 255)
        } else p.alpha = 255
        cv.drawBitmap(bm, null, zone(bm), p)
        p.alpha = 255
        cv.restore()
    }

    private fun musique(cv: Canvas, f: Fenetre, c: DoubleArray) {
        val n = lisse.size
        val now = moteur.maintenant()
        val recu = moteur.spectre
        val frais = recu != null && recu.size >= n && now - moteur.spectreT < 900
        val src = if (frais) recu!! else if (f.lecture && now >= f.t0) SpectreSimule.bandes(now, n) else FloatArray(n) { 0.03f }
        for (i in 0 until n) lisse[i] += (src[i] - lisse[i]) * 0.35f
        val w = (c[2] - c[0]).toFloat(); val h = (c[3] - c[1]).toFloat()
        p.shader = null
        p.style = Paint.Style.FILL
        val pas = w / n
        val hsv = FloatArray(3)
        for (i in 0 until n) {
            hsv[0] = 200f + 160f * i / n; hsv[1] = 0.75f; hsv[2] = 1f
            p.color = Color.HSVToColor(hsv)
            val hh = (h * 0.9f * lisse[i]).coerceAtLeast(2f)
            val x = c[0].toFloat() + i * pas
            r.set(x + pas * 0.12f, c[3].toFloat() - hh, x + pas * 0.88f, c[3].toFloat())
            cv.drawRoundRect(r, pas * 0.2f, pas * 0.2f, p)
        }
    }

    // ---------- toucher : transmis au chef, qui tient l'état unique du bureau ----------

    private var pincement = false
    private var pDist0 = 0.0
    private var pEchelle0 = 1.0
    private var dernierZoom = 0L
    private var pAx = 0.0
    private var pAy = 0.0

    /** Pixel de cette tablette -> point physique du mur (mm), puis -> point du mur après le zoom partagé. */
    private fun versMurZoome(moi: EcranMur, px: Double, py: Double): DoubleArray {
        val a = MurGeo.versMur(moi, px, py)
        if (moteur.zoom >= 0.999) return a
        return VueMur.versMur(moteur.boite(), moteur.zoom, moteur.zoomCentre(), a[0], a[1])
    }

    private var bandeCours = false
    private var dernierDoigts = 0

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val moi = moteur.moi()
        val am = e.actionMasked
        if (am == MotionEvent.ACTION_DOWN || am == MotionEvent.ACTION_POINTER_DOWN || am == MotionEvent.ACTION_UP || am == MotionEvent.ACTION_CANCEL || am == MotionEvent.ACTION_POINTER_UP) {
            Log.i("EntitiGeste", "doigt : " + MotionEvent.actionToString(am) + ", " + e.pointerCount + " doigt(s) sur " + (moi?.nom ?: "tablette absente du plan") + " (" + (if (moteur.estChef) "chef" else "écran en plus") + ")")
        }
        if (moi == null) return true
        // zone abîmée : un doigt qui commence dans la bande basse est ignoré en entier
        if (am == MotionEvent.ACTION_DOWN) {
            val f = ZoneAbimee.fraction(context)
            bandeCours = f > 0f && e.y > height * (1f - f)
            if (bandeCours) Log.i("EntitiGeste", "doigt ignoré : zone abîmée")
        }
        if (bandeCours) { if (am == MotionEvent.ACTION_UP || am == MotionEvent.ACTION_CANCEL) bandeCours = false; return true }
        // pincement à deux doigts : zoom du mur ; le premier doigt est annulé sans rien déclencher
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN && e.pointerCount == 2) {
            if (!pincement) {
                pincement = true
                val a = MurGeo.versMur(moi, e.getX(0).toDouble(), e.getY(0).toDouble()); val b = MurGeo.versMur(moi, e.getX(1).toDouble(), e.getY(1).toDouble())
                pDist0 = Math.max(1.0, Math.hypot(a[0] - b[0], a[1] - b[1])); pEchelle0 = moteur.zoom
                Log.i("EntitiZoom", "pincement commencé sur " + moi.nom + " (" + (if (moteur.estChef) "chef" else "écran en plus") + "), échelle " + pEchelle0 + ", minimum " + moteur.zoomMin())
                val ac = moi.actif(); pAx = (ac[0] + ac[2]) / 2; pAy = (ac[1] + ac[3]) / 2
                Mur.envoyerPointeur(JSONObject().put("t", "toucher").put("k", "c").put("x", 0.0).put("y", 0.0), moteur.monId)
            }
            return true
        }
        if (pincement) {
            if (e.actionMasked == MotionEvent.ACTION_MOVE && e.pointerCount >= 2) {
                val t = System.currentTimeMillis()
                moteur.zoomLocalJusqua = t + 400
                if (t - dernierZoom > 40) {
                    dernierZoom = t
                    val a = MurGeo.versMur(moi, e.getX(0).toDouble(), e.getY(0).toDouble()); val b = MurGeo.versMur(moi, e.getX(1).toDouble(), e.getY(1).toDouble())
                    val d = Math.max(1.0, Math.hypot(a[0] - b[0], a[1] - b[1]))
                    val ns = VueMur.aimanter((pEchelle0 * d / pDist0).coerceIn(moteur.zoomMin(), 1.0))
                    // retour immédiat : le contenu suit les doigts tout de suite, avant la réponse du chef
                    moteur.zoom = ns; moteur.zoomAx = pAx; moteur.zoomAy = pAy
                    moteur.surGeom?.invoke()
                    Log.i("EntitiZoom", "pincement : échelle " + String.format("%.2f", ns) + " (envoyée au chef)")
                    val m = JSONObject().put("t", "zoom").put("s", ns).put("ax", pAx).put("ay", pAy)
                    val ch = Mur.chef
                    if (ch != null) ch.fixerZoom(ns, pAx, pAy) else Mur.client?.envoyer(m)
                }
            }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                pincement = false
                // fin du geste : la valeur finale part en message sûr, et les réponses du chef reprennent la main (tout le monde au même point)
                moteur.zoomLocalJusqua = 0L
                Log.i("EntitiZoom", "pincement fini, échelle " + String.format("%.2f", moteur.zoom) + " (envoi final au chef)")
                val m = JSONObject().put("t", "zoom").put("s", moteur.zoom).put("ax", pAx).put("ay", pAy).put("f", true)
                val ch = Mur.chef
                if (ch != null) ch.fixerZoom(moteur.zoom, pAx, pAy) else Mur.client?.envoyer(m)
            }
            return true
        }
        val k = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> "d"
            MotionEvent.ACTION_MOVE -> "m"
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> "u"
            else -> return true
        }
        val t = System.currentTimeMillis()
        if (k == "m") { if (t - dernierMouvement < 20) return true; dernierMouvement = t }
        val a = versMurZoome(moi, e.x.toDouble(), e.y.toDouble())
        val ph = MurGeo.versMur(moi, e.x.toDouble(), e.y.toDouble())
        Mur.envoyerPointeur(JSONObject().put("t", "toucher").put("k", k).put("x", a[0]).put("y", a[1]).put("ts", e.eventTime)
            .put("px", ph[0]).put("py", ph[1]).put("lx", ph[0] - moi.cx).put("ly", ph[1] - moi.cy), moteur.monId)
        return true
    }
}
