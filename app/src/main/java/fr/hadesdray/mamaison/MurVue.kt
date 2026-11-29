package fr.hadesdray.mamaison

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.VelocityTracker
import android.view.View
import android.widget.FrameLayout
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * Ce qu'une tablette montre du grand écran : sa portion du contenu (vidéo, photo, écosystème, musique),
 * toujours calculée d'après le plan et l'horloge commune. Un écran qui disparaît ne gêne pas les autres.
 */
class MurVue(ctx: Context, val moteur: MurMoteur) : FrameLayout(ctx) {
    private val ui = Handler(Looper.getMainLooper())
    private val cadre = FrameLayout(ctx)
    private var tex: TextureView? = null
    var lecteur: MurLecteur? = null
        private set
    private val dessin = MurDessin(ctx, moteur)
    private var actif = false

    init {
        setBackgroundColor(Color.BLACK)
        keepScreenOn = true
        addView(cadre, LayoutParams(-1, -1))
        addView(dessin, LayoutParams(-1, -1))
    }

    private val tic = object : Runnable {
        override fun run() {
            if (!actif) return
            try { suivre() } catch (e: Throwable) { }
            ui.postDelayed(this, 200)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        actif = true
        moteur.surScene = { appliquerScene() }
        moteur.surMaj = { geometrie(); dessin.invalidate() }
        moteur.surPlan = { geometrie(); dessin.invalidate() }
        appliquerScene()
        ui.removeCallbacks(tic)
        ui.post(tic)
    }

    override fun onDetachedFromWindow() {
        actif = false
        ui.removeCallbacks(tic)
        if (moteur.surScene != null) { moteur.surScene = null; moteur.surMaj = null; moteur.surPlan = null }
        libererMedias()
        super.onDetachedFromWindow()
    }

    private fun libererMedias() {
        lecteur?.liberer(); lecteur = null
        tex?.let { cadre.removeView(it) }; tex = null
        dessin.viderPhotos()
    }

    private fun appliquerScene() {
        libererMedias()
        val s = moteur.scene
        val k = moteur.genre()
        val son = moteur.estChef || (s?.optBoolean("sonTous", false) ?: false)
        Log.i("MaisonMur", "scene " + k + " (" + (if (moteur.estChef) "chef" else "ecran") + ")")
        try {
            when (k) {
                "video" -> {
                    val t = TextureView(context)
                    t.visibility = View.INVISIBLE
                    cadre.addView(t, LayoutParams(2, 2))
                    tex = t
                    lecteur = MurLecteur(context, t) { _, _ -> post { geometrie() } }.also { it.ouvrir(s!!.optString("url"), son) }
                }
                "musique" -> if (son) {
                    lecteur = MurLecteur(context, null) { _, _ -> }.also {
                        it.ouvrir(s!!.optString("url"), true)
                        if (moteur.estChef) it.ecouterSpectre(24)
                    }
                }
                "photos" -> dessin.initPhotos()
            }
        } catch (e: Throwable) { }
        geometrie()
        dessin.invalidate()
    }

    /** Place la vidéo : cadre tourné comme la tablette, image au bon endroit et à la bonne taille réelle. */
    fun geometrie() {
        val moi = moteur.moi() ?: return
        val cp = MurGeo.cadrePx(moi)
        val lp = LayoutParams(cp[0], cp[1], Gravity.CENTER)
        cadre.layoutParams = lp
        cadre.rotation = -moi.rot.toFloat()
        val t = tex ?: return
        val l = lecteur
        if (l != null && l.largeur > 0 && l.hauteur > 0) {
            val c = MurGeo.contenu(moteur.boite(), l.largeur.toDouble() / l.hauteur, moteur.scene?.optBoolean("remplir", false) ?: false)
            val p = MurGeo.placer(moi, c)
            t.layoutParams = LayoutParams(p.largeur.toInt().coerceIn(2, 12000), p.hauteur.toInt().coerceIn(2, 12000))
            t.translationX = p.gauche.toFloat()
            t.translationY = p.haut.toFloat()
            t.visibility = View.VISIBLE
        } else t.visibility = View.INVISIBLE
    }

    private fun suivre() {
        val s = moteur.scene
        val k = moteur.genre()
        val now = moteur.maintenant()
        if (s != null && (k == "video" || k == "musique")) {
            val lecture = s.optBoolean("lecture", true)
            val t0 = s.optLong("t0")
            val att = MurSynchro.posAttendue(s.optLong("pos0"), t0, now, lecture)
            lecteur?.suivre(att, lecture, now >= t0)
            if (k == "musique" && moteur.estChef) {
                val b = lecteur?.bandes ?: (if (lecture && now >= t0) SpectreSimule.bandes(now, 24) else FloatArray(24) { 0.04f })
                Mur.chef?.spectre(b)
            }
        }
        if (k == "photos") dessin.majPhotos()
        if (!moteur.estChef && k.isEmpty()) dessin.invalidate()
    }

    fun duree(): Long = lecteur?.duree ?: 0L
    fun spectreReel(): Boolean = lecteur?.spectreReel ?: false
}

/** Dessin du mur (écosystème, photos, musique) dans le repère du grand écran, et toucher. */
class MurDessin(ctx: Context, private val moteur: MurMoteur) : View(ctx) {
    private val ui = Handler(Looper.getMainLooper())
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val texte = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val chemin = Path()
    private val r = RectF()
    private var suivi: VelocityTracker? = null
    private var x0 = 0f
    private var y0 = 0f
    private var lisse = FloatArray(24)

    // photos
    private var cur: Bitmap? = null
    private var prev: Bitmap? = null
    private var suiv: Bitmap? = null
    private var curIdx = -1
    private var suivIdx = -1
    private var tChange = 0L
    private var charge = false
    private var urls: List<String> = emptyList()

    private val palette = intArrayOf(Color.parseColor("#FF8A3D"), Color.parseColor("#F2B544"), Color.parseColor("#3FD0C9"), Color.parseColor("#F07AB8"), Color.parseColor("#8BD46A"), Color.parseColor("#6FA8FF"))

    fun initPhotos() {
        viderPhotos()
        val a = moteur.scene?.optJSONArray("urls")
        urls = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }
    }

    fun viderPhotos() { cur = null; prev = null; suiv = null; curIdx = -1; suivIdx = -1; charge = false; urls = emptyList() }

    fun majPhotos() {
        val s = moteur.scene ?: return
        val n = urls.size
        if (n == 0) return
        val idx = MurSynchro.indicePhoto(s.optLong("t0"), moteur.maintenant(), s.optLong("iv", 10000L), n)
        if (idx != curIdx) {
            if (suivIdx == idx && suiv != null) {
                prev = cur; cur = suiv; curIdx = idx; suiv = null; suivIdx = -1; tChange = System.currentTimeMillis()
            } else if (!charge) charger(idx, true)
        } else if (n > 1) {
            val nx = (idx + 1) % n
            if (suivIdx != nx && !charge) charger(nx, false)
        }
        invalidate()
    }

    private fun charger(idx: Int, courante: Boolean) {
        charge = true
        val lien = urls.getOrNull(idx) ?: run { charge = false; return }
        val moi = moteur.moi()
        val cible = if (moi == null) 1600 else {
            val b = moteur.boite()
            Math.max((b[2] - b[0]) * moi.pxParMm, (b[3] - b[1]) * moi.pxParMm).toInt().coerceIn(800, 2048)
        }
        val sceneId = moteur.sid
        thread {
            val o = Reseau.octets(lien, 20000)
            val bmp = if (o == null || o.size > 14_000_000) null else try {
                val b = BitmapFactory.Options(); b.inJustDecodeBounds = true
                BitmapFactory.decodeByteArray(o, 0, o.size, b)
                var ech = 1
                while (Math.max(b.outWidth, b.outHeight) / (ech * 2) >= cible) ech *= 2
                val b2 = BitmapFactory.Options(); b2.inSampleSize = ech; b2.inPreferredConfig = Bitmap.Config.RGB_565
                BitmapFactory.decodeByteArray(o, 0, o.size, b2)
            } catch (e: Throwable) { null }
            ui.post {
                charge = false
                if (sceneId != moteur.sid || bmp == null) return@post
                if (courante) { prev = cur; cur = bmp; curIdx = idx; tChange = System.currentTimeMillis() }
                else { suiv = bmp; suivIdx = idx }
                invalidate()
            }
        }
    }

    // ---------- dessin ----------

    override fun onDraw(cv: Canvas) {
        val moi = moteur.moi()
        val k = moteur.genre()
        if (moi == null || k == "") { attente(cv); return }
        if (k != "video") cv.drawColor(Color.BLACK)
        cv.save()
        cv.translate(width / 2f, height / 2f)
        cv.rotate(-moi.rot.toFloat())
        val e = moi.pxParMm.toFloat()
        cv.scale(e, e)
        cv.translate(-moi.cx.toFloat(), -moi.cy.toFloat())
        val b = moteur.boite()
        try {
            when (k) {
                "eco" -> eco(cv, b)
                "photos" -> photos(cv, b)
                "musique" -> musique(cv, b)
            }
        } catch (ex: Throwable) { }
        cv.restore()
        identification(cv)
        if (k == "eco" || k == "photos" || k == "musique" || System.currentTimeMillis() < moteur.identifierJusqua) postInvalidateDelayed(40)
    }

    private fun attente(cv: Canvas) {
        cv.drawColor(Color.BLACK)
        identification(cv)
        if (moteur.estChef) return
        texte.textSize = Math.min(width, height) * 0.045f
        texte.color = Color.argb(150, 255, 255, 255)
        val t = if (moteur.lie) "Connecté au chef" + (if (moteur.nomChef.isNotEmpty()) " (" + moteur.nomChef + ")" else "") + " — en attente d'un contenu…" else "En attente du chef…"
        cv.drawText(t, width / 2f, height / 2f, texte)
        postInvalidateDelayed(1000)
    }

    private fun identification(cv: Canvas) {
        if (System.currentTimeMillis() >= moteur.identifierJusqua) return
        val moi = moteur.moi() ?: return
        val n = moteur.plan.indexOfFirst { it.id == moi.id } + 1
        cv.drawColor(Color.argb(210, 10, 14, 30))
        p.style = Paint.Style.STROKE; p.strokeWidth = 14f; p.color = Color.parseColor("#F2B544")
        cv.drawRect(7f, 7f, width - 7f, height - 7f, p)
        p.style = Paint.Style.FILL
        texte.color = Color.parseColor("#F2B544")
        texte.textSize = Math.min(width, height) * 0.62f
        cv.drawText(n.toString(), width / 2f, height / 2f + texte.textSize * 0.35f, texte)
        texte.color = Color.WHITE
        texte.textSize = Math.min(width, height) * 0.06f
        cv.drawText(moi.nom, width / 2f, height * 0.93f, texte)
    }

    private fun eco(cv: Canvas, b: DoubleArray) {
        moteur.avancerEco()
        val sim = moteur.sim ?: return
        val t = moteur.maintenant()
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, b[1].toFloat(), 0f, b[3].toFloat(), Color.parseColor("#0B4A6F"), Color.parseColor("#031521"), Shader.TileMode.CLAMP)
        cv.drawRect(b[0].toFloat() - 400f, b[1].toFloat() - 400f, b[2].toFloat() + 400f, b[3].toFloat() + 400f, p)
        p.shader = null
        // bulles : trajectoire calculée d'après l'heure commune (identiques partout)
        val w = b[2] - b[0]; val h = b[3] - b[1]
        p.color = Color.argb(70, 200, 240, 255)
        for (i in 0 until 26) {
            val fx = ((i * 7919) % 97) / 97.0
            val vit = 6.0 + (i * 13 % 11)
            val y = b[3] - ((t / 1000.0 * vit + i * h / 26.0 * 3) % h)
            val x = b[0] + fx * w + Math.sin(t / 900.0 + i) * 4
            cv.drawCircle(x.toFloat(), y.toFloat(), 1.2f + (i % 4), p)
        }
        // remous
        p.style = Paint.Style.STROKE
        for (o in sim.etat.ondes) {
            val age = (sim.etat.pas - o.pasDebut) / 150f
            p.strokeWidth = 1.6f
            p.color = Color.argb(((1f - age) * 200).toInt().coerceIn(0, 255), 180, 235, 255)
            cv.drawCircle(o.x.toFloat(), o.y.toFloat(), 8f + age * 140f, p)
        }
        p.style = Paint.Style.FILL
        // objets lancés
        for (o in sim.etat.objets) {
            p.color = Color.argb(60, 255, 220, 120); cv.drawCircle(o.x.toFloat(), o.y.toFloat(), 14f, p)
            p.color = Color.argb(140, 255, 220, 120); cv.drawCircle(o.x.toFloat(), o.y.toFloat(), 8f, p)
            p.color = Color.WHITE; cv.drawCircle(o.x.toFloat(), o.y.toFloat(), 3.5f, p)
        }
        // poissons
        for (f in sim.etat.poissons) {
            cv.save()
            cv.translate(f.x.toFloat(), f.y.toFloat())
            cv.rotate(Math.toDegrees(f.cap).toFloat())
            val l = f.taille.toFloat()
            val c = palette[f.teinte % palette.size]
            p.color = c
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

    private fun photos(cv: Canvas, b: DoubleArray) {
        val c = cur ?: return
        val remplir = moteur.scene?.optBoolean("remplir", true) ?: true
        fun zone(bm: Bitmap): RectF {
            val q = MurGeo.contenu(b, bm.width.toDouble() / bm.height, remplir)
            return RectF(q[0].toFloat(), q[1].toFloat(), q[2].toFloat(), q[3].toFloat())
        }
        p.isFilterBitmap = true
        val dt = System.currentTimeMillis() - tChange
        val pr = prev
        if (pr != null && dt < 900) {
            p.alpha = 255; cv.drawBitmap(pr, null, zone(pr), p)
            p.alpha = (255 * dt / 900).toInt().coerceIn(0, 255)
        } else p.alpha = 255
        cv.drawBitmap(c, null, zone(c), p)
        p.alpha = 255
    }

    private fun musique(cv: Canvas, b: DoubleArray) {
        val n = lisse.size
        val s = moteur.scene
        val lecture = s?.optBoolean("lecture", true) ?: false
        val now = moteur.maintenant()
        val recu = moteur.spectre
        val frais = recu != null && recu.size >= n && now - moteur.spectreT < 900
        val src = if (frais) recu!! else if (lecture && now >= (s?.optLong("t0") ?: 0L)) SpectreSimule.bandes(now, n) else FloatArray(n) { 0.03f }
        for (i in 0 until n) lisse[i] += (src[i] - lisse[i]) * 0.35f
        val w = (b[2] - b[0]).toFloat(); val h = (b[3] - b[1]).toFloat()
        p.shader = null
        p.style = Paint.Style.FILL
        val pas = w / n
        val hsv = FloatArray(3)
        for (i in 0 until n) {
            hsv[0] = 200f + 160f * i / n; hsv[1] = 0.75f; hsv[2] = 1f
            p.color = Color.HSVToColor(hsv)
            val hh = (h * 0.9f * lisse[i]).coerceAtLeast(2f)
            val x = b[0].toFloat() + i * pas
            r.set(x + pas * 0.12f, b[3].toFloat() - hh, x + pas * 0.88f, b[3].toFloat())
            cv.drawRoundRect(r, pas * 0.2f, pas * 0.2f, p)
        }
    }

    // ---------- toucher : agit sur le grand écran ----------

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val moi = moteur.moi() ?: return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                suivi?.recycle(); suivi = VelocityTracker.obtain(); suivi?.addMovement(e)
                x0 = e.x; y0 = e.y
            }
            MotionEvent.ACTION_MOVE -> suivi?.addMovement(e)
            MotionEvent.ACTION_UP -> {
                suivi?.addMovement(e)
                suivi?.computeCurrentVelocity(1000)
                val vx = suivi?.xVelocity ?: 0f; val vy = suivi?.yVelocity ?: 0f
                suivi?.recycle(); suivi = null
                val dep = Math.hypot((e.x - x0).toDouble(), (e.y - y0).toDouble())
                val vit = Math.hypot(vx.toDouble(), vy.toDouble())
                val a = MurGeo.versMur(moi, e.x.toDouble(), e.y.toDouble())
                val lancer = moteur.genre() == "eco" && dep > 50 && vit > 500
                val o = JSONObject().put("t", "toucher").put("k", if (lancer) "lancer" else "tap").put("x", a[0]).put("y", a[1])
                if (lancer) {
                    // vitesse en mm/s dans le repère du mur (même rotation que le point)
                    val a2 = MurGeo.versMur(moi, e.x + vx * 0.1, e.y + vy * 0.1)
                    o.put("vx", (a2[0] - a[0]) * 10).put("vy", (a2[1] - a[1]) * 10)
                }
                Mur.envoyerToucher(o)
            }
            MotionEvent.ACTION_CANCEL -> { suivi?.recycle(); suivi = null }
        }
        return true
    }
}
