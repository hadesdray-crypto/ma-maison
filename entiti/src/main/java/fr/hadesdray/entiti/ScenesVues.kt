package fr.hadesdray.entiti

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import android.view.MotionEvent
import android.view.View
import org.json.JSONObject

/** Base des scènes dessinées sur le canevas (circuit, robot) : repère du mur en millimètres, toucher transmis au chef. */
abstract class SceneVue(ctx: Context, protected val moteur: MurMoteur) : View(ctx) {
    protected val p = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    protected val r = RectF()
    private var bande = false
    private var dernierMouvement = 0L

    abstract fun dessiner(cv: Canvas, moi: EcranMur, box: DoubleArray, t: Double)
    protected open val intervalle = 66L

    override fun onDraw(cv: Canvas) {
        val moi = moteur.moi()
        cv.drawColor(Color.BLACK)
        if (moi == null) return
        cv.save()
        cv.translate(width / 2f, height / 2f)
        cv.rotate(-moi.rot.toFloat())
        val e = moi.pxParMm.toFloat()
        cv.scale(e, e)
        cv.translate(-moi.cx.toFloat(), -moi.cy.toFloat())
        try { dessiner(cv, moi, moteur.boite(), moteur.maintenant() / 1000.0) } catch (ex: Throwable) { Log.i("EntitiScene", "scène : " + ex) }
        cv.restore()
        val f = ZoneAbimee.fraction(context)
        if (f > 0f) { p.style = Paint.Style.FILL; p.color = Color.BLACK; cv.drawRect(0f, height * (1f - f), width.toFloat(), height.toFloat(), p) }
        postInvalidateDelayed(intervalle)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val moi = moteur.moi() ?: return true
        val am = e.actionMasked
        if (am == MotionEvent.ACTION_DOWN) { val f = ZoneAbimee.fraction(context); bande = f > 0f && e.y > height * (1f - f) }
        if (bande) { if (am == MotionEvent.ACTION_UP || am == MotionEvent.ACTION_CANCEL) bande = false; return true }
        val k = when (am) { MotionEvent.ACTION_DOWN -> "d"; MotionEvent.ACTION_MOVE -> "m"; MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> "u"; else -> return true }
        val t = System.currentTimeMillis()
        if (k == "m") { if (t - dernierMouvement < 30) return true; dernierMouvement = t }
        if (k != "m") Log.i("EntitiGeste", "scène " + moteur.scene + " : doigt " + k + " sur " + moi.nom)
        val a = MurGeo.versMur(moi, e.x.toDouble(), e.y.toDouble())
        Mur.envoyerPointeur(JSONObject().put("t", "toucher").put("k", k).put("x", a[0]).put("y", a[1]).put("ts", e.eventTime)
            .put("px", a[0]).put("py", a[1]).put("lx", a[0] - moi.cx).put("ly", a[1] - moi.cy), moteur.monId)
        return true
    }
}

/** Petit son (sinusoïde courte) pour le circuit : une note par tablette « son ». */
object Bip {
    @Volatile private var dernier = 0L
    fun jouer(freq: Int) {
        val t = System.currentTimeMillis()
        if (t - dernier < 250) return
        dernier = t
        Thread {
            try {
                val sr = 22050; val n = sr / 6
                val d = ShortArray(n) { i -> (Math.sin(2 * Math.PI * freq * i / sr) * 9000 * (1.0 - i.toDouble() / n)).toInt().toShort() }
                val a = AudioTrack(AudioManager.STREAM_MUSIC, sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT, n * 2, AudioTrack.MODE_STATIC)
                a.write(d, 0, n); a.play()
                Thread.sleep(260); a.release()
            } catch (e: Throwable) { }
        }.apply { isDaemon = true }.start()
    }
}

/** Mode Circuit : le chef est le cerveau, au centre ; les autres tablettes sont des puces reliées par des pistes. */
class CircuitVue(ctx: Context, moteur: MurMoteur) : SceneVue(ctx, moteur) {
    private var impulsionVue = 0L
    private val chemin = Path()

    private fun couleur(role: String) = when (role) { "memoire" -> Color.rgb(90, 160, 255); "son" -> Color.rgb(110, 220, 140); else -> Color.rgb(255, 170, 60) }
    private fun nomRole(role: String) = when (role) { "memoire" -> "MÉMOIRE"; "son" -> "SON"; else -> "TRAVAIL" }

    override fun dessiner(cv: Canvas, moi: EcranMur, box: DoubleArray, t: Double) {
        val c = moteur.cir
        val W = box[2] - box[0]; val H = box[3] - box[1]
        val mx = (box[0] + box[2]) / 2; val my = (box[1] + box[3]) / 2
        // plaque verte et grille de pistes
        p.style = Paint.Style.FILL; p.shader = LinearGradient(0f, box[1].toFloat(), 0f, box[3].toFloat(), Color.rgb(8, 44, 32), Color.rgb(4, 24, 20), Shader.TileMode.CLAMP)
        cv.drawRect((box[0] - 300).toFloat(), (box[1] - 300).toFloat(), (box[2] + 300).toFloat(), (box[3] + 300).toFloat(), p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 0.6f; p.color = Color.argb(60, 90, 200, 140)
        var gx = Math.floor((box[0] - 300) / 20) * 20
        while (gx < box[2] + 300) { cv.drawLine(gx.toFloat(), (box[1] - 300).toFloat(), gx.toFloat(), (box[3] + 300).toFloat(), p); gx += 20 }
        var gy = Math.floor((box[1] - 300) / 20) * 20
        while (gy < box[3] + 300) { cv.drawLine((box[0] - 300).toFloat(), gy.toFloat(), (box[2] + 300).toFloat(), gy.toFloat(), p); gy += 20 }
        val tabs = moteur.plan.filter { !it.detache }
        val flash = if (c.impulsion != impulsionVue) { impulsionVue = c.impulsion; true } else false
        if (flash && c.role(moteur.monId) == "son") Bip.jouer(330 + 110 * Math.abs(moteur.monId.hashCode() % 5))
        // pistes du cerveau vers chaque tablette (en équerre) avec des impulsions qui courent
        for ((i, e) in tabs.withIndex()) {
            val col = couleur(c.role(e.id))
            val a = e.actif(); val ex = (a[0] + a[2]) / 2; val ey = (a[1] + a[3]) / 2
            chemin.reset(); chemin.moveTo(mx.toFloat(), my.toFloat()); chemin.lineTo(ex.toFloat(), my.toFloat()); chemin.lineTo(ex.toFloat(), ey.toFloat())
            p.style = Paint.Style.STROKE; p.strokeWidth = 3.2f; p.color = Color.argb(200, 190, 140, 70); cv.drawPath(chemin, p)
            p.strokeWidth = 1.2f; p.color = col; cv.drawPath(chemin, p)
            val l1 = Math.abs(ex - mx); val l2 = Math.abs(ey - my); val tot = Math.max(1.0, l1 + l2)
            for (k in 0 until 3) {
                val f = ((t * 0.35 + k / 3.0 + i * 0.13) % 1.0) * tot
                val px = if (f < l1) mx + Math.signum(ex - mx) * f else ex
                val py = if (f < l1) my else my + Math.signum(ey - my) * (f - l1)
                p.style = Paint.Style.FILL; p.color = Color.WHITE; cv.drawCircle(px.toFloat(), py.toFloat(), 2.4f, p)
            }
        }
        // liens directs entre tablettes
        for (l in c.liens) {
            val a = tabs.firstOrNull { it.id == l[0] }?.actif() ?: continue; val b = tabs.firstOrNull { it.id == l[1] }?.actif() ?: continue
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.4f; p.color = Color.rgb(250, 240, 120)
            cv.drawLine(((a[0] + a[2]) / 2).toFloat(), ((a[1] + a[3]) / 2).toFloat(), ((b[0] + b[2]) / 2).toFloat(), ((b[1] + b[3]) / 2).toFloat(), p)
        }
        // puces : le cadre de chaque tablette, son rôle et ce qu'elle fait
        for (e in tabs) {
            val role = c.role(e.id); val col = couleur(role); val a = e.actif()
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.2f; p.color = col
            r.set((a[0] + 5).toFloat(), (a[1] + 5).toFloat(), (a[2] - 5).toFloat(), (a[3] - 5).toFloat()); cv.drawRoundRect(r, 6f, 6f, p)
            val ux = (a[0] + a[2]) / 2
            txt.color = col; txt.textSize = Math.min(14.0, (a[2] - a[0]) / 9).toFloat()
            cv.drawText(nomRole(role), ux.toFloat(), (a[1] + 22).toFloat(), txt)
            txt.color = Color.WHITE; txt.textSize = (txt.textSize * 0.7f)
            cv.drawText(e.nom, ux.toFloat(), (a[1] + 34).toFloat(), txt)
            when (role) {
                "travail" -> { val n = c.travaux[e.id]; cv.drawText(if (n == null) "calcul en cours..." else n.toString() + " nombres premiers", ux.toFloat(), ((a[1] + a[3]) / 2).toFloat(), txt) }
                "memoire" -> { var y = (a[1] + 52).toFloat(); for ((k2, v) in c.memoire) { cv.drawText(k2 + " : " + v, ux.toFloat(), y, txt); y += txt.textSize * 1.4f } }
                "son" -> { p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f; val ph = ((t * 1.2) % 1.0).toFloat(); for (k in 1..3) { p.alpha = (200 * (1 - (ph + k - 1) / 3f)).toInt().coerceIn(0, 255); cv.drawCircle(ux.toFloat(), ((a[1] + a[3]) / 2).toFloat(), 8f * (k + ph), p) }; p.alpha = 255 }
            }
        }
        // le cerveau, au centre
        val pulse = (0.5 + 0.5 * Math.sin(t * 3.0)).toFloat()
        val deltaImp = (moteur.maintenant() - c.impulsion).coerceAtLeast(0L)
        val lueur = if (deltaImp < 600) 1f - deltaImp / 600f else 0f
        p.style = Paint.Style.FILL; p.color = Color.argb((60 + 80 * pulse + 100 * lueur).toInt().coerceAtMost(255), 255, 120, 80)
        cv.drawCircle(mx.toFloat(), my.toFloat(), 46f + 6 * pulse, p)
        p.color = Color.rgb(34, 38, 52); r.set((mx - 30).toFloat(), (my - 30).toFloat(), (mx + 30).toFloat(), (my + 30).toFloat()); cv.drawRoundRect(r, 8f, 8f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = Color.rgb(255, 150, 90); cv.drawRoundRect(r, 8f, 8f, p)
        for (k in -2..2) { cv.drawLine((mx - 30).toFloat(), (my + k * 10).toFloat(), (mx - 38).toFloat(), (my + k * 10).toFloat(), p); cv.drawLine((mx + 30).toFloat(), (my + k * 10).toFloat(), (mx + 38).toFloat(), (my + k * 10).toFloat(), p) }
        txt.color = Color.WHITE; txt.textSize = 9f; cv.drawText("CERVEAU", mx.toFloat(), (my - 2).toFloat(), txt)
        txt.textSize = 6f; txt.color = Color.rgb(255, 200, 150); cv.drawText(moteur.nomChef.ifEmpty { "chef" }, mx.toFloat(), (my + 9).toFloat(), txt)
        txt.textSize = 7f; txt.color = Color.WHITE
        cv.drawText("Total : " + c.totalPremiers + " nombres premiers (" + c.travaux.size + " tablette(s))", mx.toFloat(), (my + 56).toFloat(), txt)
        txt.textSize = 5.5f; txt.color = Color.argb(200, 200, 230, 210)
        cv.drawText("Touche une puce : travail / mémoire / son. Trace un trait d'une tablette à l'autre : lien.", mx.toFloat(), (box[3] - 8).toFloat() - (H * ZoneAbimee.fraction(context)).toFloat(), txt)
    }
}

/** Mode Robot : un personnage central (tête, yeux, bouche). Les tablettes « morceau » le montrent, les autres montrent l'environnement visuel. */
class RobotVue(ctx: Context, moteur: MurMoteur) : SceneVue(ctx, moteur) {
    override fun dessiner(cv: Canvas, moi: EcranMur, box: DoubleArray, t: Double) {
        val rb = moteur.rob
        val W = box[2] - box[0]; val H = box[3] - box[1]
        val mx = (box[0] + box[2]) / 2; val my = (box[1] + box[3]) / 2
        val morceau = rb.role(moteur.monId) == "morceau"
        // environnement visuel : dégradé calme et particules lentes
        p.style = Paint.Style.FILL; p.shader = LinearGradient(0f, (box[1] - 200).toFloat(), 0f, (box[3] + 200).toFloat(), Color.rgb(20, 24, 60), Color.rgb(60, 20, 70), Shader.TileMode.CLAMP)
        cv.drawRect((box[0] - 300).toFloat(), (box[1] - 300).toFloat(), (box[2] + 300).toFloat(), (box[3] + 300).toFloat(), p); p.shader = null
        for (i in 0 until 60) {
            val x = box[0] + ((i * 97.0 + t * (6 + i % 7)) % (W + 40)) - 20; val y = box[1] + ((i * 53.0 + Math.sin(t * 0.3 + i) * 20) % (H + 40)) - 20
            p.color = Color.argb(90 + (i % 5) * 20, 160, 200, 255); cv.drawCircle(x.toFloat(), y.toFloat(), (1.2 + i % 3).toFloat(), p)
        }
        if (!morceau) {
            txt.color = Color.argb(200, 220, 230, 255); txt.textSize = 6f
            val a = moi.actif(); cv.drawText("Environnement visuel", ((a[0] + a[2]) / 2).toFloat(), (a[3] - 10 - (a[3] - a[1]) * ZoneAbimee.fraction(context)).toFloat(), txt)
            return
        }
        // le robot : une grande tête au centre du mur
        val hw = Math.min(W * 0.62, H * 1.25); val hh = hw * 0.8
        r.set((mx - hw / 2).toFloat(), (my - hh / 2).toFloat(), (mx + hw / 2).toFloat(), (my + hh / 2).toFloat())
        p.shader = LinearGradient(r.left, r.top, r.right, r.bottom, Color.rgb(205, 215, 230), Color.rgb(120, 135, 160), Shader.TileMode.CLAMP)
        cv.drawRoundRect(r, (hw * 0.12).toFloat(), (hw * 0.12).toFloat(), p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = (hw * 0.015).toFloat(); p.color = Color.rgb(70, 80, 100); cv.drawRoundRect(r, (hw * 0.12).toFloat(), (hw * 0.12).toFloat(), p)
        // antenne
        cv.drawLine(mx.toFloat(), r.top, mx.toFloat(), (r.top - hh * 0.12).toFloat(), p)
        p.style = Paint.Style.FILL; p.color = if (Math.sin(t * 4) > 0) Color.rgb(255, 80, 80) else Color.rgb(120, 30, 30); cv.drawCircle(mx.toFloat(), (r.top - hh * 0.14).toFloat(), (hw * 0.025).toFloat(), p)
        // yeux : suivent le dernier toucher, clignent toutes les 4 secondes
        val ex = hw * 0.2; val ey = -hh * 0.1; val er = hw * 0.1
        val regard = if (System.currentTimeMillis() - rb.regardT < 4000) doubleArrayOf(rb.regardX - mx, rb.regardY - my) else doubleArrayOf(Math.sin(t * 0.5) * W * 0.3, Math.cos(t * 0.37) * H * 0.2)
        val ang = Math.atan2(regard[1], regard[0]); val dist = Math.min(er * 0.45, Math.hypot(regard[0], regard[1]) / 6)
        val clin = (t % 4.0) < 0.15
        for (s in intArrayOf(-1, 1)) {
            val cx = mx + s * ex; val cy = my + ey
            p.style = Paint.Style.FILL; p.color = Color.rgb(15, 30, 50); cv.drawCircle(cx.toFloat(), cy.toFloat(), (er * 1.12).toFloat(), p)
            if (clin) { p.style = Paint.Style.STROKE; p.strokeWidth = (er * 0.25).toFloat(); p.color = Color.rgb(120, 220, 255); cv.drawLine((cx - er).toFloat(), cy.toFloat(), (cx + er).toFloat(), cy.toFloat(), p) }
            else { p.style = Paint.Style.FILL; p.color = Color.rgb(90, 210, 255); cv.drawCircle(cx.toFloat(), cy.toFloat(), er.toFloat(), p)
                p.color = Color.rgb(10, 20, 40); cv.drawCircle((cx + Math.cos(ang) * dist).toFloat(), (cy + Math.sin(ang) * dist).toFloat(), (er * 0.5).toFloat(), p)
                p.color = Color.WHITE; cv.drawCircle((cx + Math.cos(ang) * dist - er * 0.15).toFloat(), (cy + Math.sin(ang) * dist - er * 0.18).toFloat(), (er * 0.14).toFloat(), p) }
        }
        // bouche : sourire qui s'ouvre et se ferme
        val ouv = (0.5 + 0.5 * Math.sin(t * 2.2)) * (if ((t % 8.0) < 3.0) 1.0 else 0.15)
        val bw = hw * 0.34; val by = my + hh * 0.22
        r.set((mx - bw / 2).toFloat(), (by - hh * 0.03).toFloat(), (mx + bw / 2).toFloat(), (by + hh * (0.03 + 0.12 * ouv)).toFloat())
        p.style = Paint.Style.FILL; p.color = Color.rgb(20, 20, 30); cv.drawRoundRect(r, (hw * 0.04).toFloat(), (hw * 0.04).toFloat(), p)
        p.style = Paint.Style.STROKE; p.strokeWidth = (hw * 0.012).toFloat(); p.color = Color.rgb(90, 210, 255); cv.drawRoundRect(r, (hw * 0.04).toFloat(), (hw * 0.04).toFloat(), p)
        // chaque morceau (tablette) porte son cadre de module « clipsé » sur le personnage
        for (e in moteur.plan) {
            if (e.detache || rb.role(e.id) != "morceau") continue
            val a = e.actif()
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f; p.color = Color.argb(200, 255, 200, 80)
            r.set((a[0] + 3).toFloat(), (a[1] + 3).toFloat(), (a[2] - 3).toFloat(), (a[3] - 3).toFloat()); cv.drawRoundRect(r, 5f, 5f, p)
            for (c in listOf(floatArrayOf(r.left, r.top), floatArrayOf(r.right, r.top), floatArrayOf(r.left, r.bottom), floatArrayOf(r.right, r.bottom))) { p.style = Paint.Style.FILL; cv.drawCircle(c[0], c[1], 2.4f, p) }
        }
    }
}
