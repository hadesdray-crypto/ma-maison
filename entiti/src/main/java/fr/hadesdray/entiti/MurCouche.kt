package fr.hadesdray.entiti

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Sur le chef : le grand écran vu de cette tablette, avec une petite pastille « Commandes » qui ouvre la barre
 * (pause, avancer, identifier, séparer, arrêter, retour à Ma Maison). Un toucher ailleurs agit sur le grand écran.
 */
class MurCouche(private val ctx: Context, val moteur: MurMoteur, private val fermer: () -> Unit) : FrameLayout(ctx) {
    private val ui = Handler(Looper.getMainLooper())
    private val vue = MurVue(ctx, moteur)
    private val barre = LinearLayout(ctx)
    private val etat = TextView(ctx)
    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private var ouverte = false
    private val bPause: TextView
    private val rangeeVideo = LinearLayout(ctx)
    private val rangeePhoto = LinearLayout(ctx)

    private fun fond(c: Int, r: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(r).toFloat() }

    private fun bouton(p: LinearLayout, t: String, a: () -> Unit): TextView {
        val b = TextView(ctx)
        b.text = t
        b.setTextColor(Color.parseColor("#1A1A1A"))
        b.textSize = 16f
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        b.gravity = Gravity.CENTER
        b.setPadding(dp(14), dp(10), dp(14), dp(10))
        b.background = fond(Color.parseColor("#F2B544"), 14)
        b.setOnClickListener { a(); majTextes() }
        val lp = LinearLayout.LayoutParams(-2, -2)
        lp.setMargins(dp(4), dp(4), dp(4), dp(4))
        p.addView(b, lp)
        return b
    }

    init {
        addView(vue, LayoutParams(-1, -1))
        barre.orientation = LinearLayout.VERTICAL
        barre.setPadding(dp(10), dp(8), dp(10), dp(8))
        barre.background = fond(Color.argb(225, 14, 18, 28), 18)
        etat.setTextColor(Color.WHITE)
        etat.textSize = 15f
        etat.setPadding(dp(6), 0, dp(6), dp(4))
        barre.addView(etat)
        rangeeVideo.orientation = LinearLayout.HORIZONTAL
        bPause = bouton(rangeeVideo, "Pause") { Mur.chef?.basculerPause() }
        bouton(rangeeVideo, "−10 s") { Mur.chef?.deplacerLecture(-10000) }
        bouton(rangeeVideo, "+10 s") { Mur.chef?.deplacerLecture(10000) }
        rangeeVideo.visibility = View.GONE
        barre.addView(rangeeVideo)
        rangeePhoto.orientation = LinearLayout.HORIZONTAL
        bouton(rangeePhoto, "Photo précédente") { Mur.chef?.photoSuivante(-1) }
        bouton(rangeePhoto, "Photo suivante") { Mur.chef?.photoSuivante(1) }
        rangeePhoto.visibility = View.GONE
        barre.addView(rangeePhoto)
        val gen = LinearLayout(ctx)
        gen.orientation = LinearLayout.HORIZONTAL
        bouton(gen, "Identifier les écrans") { Mur.chef?.identifier() }
        bouton(gen, "Séparer") { Mur.chef?.fixerMode("separer") }
        bouton(gen, "Fermer les médias") { Mur.chef?.fermerMedias() }
        bouton(gen, "Ouvrir l'accueil du bureau") { Mur.chef?.ouvrirFenetre("accueil") }
        bouton(gen, "Bureau neuf") { Mur.chef?.reinitialiserBureau() }
        bouton(gen, "Retour à Entiti") { fermer() }
        barre.addView(gen)
        val lp = LayoutParams(-2, -2)
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.bottomMargin = dp(16)
        barre.visibility = View.GONE
        addView(barre, lp)
        // bouton rond « ≡ » toujours visible : un toucher ouvre les commandes, un appui long ouvre le menu d'Entiti
        val menu = TextView(ctx)
        menu.text = "≡"
        menu.setTextColor(Color.WHITE)
        menu.textSize = 26f
        menu.gravity = Gravity.CENTER
        menu.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(120, 20, 24, 34)); setStroke(dp(1), Color.argb(150, 255, 255, 255)) }
        menu.contentDescription = "Menu d'Entiti : toucher pour les commandes, appui long pour le menu"
        menu.setOnClickListener { ouverte = !ouverte; barre.visibility = if (ouverte) View.VISIBLE else View.GONE; majTextes() }
        menu.setOnLongClickListener { fermer(); true }
        val lp2 = LayoutParams(dp(52), dp(52))
        lp2.gravity = Gravity.TOP or Gravity.END
        lp2.setMargins(dp(8), dp(8), dp(8), dp(8))
        addView(menu, lp2)
        val aide = TextView(ctx)
        aide.text = "≡ : toucher pour les commandes, appui long pour le menu d'Entiti"
        aide.setTextColor(Color.WHITE)
        aide.textSize = 13f
        aide.setPadding(dp(10), dp(6), dp(10), dp(6))
        aide.background = fond(Color.argb(150, 20, 24, 34), 12)
        val lp3 = LayoutParams(-2, -2)
        lp3.gravity = Gravity.TOP or Gravity.END
        lp3.setMargins(dp(8), dp(66), dp(8), dp(8))
        addView(aide, lp3)
        ui.postDelayed({ aide.visibility = View.GONE }, 8000)
    }

    private val tic = object : Runnable { override fun run() { majTextes(); ui.postDelayed(this, 500) } }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); ui.post(tic) }
    override fun onDetachedFromWindow() { ui.removeCallbacks(tic); super.onDetachedFromWindow() }

    private fun mmss(ms: Long): String { val s = ms / 1000; return String.format("%d:%02d", s / 60, s % 60) }

    fun majTextes() {
        val ch = Mur.chef ?: return
        val bu = ch.bureau
        val k = ch.typeMedia()
        rangeeVideo.visibility = if (k == "video" || k == "musique") View.VISIBLE else View.GONE
        rangeePhoto.visibility = if (bu?.parType("photos") != null) View.VISIBLE else View.GONE
        bPause.text = if (ch.enLecture()) "Pause" else "Reprendre"
        if (!ouverte) return
        val nb = ch.plan.count { it.connecte }
        etat.text = when (k) {
            "video" -> ch.titreMedia() + "  " + mmss(ch.posActuelle()) + (if (vue.duree() > 0) " / " + mmss(vue.duree()) else "")
            "musique" -> ch.titreMedia() + "  " + mmss(ch.posActuelle()) + "  (" + (if (vue.spectreReel()) "visualisation réelle" else "visualisation simulée") + ")"
            else -> "Bureau partagé : " + (bu?.fenetres?.size ?: 0) + " fenêtre(s)"
        } + "\n$nb écran(s) connecté(s) — touche n'importe quel écran pour agir"
    }
}

/** Plan de placement : chaque tablette est un rectangle à sa taille réelle ; on le déplace du doigt. */
class MurPlanVue(ctx: Context, private val chef: MurChef, private val surChoix: (String?) -> Unit) : View(ctx) {
    var choisi: String? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val r = RectF()
    private val chemin = Path()
    private var echelle = 1.0
    private var ox = 0.0
    private var oy = 0.0
    private var glisse: String? = null
    private var dx = 0.0
    private var dy = 0.0
    private var dernierEnvoi = 0L
    private val ui = Handler(Looper.getMainLooper())

    private fun calculer() {
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        for (e in chef.plan) { if (e.detache) continue; val a = e.externe(chef.marge); x0 = Math.min(x0, a[0]); y0 = Math.min(y0, a[1]); x1 = Math.max(x1, a[2]); y1 = Math.max(y1, a[3]) }
        val w = Math.max(60.0, x1 - x0); val h = Math.max(40.0, y1 - y0)
        // marge de manœuvre pour pouvoir déplacer : la zone est élargie
        val ew = w * 1.6; val eh = h * 1.7
        echelle = Math.min(width / ew, height / eh)
        ox = width / 2.0 - (x0 + w / 2) * echelle
        oy = height / 2.0 - (y0 + h / 2) * echelle
    }

    private fun px(x: Double) = (x * echelle + ox).toFloat()
    private fun py(y: Double) = (y * echelle + oy).toFloat()

    override fun onDraw(cv: Canvas) {
        calculer()
        cv.drawColor(Color.parseColor("#0E121B"))
        p.style = Paint.Style.FILL
        for ((i, e) in chef.plan.withIndex()) {
            if (e.detache) {
                // bulle en attente : un rond d'eau au bord du plan
                val cx = px(e.cx); val cy = py(e.cy); val rr = (e.rayonBulle() * echelle).toFloat()
                p.color = if (e.id == choisi) Color.parseColor("#F2B544") else Color.parseColor("#6FA8FF")
                p.alpha = 150
                cv.drawCircle(cx, cy, rr, p)
                p.alpha = 255
                txt.color = Color.WHITE; txt.textSize = 22f
                cv.drawText((i + 1).toString() + " " + e.nom, cx, cy + 8f, txt)
                continue
            }
            val ex = e.externe(chef.marge); val ac = e.actif()
            val sel = e.id == choisi
            r.set(px(ex[0]), py(ex[1]), px(ex[2]), py(ex[3]))
            p.color = if (sel) Color.parseColor("#F2B544") else Color.parseColor("#3A4256")
            cv.drawRoundRect(r, 10f, 10f, p)
            r.set(px(ac[0]), py(ac[1]), px(ac[2]), py(ac[3]))
            p.color = if (e.connecte) Color.parseColor("#143A52") else Color.parseColor("#2A2F3A")
            cv.drawRect(r, p)
            // petite flèche : le haut de la tablette
            val cx = (r.left + r.right) / 2; val cy = (r.top + r.bottom) / 2
            val ang = Math.toRadians(e.rot - 90.0)
            val rayon = Math.min(r.width(), r.height()) * 0.42f
            val ax = cx + Math.cos(ang).toFloat() * rayon; val ay = cy + Math.sin(ang).toFloat() * rayon
            p.color = Color.parseColor("#6FCF97")
            chemin.reset()
            chemin.moveTo(ax, ay)
            chemin.lineTo(ax + Math.cos(ang + 2.6).toFloat() * 14f, ay + Math.sin(ang + 2.6).toFloat() * 14f)
            chemin.lineTo(ax + Math.cos(ang - 2.6).toFloat() * 14f, ay + Math.sin(ang - 2.6).toFloat() * 14f)
            chemin.close()
            cv.drawPath(chemin, p)
            txt.color = Color.WHITE
            txt.textSize = Math.min(r.width(), r.height()) * 0.45f
            cv.drawText((i + 1).toString(), cx, cy + txt.textSize * 0.15f, txt)
            txt.textSize = 22f
            txt.color = if (e.connecte) Color.parseColor("#6FCF97") else Color.parseColor("#EB5757")
            cv.drawText(e.nom + (if (e.connecte) "" else " (absent)") + (if (e.couche > 0) " (dessus)" else ""), cx, r.bottom - 8f, txt)
        }
    }

    private fun touche(x: Float, y: Float): EcranMur? {
        for (e in chef.plan.reversed()) {
            if (e.detache) {
                if (Math.hypot((x - px(e.cx)).toDouble(), (y - py(e.cy)).toDouble()) <= e.rayonBulle() * echelle) return e
                continue
            }
            val a = e.externe(chef.marge)
            if (x >= px(a[0]) && x <= px(a[2]) && y >= py(a[1]) && y <= py(a[3])) return e
        }
        return null
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        val mx = (ev.x - ox) / echelle; val my = (ev.y - oy) / echelle
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val e = touche(ev.x, ev.y)
                choisi = e?.id; surChoix(choisi)
                if (e != null && !e.detache) { glisse = e.id; dx = mx - e.cx; dy = my - e.cy }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val g = glisse ?: return true
                val e = chef.plan.firstOrNull { it.id == g } ?: return true
                var nx = mx - dx; var ny = my - dy
                // aimantation : les cadres extérieurs se touchent exactement quand on s'approche d'un autre écran
                val m = chef.marge
                val me = e.actif()
                val bd = e.bordsMur(m)   // bords de la tablette déplacée, côté par côté (gauche, haut, droite, bas)
                val demiL = (me[2] - me[0]) / 2; val demiH = (me[3] - me[1]) / 2
                for (o in chef.plan) {
                    if (o.id == e.id || o.detache || e.couche > 0) continue
                    val oe = o.externe(m)
                    if (Math.abs((nx - demiL - bd[0]) - oe[2]) < 9) nx = oe[2] + demiL + bd[0]
                    if (Math.abs((nx + demiL + bd[2]) - oe[0]) < 9) nx = oe[0] - demiL - bd[2]
                    if (Math.abs((ny - demiH - bd[1]) - oe[3]) < 9) ny = oe[3] + demiH + bd[1]
                    if (Math.abs((ny + demiH + bd[3]) - oe[1]) < 9) ny = oe[1] - demiH - bd[3]
                    if (Math.abs(ny - o.cy) < 6) ny = o.cy
                    if (Math.abs(nx - o.cx) < 6) nx = o.cx
                }
                chef.deplacer(g, nx, ny)
                invalidate()
                val t = System.currentTimeMillis()
                if (t - dernierEnvoi > 400) { dernierEnvoi = t; chef.diffuserPlan() }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (glisse != null) chef.diffuserPlan()
                glisse = null
            }
        }
        return true
    }
}
