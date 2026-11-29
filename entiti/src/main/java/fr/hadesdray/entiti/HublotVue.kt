package fr.hadesdray.entiti

import android.content.Context
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.MotionEvent
import org.json.JSONObject

/** La vue OpenGL du mode Hublot : dessine le décor et transmet les touchers au chef (mêmes messages que le bureau). */
class HublotVue(ctx: Context, private val moteur: MurMoteur) : GLSurfaceView(ctx) {
    private val rendu = HublotRendu(ctx, moteur)
    private var bande = false
    private var dernierMouvement = 0L

    init {
        setEGLContextClientVersion(2)
        preserveEGLContextOnPause = false
        setRenderer(rendu)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val moi = moteur.moi() ?: return true
        val am = e.actionMasked
        if (am == MotionEvent.ACTION_DOWN) {
            val f = ZoneAbimee.fraction(context)
            bande = f > 0f && e.y > height * (1f - f)
        }
        if (bande) { if (am == MotionEvent.ACTION_UP || am == MotionEvent.ACTION_CANCEL) bande = false; return true }
        val k = when (am) { MotionEvent.ACTION_DOWN -> "d"; MotionEvent.ACTION_MOVE -> "m"; MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> "u"; else -> return true }
        val t = System.currentTimeMillis()
        if (k == "m") { if (t - dernierMouvement < 30) return true; dernierMouvement = t }
        if (k != "m") Log.i("EntitiGeste", "hublot : doigt " + k + " sur " + moi.nom)
        val a = MurGeo.versMur(moi, e.x.toDouble(), e.y.toDouble())
        Mur.envoyerPointeur(JSONObject().put("t", "toucher").put("k", k).put("x", a[0]).put("y", a[1]).put("ts", e.eventTime)
            .put("px", a[0]).put("py", a[1]).put("lx", a[0] - moi.cx).put("ly", a[1] - moi.cy), moteur.monId)
        return true
    }
}
