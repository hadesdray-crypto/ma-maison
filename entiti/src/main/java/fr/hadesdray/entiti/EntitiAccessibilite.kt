package fr.hadesdray.entiti

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/** Rejoue sur cette tablette les touchers faits sur la fenêtre d'appli du mur (dispatchGesture, Android 7 et plus). Ne lit rien à l'écran. */
class EntitiAccessibilite : AccessibilityService() {
    companion object {
        @Volatile var instance: EntitiAccessibilite? = null

        /** Le service est-il coché dans les réglages d'accessibilité ? */
        fun activee(c: Context): Boolean = try {
            val s = android.provider.Settings.Secure.getString(c.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            s.contains(c.packageName + "/" + EntitiAccessibilite::class.java.name) || s.contains(c.packageName + "/." + EntitiAccessibilite::class.java.simpleName)
        } catch (e: Throwable) { false }
    }

    override fun onServiceConnected() { instance = this; Log.i("MaisonMur", "accessibilité : service connecté") }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onUnbind(i: Intent?): Boolean { instance = null; return super.onUnbind(i) }
    override fun onDestroy() { instance = null; super.onDestroy() }

    fun rejouer(g: GesteAppli.Geste, w: Int, h: Int) {
        if (Build.VERSION.SDK_INT < 24) { Log.i("MaisonMur", "appli : toucher impossible avant Android 7"); return }
        try {
            val p = Path()
            var x0 = 0f; var y0 = 0f
            for ((i, pt) in g.points.withIndex()) {
                val x = (pt.u * w).toFloat().coerceIn(1f, Math.max(2f, w - 2f)); val y = (pt.v * h).toFloat().coerceIn(1f, Math.max(2f, h - 2f))
                if (i == 0) { p.moveTo(x, y); x0 = x; y0 = y } else p.lineTo(x, y)
            }
            val sd = GestureDescription.StrokeDescription(p, 0L, Math.max(1L, g.duree))
            val ok = dispatchGesture(GestureDescription.Builder().addStroke(sd).build(), object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { Log.i("MaisonMur", "appli : geste rejoué (" + g.genre + ") en " + x0.toInt() + "," + y0.toInt()) }
                override fun onCancelled(d: GestureDescription?) { Log.i("MaisonMur", "appli : geste annulé par Android (" + g.genre + ")") }
            }, null)
            if (!ok) Log.i("MaisonMur", "appli : geste refusé par Android")
        } catch (e: Throwable) { Log.i("MaisonMur", "appli : geste impossible $e") }
    }
}
