package fr.hadesdray.mamaison

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Veille de la tablette de salon : grosse horloge, date, météo ou température si on les connaît, et les photos de la maison
 * qui défilent doucement (celles du PC). Un toucher sur l'écran = retour. La nuit, l'écran devient noir.
 */
class Veille(private val act: Activity, private val hote: FrameLayout, private val passerelle: Passerelle,
             private val info: () -> String, private val ferme: () -> Unit) {

    private val ui = Handler(Looper.getMainLooper())
    private val d = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private val racine = FrameLayout(act)
    private val imgA = ImageView(act)
    private val imgB = ImageView(act)
    private val bloc = LinearLayout(act)
    private val heure = TextView(act)
    private val date = TextView(act)
    private val meteo = TextView(act)
    private var noir = false
    var visible = false
        private set

    private var urls: List<String> = emptyList()
    private var urlsLues = 0L
    private var chargement = false
    private var suivante: Bitmap? = null
    private var rang = 0

    private val tic = object : Runnable {
        override fun run() {
            if (!visible) return
            majTextes()
            ui.postDelayed(this, 5000)
        }
    }
    private val defiler = object : Runnable {
        override fun run() {
            if (!visible || noir) return
            afficherPhoto()
            ui.postDelayed(this, 12000)
        }
    }

    init {
        racine.setBackgroundColor(Color.BLACK)
        racine.visibility = View.GONE
        for (im in listOf(imgA, imgB)) {
            im.scaleType = ImageView.ScaleType.CENTER_CROP
            racine.addView(im, FrameLayout.LayoutParams(-1, -1))
        }
        imgB.alpha = 0f
        // voile sombre en bas pour garder l'heure lisible sur toutes les photos
        val voile = View(act)
        voile.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.TRANSPARENT, Color.argb(190, 0, 0, 0)))
        val lpv = FrameLayout.LayoutParams(-1, dp(260))
        lpv.gravity = Gravity.BOTTOM
        racine.addView(voile, lpv)
        bloc.orientation = LinearLayout.VERTICAL
        heure.setTextColor(Color.WHITE)
        heure.textSize = 96f
        heure.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        heure.setShadowLayer(10f, 0f, 0f, Color.BLACK)
        date.setTextColor(Color.WHITE)
        date.textSize = 28f
        date.setShadowLayer(8f, 0f, 0f, Color.BLACK)
        meteo.setTextColor(Color.parseColor("#DDDDDD"))
        meteo.textSize = 22f
        meteo.setShadowLayer(8f, 0f, 0f, Color.BLACK)
        bloc.addView(heure)
        bloc.addView(date)
        bloc.addView(meteo)
        val lpb = FrameLayout.LayoutParams(-2, -2)
        lpb.gravity = Gravity.BOTTOM or Gravity.START
        lpb.setMargins(dp(36), 0, dp(36), dp(28))
        racine.addView(bloc, lpb)
        // un toucher = retour
        racine.isClickable = true
        racine.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) { cacher(); ferme() }
            true
        }
        hote.addView(racine, FrameLayout.LayoutParams(-1, -1))
    }

    private fun majTextes() {
        val now = Date()
        heure.text = SimpleDateFormat("HH:mm", Locale.FRANCE).format(now)
        date.text = SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).format(now).replaceFirstChar { it.uppercase() }
        val m = info()
        meteo.text = m
        meteo.visibility = if (m.isEmpty()) View.GONE else View.VISIBLE
    }

    /** noirSeul = écran « éteint » de la nuit : rien d'affiché. */
    fun montrer(noirSeul: Boolean) {
        noir = noirSeul
        if (!visible) {
            visible = true
            racine.visibility = View.VISIBLE
            racine.bringToFront()
        }
        val c = if (noirSeul) View.GONE else View.VISIBLE
        bloc.visibility = c
        imgA.visibility = c
        imgB.visibility = c
        ui.removeCallbacks(tic)
        ui.removeCallbacks(defiler)
        if (!noirSeul) {
            majTextes()
            ui.postDelayed(tic, 5000)
            preparerPhotos()
            ui.postDelayed(defiler, 1500)
        }
    }

    fun changerNoir(noirSeul: Boolean) { if (visible && noirSeul != noir) montrer(noirSeul) }

    fun cacher() {
        if (!visible) return
        visible = false
        racine.visibility = View.GONE
        ui.removeCallbacksAndMessages(null)
    }

    fun liberer() { cacher(); imgA.setImageDrawable(null); imgB.setImageDrawable(null) }

    // ---- photos de la maison (celles du PC) ----

    private fun preparerPhotos() {
        if (chargement) return
        if (urls.isNotEmpty() && System.currentTimeMillis() - urlsLues < 6L * 3600 * 1000) return
        chargement = true
        thread {
            val trouvees = ArrayList<String>()
            try {
                val base = passerelle.trouver()
                if (base != null) {
                    val t = Reseau.lire("$base/racines?type=photos", 20000)
                    val tab = JSONObject(t ?: "{}").optJSONArray("racines")
                    if (tab != null) {
                        for (i in 0 until tab.length()) {
                            val o = tab.getJSONObject(i)
                            if (!o.optBoolean("connecte", true) || o.optBoolean("entier")) continue
                            collecter(base, o.optString("chemin"), 0, trouvees)
                            if (trouvees.size >= 60) break
                        }
                    }
                }
            } catch (e: Throwable) { }
            trouvees.shuffle()
            ui.post {
                chargement = false
                urls = trouvees.take(30)
                urlsLues = System.currentTimeMillis()
            }
        }
    }

    private fun collecter(base: String, chemin: String, prof: Int, sortie: MutableList<String>) {
        if (prof > 2 || sortie.size >= 60) return
        val t = Reseau.lire("$base/liste?type=photos&chemin=" + Reseau.encode(chemin), 15000) ?: return
        val o = try { JSONObject(t) } catch (e: Exception) { return }
        val fs = o.optJSONArray("fichiers")
        if (fs != null) for (i in 0 until minOf(fs.length(), 20)) sortie.add(base + "/fichier?chemin=" + Reseau.encode(fs.getJSONObject(i).optString("chemin")))
        val ds = o.optJSONArray("dossiers")
        if (ds != null) for (i in 0 until minOf(ds.length(), 6)) collecter(base, ds.getJSONObject(i).optString("chemin"), prof + 1, sortie)
    }

    private fun afficherPhoto() {
        if (urls.isEmpty()) return
        val lien = urls[rang % urls.size]
        rang++
        thread {
            val o = Reseau.octets(lien, 15000) ?: return@thread
            if (o.size > 12_000_000) return@thread
            val bmp = try {
                val b = BitmapFactory.Options()
                b.inJustDecodeBounds = true
                BitmapFactory.decodeByteArray(o, 0, o.size, b)
                var ech = 1
                while (b.outWidth / (ech * 2) >= 1400 && b.outHeight / (ech * 2) >= 800) ech *= 2
                val b2 = BitmapFactory.Options()
                b2.inSampleSize = ech
                BitmapFactory.decodeByteArray(o, 0, o.size, b2)
            } catch (e: Throwable) { null } ?: return@thread
            ui.post {
                if (!visible || noir) return@post
                imgB.setImageBitmap(bmp)
                imgB.alpha = 0f
                imgB.animate().alpha(1f).setDuration(1500).withEndAction {
                    imgA.setImageBitmap(bmp)
                    imgB.alpha = 0f
                }.start()
            }
        }
    }
}
