package fr.hadesdray.mamaison

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * L'entité de l'IA : un essaim de 22 particules dessiné sur un Canvas (aucune image).
 * États : repos (dérive douce), écoute (gonfle avec le volume), réflexion (anneau qui tourne),
 * recherche (particules dispersées qui fouillent), réponse (pulse à chaque mot).
 * L'animation tourne à 15 images par seconde et s'arrête toute seule quand la vue n'est plus affichée (écran éteint, appli en arrière-plan).
 */
class Essaim(c: Context, private val couleur: Int) : View(c) {

    enum class Etat { REPOS, ECOUTE, REFLEXION, RECHERCHE, REPONSE }

    var etat: Etat = Etat.REPOS
        set(v) { if (field != v) { field = v; if (v != Etat.ECOUTE) volume = 0f } }

    /** Volume du micro, de 0 à 1 (écoute). */
    @Volatile var volume = 0f
    private var volLisse = 0f
    private var pulse = 0f
    private var angle = 0f
    private var t = 0f

    private val n = 22
    private val rnd = Random(7)
    private val px = FloatArray(n)
    private val py = FloatArray(n)
    private val ph = FloatArray(n) { rnd.nextFloat() * 6.28f }
    private val vit = FloatArray(n) { 0.6f + rnd.nextFloat() * 0.8f }
    private val ray = FloatArray(n) { 0.55f + rnd.nextFloat() * 0.45f }
    private val dispersion = Array(n) { floatArrayOf(rnd.nextFloat() * 2f - 1f, rnd.nextFloat() * 2f - 1f) }
    private val peinture = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ui = Handler(Looper.getMainLooper())
    private var marche = false
    private var initialise = false

    /** Un mot est prononcé : l'essaim pulse. */
    fun pulser() { pulse = 1f }

    private val boucle = object : Runnable {
        override fun run() {
            if (!marche) return
            avancer(1f / 15f)
            invalidate()
            ui.postDelayed(this, 66)
        }
    }

    private fun demarrer() {
        if (marche || !isAttachedToWindow || windowVisibility != VISIBLE || visibility != VISIBLE) return
        marche = true
        ui.post(boucle)
    }

    private fun arreter() {
        marche = false
        ui.removeCallbacks(boucle)
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); demarrer() }
    override fun onDetachedFromWindow() { arreter(); super.onDetachedFromWindow() }
    override fun onWindowVisibilityChanged(v: Int) { super.onWindowVisibilityChanged(v); if (v == VISIBLE) demarrer() else arreter() }
    override fun onVisibilityChanged(changed: View, v: Int) { super.onVisibilityChanged(changed, v); if (v == VISIBLE) demarrer() else arreter() }
    override fun onWindowFocusChanged(a: Boolean) { super.onWindowFocusChanged(a); if (a) demarrer() }

    val enMarche: Boolean get() = marche

    private fun avancer(dt: Float) {
        t += dt
        angle += dt * (if (etat == Etat.REFLEXION) 2.6f else 0.5f)
        volLisse += (volume - volLisse) * 0.5f
        pulse *= 0.62f
        if (etat == Etat.REPONSE && pulse < 0.02f) pulse = 0f
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val r = minOf(w, h) / 2f
        for (i in 0 until n) {
            var cibleX: Float
            var cibleY: Float
            when (etat) {
                Etat.REFLEXION -> {
                    val a = angle + i * 2f * PI.toFloat() / n
                    cibleX = cx + cos(a) * r * 0.62f
                    cibleY = cy + sin(a) * r * 0.62f
                }
                Etat.RECHERCHE -> {
                    // particules dispersées sur toute la vue, qui fouillent
                    cibleX = cx + dispersion[i][0] * r * 0.95f + cos(t * 2.2f * vit[i] + ph[i]) * r * 0.22f
                    cibleY = cy + dispersion[i][1] * r * 0.95f + sin(t * 1.9f * vit[i] + ph[i]) * r * 0.22f
                }
                Etat.ECOUTE -> {
                    val echelle = 0.30f + volLisse * 0.62f
                    cibleX = cx + cos(t * vit[i] + ph[i]) * r * echelle * ray[i]
                    cibleY = cy + sin(t * 0.9f * vit[i] + ph[i] * 1.3f) * r * echelle * ray[i]
                }
                Etat.REPONSE -> {
                    val echelle = 0.30f + pulse * 0.5f
                    cibleX = cx + cos(t * 0.8f * vit[i] + ph[i]) * r * echelle * ray[i]
                    cibleY = cy + sin(t * 0.7f * vit[i] + ph[i] * 1.3f) * r * echelle * ray[i]
                }
                else -> {
                    cibleX = cx + cos(t * 0.5f * vit[i] + ph[i]) * r * 0.34f * ray[i]
                    cibleY = cy + sin(t * 0.4f * vit[i] + ph[i] * 1.3f) * r * 0.34f * ray[i]
                }
            }
            if (!initialise) { px[i] = cibleX; py[i] = cibleY } else {
                px[i] += (cibleX - px[i]) * 0.35f
                py[i] += (cibleY - py[i]) * 0.35f
            }
        }
        initialise = true
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (!initialise) avancer(0f)
        val r = minOf(w, h) / 2f
        val base = r * 0.11f
        val gonfle = 1f + (if (etat == Etat.REPONSE) pulse * 0.55f else if (etat == Etat.ECOUTE) volLisse * 0.5f else 0f)
        val rouge = (couleur shr 16) and 0xff
        val vert = (couleur shr 8) and 0xff
        val bleu = couleur and 0xff
        // halo central doux
        peinture.style = Paint.Style.FILL
        peinture.color = android.graphics.Color.argb(40, rouge, vert, bleu)
        cv.drawCircle(w / 2f, h / 2f, r * (0.45f + (if (etat == Etat.ECOUTE) volLisse * 0.4f else pulse * 0.3f)), peinture)
        for (i in 0 until n) {
            val a = if (etat == Etat.RECHERCHE) 150 else 215
            peinture.color = android.graphics.Color.argb((a * (0.55f + 0.45f * ray[i])).toInt(), rouge, vert, bleu)
            cv.drawCircle(px[i], py[i], base * ray[i] * gonfle, peinture)
        }
    }
}
