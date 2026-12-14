package fr.hadesdray.mamaison

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.StateListDrawable
import java.util.concurrent.ConcurrentHashMap

/**
 * Images des thèmes « bijoux » (Nuit prestige, Armure de titane, Vaisseau vivant), rangées dans assets/themes/<thème>/ au format WebP :
 * i_* = icônes, e_* = cadres et boutons, ui_* = éléments des pages intérieures, fond_* = fonds.
 * Une image absente d'un thème est prise dans Nuit prestige.
 */
object Visuels {
    private val cache = ConcurrentHashMap<String, Bitmap>()
    private val absents = ConcurrentHashMap<String, Boolean>()

    fun bitmap(ctx: Context, dossier: String, nom: String): Bitmap? {
        val k = "$dossier/$nom"
        cache[k]?.let { return it }
        if (absents.containsKey(k)) return null
        val b = try { ctx.assets.open("themes/$k.webp").use { BitmapFactory.decodeStream(it) } } catch (e: Exception) { null }
        if (b == null) { absents[k] = true; return null }
        cache[k] = b
        return b
    }

    /** Image d'un thème (repli sur Nuit prestige si le thème ne l'a pas). Null si le thème n'a pas d'images. */
    fun image(ctx: Context, th: Theme, nom: String): Bitmap? {
        val d = th.dossier ?: return null
        return bitmap(ctx, d, nom) ?: bitmap(ctx, "nuit_prestige", nom)
    }

    /** Icône bijou : celle du thème, sinon celle de Nuit prestige (les thèmes sans images utilisent aussi les icônes bijoux). */
    fun icone(ctx: Context, th: Theme, nom: String): Bitmap? =
        bitmap(ctx, th.dossier ?: "nuit_prestige", "i_$nom") ?: bitmap(ctx, "nuit_prestige", "i_$nom")

    fun iconeDrawable(ctx: Context, th: Theme, nom: String): Drawable? = icone(ctx, th, nom)?.let { BitmapDrawable(ctx.resources, it) }

    /** Case à cocher ou interrupteur à deux états (image « allumé » / « éteint »). */
    fun deuxEtats(ctx: Context, th: Theme, on: String, off: String): StateListDrawable? {
        val a = image(ctx, th, on) ?: return null
        val b = image(ctx, th, off) ?: return null
        val s = StateListDrawable()
        s.addState(intArrayOf(android.R.attr.state_checked), BitmapDrawable(ctx.resources, a))
        s.addState(intArrayOf(), BitmapDrawable(ctx.resources, b))
        return s
    }

    /** Dessine une image en neuf zones : coins gardés tels quels, bords et milieu étirés. s* = marges source, d* = marges à l'écran. */
    fun neuf(c: Canvas, b: Bitmap, sg: Int, sh: Int, sd: Int, sb: Int, dg0: Int, dh0: Int, dd0: Int, db0: Int, r: Rect, p: Paint) {
        val w = r.width()
        val h = r.height()
        if (w <= 0 || h <= 0) return
        var dg = dg0; var dd = dd0; var dh = dh0; var db = db0
        if (dg + dd > w) { val f = w.toFloat() / (dg + dd); dg = (dg * f).toInt(); dd = w - dg }
        if (dh + db > h) { val f = h.toFloat() / (dh + db); dh = (dh * f).toInt(); db = h - dh }
        val xs = intArrayOf(0, sg, b.width - sd, b.width)
        val ys = intArrayOf(0, sh, b.height - sb, b.height)
        val ex = intArrayOf(r.left, r.left + dg, r.right - dd, r.right)
        val ey = intArrayOf(r.top, r.top + dh, r.bottom - db, r.bottom)
        val s = Rect()
        val d = Rect()
        for (i in 0..2) for (j in 0..2) {
            s.set(xs[i], ys[j], xs[i + 1], ys[j + 1])
            d.set(ex[i], ey[j], ex[i + 1], ey[j + 1])
            if (s.width() > 0 && s.height() > 0 && d.width() > 0 && d.height() > 0) c.drawBitmap(b, s, d, p)
        }
    }
}

/** Cadre qui s'étire en gardant ses coins intacts. m* = marges de l'image source (pixels), k = échelle d'affichage des coins. */
class Etire(private val b: Bitmap, private val mg: Int, private val mh: Int, private val md: Int, private val mb: Int, private val k: Float) : Drawable() {
    private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    constructor(b: Bitmap, m: Int, k: Float) : this(b, m, m, m, m, k)

    override fun draw(c: Canvas) {
        Visuels.neuf(c, b, mg, mh, md, mb, (mg * k).toInt(), (mh * k).toInt(), (md * k).toInt(), (mb * k).toInt(), bounds, p)
    }
    override fun setAlpha(a: Int) { p.alpha = a }
    override fun setColorFilter(f: ColorFilter?) { p.colorFilter = f }
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Fond de l'accueil. Portrait : haut et bas gardés, milieu étiré (ou neuf zones pour le fond carré). Paysage : fond large rogné au centre.
 */
class FondImage(private val ctx: Context, private val th: Theme) : Drawable() {
    private val p = Paint(Paint.FILTER_BITMAP_FLAG)
    private val im = th.images!!

    override fun draw(c: Canvas) {
        val r = bounds
        val w = r.width()
        val h = r.height()
        if (w <= 0 || h <= 0) return
        val portrait = h >= w
        if (im.fondNeuf) {
            val b = Visuels.bitmap(ctx, im.dossier, "fond_carre") ?: return
            val u = minOf(w, h) / 1080f
            val ms = (b.width * im.fondHaut / 1080f).toInt()
            val md = (im.fondHaut * u).toInt()
            Visuels.neuf(c, b, ms, ms, ms, ms, md, md, md, md, r, p)
            return
        }
        if (portrait) {
            val b = Visuels.bitmap(ctx, im.dossier, "fond_portrait") ?: return
            val u = w / 1080f
            val sh = (b.height * im.fondHaut / 1920f).toInt()
            val sb = (b.height * im.fondBas / 1920f).toInt()
            Visuels.neuf(c, b, 0, sh, 0, sb, 0, (im.fondHaut * u).toInt(), 0, (im.fondBas * u).toInt(), r, p)
        } else {
            val b = Visuels.bitmap(ctx, im.dossier, "fond_paysage") ?: return
            // rognage centré (l'image remplit l'écran sans déformation)
            val ra = w.toFloat() / h
            val rb = b.width.toFloat() / b.height
            val s = if (ra > rb) { val hh = (b.width / ra).toInt(); Rect(0, (b.height - hh) / 2, b.width, (b.height - hh) / 2 + hh) }
                    else { val ww = (b.height * ra).toInt(); Rect((b.width - ww) / 2, 0, (b.width - ww) / 2 + ww, b.height) }
            c.drawBitmap(b, s, r, p)
        }
    }
    override fun setAlpha(a: Int) { p.alpha = a }
    override fun setColorFilter(f: ColorFilter?) { p.colorFilter = f }
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
