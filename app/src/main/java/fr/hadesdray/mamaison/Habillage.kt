package fr.hadesdray.mamaison

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/** Fenêtre de dialogue : cadre du style choisi, qui s'étire en gardant ses coins, avec ses marges intérieures. */
class CadreFenetre(
    private val b: Bitmap, private val mg: Int, private val mh: Int, private val md: Int, private val mb: Int,
    private val k: Float, private val supplement: Int
) : Drawable() {
    private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    override fun draw(c: Canvas) {
        Visuels.neuf(c, b, mg, mh, md, mb, (mg * k).toInt(), (mh * k).toInt(), (md * k).toInt(), (mb * k).toInt(), bounds, p)
    }

    override fun getPadding(padding: Rect): Boolean {
        padding.set((mg * k).toInt() + supplement, (mh * k).toInt() + supplement / 2, (md * k).toInt() + supplement, (mb * k).toInt() + supplement)
        return true
    }

    override fun setAlpha(a: Int) { p.alpha = a }
    override fun setColorFilter(f: ColorFilter?) { p.colorFilter = f }
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Finitions des styles à images : fenêtres, interrupteurs, cases à cocher, icônes sur les boutons. */
object Habillage {

    fun theme(c: Context): Theme = Theme.choisi(c.getSharedPreferences("maison", Context.MODE_PRIVATE))

    /** Cadre du style autour d'une fenêtre de dialogue (rien à faire pour les styles sans images). */
    fun fenetre(d: Dialog, c: Context) {
        try {
            val th = theme(c)
            val im = th.images ?: return
            val b = Visuels.image(c, th, "ui_fenetre") ?: return
            val dens = c.resources.displayMetrics.density
            val (m, h) = when (im.dossier) { "titane" -> 30 to 90; "vivant" -> 42 to 90; else -> 30 to 70 }
            val k = 16f * dens / m
            d.window?.setBackgroundDrawable(CadreFenetre(b, m, h, m, m, k, (6 * dens).toInt()))
        } catch (e: Throwable) { }
    }

    /** Boutons d'une fenêtre aux couleurs du style. */
    fun boutons(d: AlertDialog, c: Context) {
        try {
            val th = theme(c)
            if (th.images == null) return
            for (w in intArrayOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) d.getButton(w)?.setTextColor(th.accent)
        } catch (e: Throwable) { }
    }

    /** Interrupteur : image « allumé » / « éteint » du style ; un interrupteur ordinaire pour les styles sans images. */
    fun interrupteur(c: Context, th: Theme, etat: Boolean, hauteurDp: Int = 34): View {
        val dens = c.resources.displayMetrics.density
        val bm = if (th.images == null) null else Visuels.image(c, th, if (etat) "ui_inter_on" else "ui_inter_off")
        if (bm == null) {
            val s = Switch(c)
            s.isChecked = etat
            s.isClickable = false
            return s
        }
        val v = ImageView(c)
        v.scaleType = ImageView.ScaleType.FIT_CENTER
        v.setImageBitmap(bm)
        val h = (hauteurDp * dens).toInt()
        v.layoutParams = LinearLayout.LayoutParams((h * bm.width.toFloat() / bm.height).toInt(), h)
        v.contentDescription = if (etat) "activé" else "désactivé"
        return v
    }

    /** Ligne avec case à cocher (image du style) : toucher n'importe où la coche ou la décoche. */
    fun ligneCase(c: Context, th: Theme, titre: String, aide: String?, coche: Boolean, taille: (Float) -> Float, action: (Boolean) -> Unit): LinearLayout {
        val dens = c.resources.displayMetrics.density
        fun dp(v: Int) = (v * dens).toInt()
        val l = LinearLayout(c)
        l.orientation = LinearLayout.HORIZONTAL
        l.gravity = Gravity.CENTER_VERTICAL
        l.setPadding(dp(10), dp(10), dp(10), dp(10))
        var etat = coche
        val haut = LinearLayout(c)
        haut.orientation = LinearLayout.VERTICAL
        val t = TextView(c)
        t.text = titre
        t.setTextColor(th.texte)
        t.textSize = taille(16f)
        haut.addView(t)
        if (!aide.isNullOrEmpty()) {
            val a = TextView(c)
            a.text = aide
            a.setTextColor(th.gris)
            a.textSize = taille(13f)
            haut.addView(a)
        }
        l.addView(haut, LinearLayout.LayoutParams(0, -2, 1f))
        val onB = if (th.images == null) null else Visuels.image(c, th, "ui_case_on")
        val offB = if (th.images == null) null else Visuels.image(c, th, "ui_case_off")
        if (onB != null && offB != null) {
            val iv = ImageView(c)
            iv.scaleType = ImageView.ScaleType.FIT_CENTER
            iv.setImageBitmap(if (etat) onB else offB)
            l.addView(iv, LinearLayout.LayoutParams(dp(34), dp(34)))
            l.setOnClickListener { etat = !etat; iv.setImageBitmap(if (etat) onB else offB); action(etat) }
        } else {
            val cb = CheckBox(c)
            cb.isChecked = etat
            cb.isClickable = false
            l.addView(cb)
            l.setOnClickListener { etat = !etat; cb.isChecked = etat; action(etat) }
        }
        l.isClickable = true
        l.contentDescription = titre + (if (etat) " : coché" else " : décoché")
        return l
    }

    /** Petite icône du style à gauche du texte d'un bouton (rien si le style n'a pas d'images). */
    fun iconeBouton(c: Context, b: Button, nom: String, tailleDp: Int = 26) {
        try {
            val th = theme(c)
            if (th.images == null) return
            val d = Visuels.iconeDrawable(c, th, nom) ?: return
            val px = (tailleDp * c.resources.displayMetrics.density).toInt()
            d.setBounds(0, 0, px, px)
            b.setCompoundDrawables(d, null, null, null)
            b.compoundDrawablePadding = (6 * c.resources.displayMetrics.density).toInt()
        } catch (e: Throwable) { }
    }

    /** Remplace l'image d'un bouton-image (ex. celui d'un lecteur) par l'icône du style. */
    fun iconeVue(c: Context, v: View?, nom: String) {
        try {
            if (v !is ImageView) return
            val th = theme(c)
            if (th.images == null) return
            val bm = Visuels.icone(c, th, nom) ?: return
            v.setImageDrawable(BitmapDrawable(c.resources, bm))
            v.scaleType = ImageView.ScaleType.FIT_CENTER
            v.setColorFilter(null)
            v.imageTintList = null
        } catch (e: Throwable) { }
    }

    @Suppress("unused")
    private val gras = Typeface.DEFAULT_BOLD
}

/** Affiche une fenêtre avec le cadre du style choisi (remplace show()). */
fun Dialog.afficher() {
    Habillage.fenetre(this, context)
    show()
    if (this is AlertDialog) Habillage.boutons(this, context)
}

fun AlertDialog.Builder.afficher(): AlertDialog {
    val d = create()
    d.afficher()
    return d
}
