package fr.hadesdray.entiti

import android.app.Dialog
import android.content.Context
import android.os.Build
import android.view.Gravity
import android.widget.FrameLayout

/**
 * Zone abîmée d'une tablette (partie basse de l'écran qui tremble ou ne répond plus) : bande à éviter, réglée appareil par appareil.
 * Aucun bouton, texte ni fenêtre n'y est placé. Par défaut : la moitié basse pour le Galaxy Note 9 (SM-N960F), rien pour les autres.
 * Valeur enregistrée : part de la hauteur (de 0 à 0,8) comptée depuis le bas de l'écran.
 */
object ZoneAbimee {
    const val CLE = "zone_abimee_bas"

    private fun prefs(c: Context) = c.getSharedPreferences("entiti", Context.MODE_PRIVATE)

    fun parDefaut(modele: String?): Float = if (modele != null && modele.uppercase().startsWith("SM-N960")) 0.5f else 0f

    fun fraction(c: Context): Float {
        // vue dessinée hors écran sur le chef pour une tablette : c'est la zone abîmée de CETTE tablette qui compte, jamais celle du chef
        if (c is ContexteMiroir) return c.zone
        val p = prefs(c)
        return if (p.contains(CLE)) p.getFloat(CLE, 0f).coerceIn(0f, 0.8f) else parDefaut(Build.MODEL)
    }

    fun definir(c: Context, f: Float) {
        prefs(c).edit().putFloat(CLE, f.coerceIn(0f, 0.8f)).apply()
        android.util.Log.i("EntitiGeste", "zone abîmée réglée : " + Math.round(f * 100) + " % du bas de l'écran")
    }

    /** Hauteur utilisable (pixels) pour une hauteur d'écran donnée. */
    fun hauteurUtile(c: Context, total: Int): Int = Math.max(1, Math.round(total * (1f - fraction(c))))

    /** Place une boîte de dialogue dans la partie haute saine de l'écran, jamais sur la bande abîmée. */
    fun cadrer(c: Context, d: Dialog) {
        val f = fraction(c)
        if (f <= 0f) return
        val w = d.window ?: return
        val m = c.resources.displayMetrics
        w.setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        val a = w.attributes
        a.y = 0
        w.attributes = a
        w.setLayout(Math.min(m.widthPixels, (m.density * 520).toInt()), -2)
        w.decorView.post { try { val v = w.decorView; val max = hauteurUtile(c, m.heightPixels); if (v.height > max) w.setLayout(Math.min(m.widthPixels, (m.density * 520).toInt()), max) } catch (e: Throwable) { } }
    }
}

/** Cadre qui réserve la bande abîmée en bas : tout ce qu'il contient reste au-dessus, la bande est noire et vide. */
class CadreZone(private val ctx: Context) : FrameLayout(ctx) {
    private var bande = 0
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        val b = h - ZoneAbimee.hauteurUtile(ctx, h)
        if (b != bande) { bande = b; setPadding(0, 0, 0, b) }
    }
}

/** Contexte des vues dessinées hors écran par le chef pour une tablette : porte la zone abîmée de la tablette (0 le plus souvent), pas celle du chef. */
class ContexteMiroir(base: Context, val zone: Float) : android.content.ContextWrapper(base)
