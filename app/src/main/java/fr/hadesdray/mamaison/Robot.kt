package fr.hadesdray.mamaison

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Petit robot vert dessiné pour Ma Maison (dessin original, dans l'esprit du robot Android) : toujours visible dans un coin
 * en mode tablette de salon. Un toucher = retour au mode Android.
 */
class RobotVert(c: Context) : View(c) {
    private val vert = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3DDC84") }
    private val vertFonce = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2AA862") }
    private val blanc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val encre = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0B3D26") }
    private val plaque = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 10, 14, 20) }
    private val trait = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#3DDC84"); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val legende = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val r = RectF()

    init {
        contentDescription = "Revenir au mode Android"
        isClickable = true
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        // plaque ronde sombre : le robot reste visible sur n'importe quel fond
        r.set(0f, 0f, w, h)
        cv.drawRoundRect(r, w * 0.22f, w * 0.22f, plaque)
        val s = minOf(w, h * 0.80f)
        val ox = (w - s) / 2f
        val oy = h * 0.04f
        fun x(v: Float) = ox + v * s
        fun y(v: Float) = oy + v * s
        // antennes
        trait.strokeWidth = s * 0.04f
        cv.drawLine(x(0.36f), y(0.20f), x(0.27f), y(0.06f), trait)
        cv.drawLine(x(0.64f), y(0.20f), x(0.73f), y(0.06f), trait)
        // tête : demi-disque
        r.set(x(0.20f), y(0.14f), x(0.80f), y(0.70f))
        cv.drawArc(r, 180f, 180f, true, vert)
        // yeux
        cv.drawCircle(x(0.39f), y(0.36f), s * 0.055f, blanc)
        cv.drawCircle(x(0.61f), y(0.36f), s * 0.055f, blanc)
        cv.drawCircle(x(0.40f), y(0.37f), s * 0.025f, encre)
        cv.drawCircle(x(0.62f), y(0.37f), s * 0.025f, encre)
        // corps, bras, jambes
        r.set(x(0.20f), y(0.74f), x(0.80f), y(0.94f))
        cv.drawRoundRect(r, s * 0.07f, s * 0.07f, vert)
        r.set(x(0.04f), y(0.74f), x(0.15f), y(0.92f))
        cv.drawRoundRect(r, s * 0.05f, s * 0.05f, vert)
        r.set(x(0.85f), y(0.74f), x(0.96f), y(0.92f))
        cv.drawRoundRect(r, s * 0.05f, s * 0.05f, vert)
        r.set(x(0.30f), y(0.90f), x(0.44f), y(1.02f))
        cv.drawRoundRect(r, s * 0.05f, s * 0.05f, vertFonce)
        r.set(x(0.56f), y(0.90f), x(0.70f), y(1.02f))
        cv.drawRoundRect(r, s * 0.05f, s * 0.05f, vertFonce)
        // petit écran sur le ventre
        r.set(x(0.40f), y(0.79f), x(0.60f), y(0.87f))
        cv.drawRoundRect(r, s * 0.02f, s * 0.02f, encre)
        // légende
        legende.textSize = h * 0.13f
        cv.drawText("Android", w / 2f, h * 0.97f, legende)
    }
}
