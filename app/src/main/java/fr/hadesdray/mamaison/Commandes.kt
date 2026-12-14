package fr.hadesdray.mamaison

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Mémoire de « là où on s'était arrêté » dans chaque vidéo. */
object Reprises {
    private fun prefs(c: Context) = c.getSharedPreferences("reprises", Context.MODE_PRIVATE)

    fun cle(lien: String): String {
        val u = try { android.net.Uri.parse(lien) } catch (e: Throwable) { null }
        val v = try { u?.getQueryParameter("chemin") ?: u?.getQueryParameter("u") } catch (e: Throwable) { null }
        return "r" + (v ?: lien.substringAfter("://")).hashCode()
    }

    fun actif(c: Context): Boolean = c.getSharedPreferences("maison", Context.MODE_PRIVATE).getBoolean("reprise_auto", true)

    fun lire(c: Context, lien: String): Long {
        if (!actif(c) || !lien.startsWith("http")) return 0L
        return prefs(c).getLong(cle(lien), 0L)
    }

    fun ecrire(c: Context, lien: String, pos: Long, duree: Long) {
        if (!lien.startsWith("http") || duree <= 0) return
        val k = cle(lien)
        val e = prefs(c).edit()
        val reprise = !(pos < 15_000 || pos > duree - 45_000)
        if (reprise) e.putLong(k, pos) else e.remove(k)
        // la vidéo qu'on regardait en dernier, pour le bouton « Reprendre » de l'accueil
        if (prefs(c).getString("dernier_lien", "") == lien) e.putLong("dernier_pos", if (reprise) pos else 0L)
        e.apply()
    }

    /** Note la vidéo qui vient d'être ouverte (nom affiché sur l'accueil). */
    fun noter(c: Context, lien: String, nom: String) {
        if (!lien.startsWith("http")) return
        prefs(c).edit().putString("dernier_lien", lien).putString("dernier_nom", nom).putLong("dernier_pos", lire(c, lien)).apply()
    }

    class Derniere(val lien: String, val nom: String, val pos: Long)

    /** Dernière vidéo commencée et pas finie (null s'il n'y en a pas). */
    fun derniere(c: Context): Derniere? {
        val p = prefs(c)
        val lien = p.getString("dernier_lien", "") ?: ""
        val pos = p.getLong("dernier_pos", 0L)
        if (lien.isEmpty() || pos <= 0L || !actif(c)) return null
        return Derniere(lien, p.getString("dernier_nom", "") ?: "", pos)
    }
}

/**
 * Commandes en plus du lecteur (les mêmes pour ExoPlayer et VLC) : sauts de 10 et 30 secondes, glissement
 * pour la luminosité (à gauche) et le volume (à droite), double toucher pour sauter, verrouillage de
 * l'écran tactile, minuterie de mise en veille, reprise là où on s'était arrêté.
 */
class Commandes(private val act: Activity, private val cadre: FrameLayout) {
    var pilote: () -> Pilote? = { null }
    var lienCourant: () -> String? = { null }
    var toucherSimple: () -> Unit = { }
    var verrouille: (Boolean) -> Unit = { }
    var terminer: () -> Unit = { }
    var suiteChangee: () -> Unit = { }
    var surAction: () -> Unit = { }

    private val prefs = act.getSharedPreferences("maison", Context.MODE_PRIVATE)
    private val d = act.resources.displayMetrics.density
    private val ech = if (act.resources.configuration.smallestScreenWidthDp >= 600) 1.25f else 1f
    private val ui = Handler(Looper.getMainLooper())
    private val audio = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private fun dp(v: Int) = (v * d).toInt()

    val zone = View(act)
    val bande = LinearLayout(act)
    private val indic = TextView(act)
    private val banniere = LinearLayout(act)
    private val texteBanniere = TextView(act)
    private val deverrou = Button(act)
    private var bloque = false
    private var libere = false
    private var luminosite = -1f
    private var cumul = 0f
    private var mode = 0 // 0 rien, 1 luminosité, 2 volume
    private var fin = 0L // minuterie : heure d'arrêt (horloge du système), 0 = aucune
    private var finVideo = false
    private var derniereIndic = ""

    val verrou: Boolean get() = bloque
    var suiteAuto: Boolean
        get() = prefs.getBoolean("suite_auto", true)
        set(v) { prefs.edit().putBoolean("suite_auto", v).apply(); suiteChangee() }
    var repriseAuto: Boolean
        get() = prefs.getBoolean("reprise_auto", true)
        set(v) { prefs.edit().putBoolean("reprise_auto", v).apply() }

    private val masquerIndic = Runnable { indic.visibility = View.GONE }
    private val masquerBanniere = Runnable { banniere.visibility = View.GONE }
    private val masquerDeverrou = Runnable { deverrou.visibility = View.GONE }

    private val tic = object : Runnable {
        override fun run() {
            if (libere) return
            sauvegarder()
            if (fin > 0 && SystemClock.elapsedRealtime() >= fin) { fin = 0; minuterieFinie(); return }
            ui.postDelayed(this, 4000)
        }
    }

    private fun fond(c: Int, r: Int = 12): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(c)
        g.cornerRadius = dp(r).toFloat()
        return g
    }

    private fun petit(t: String, action: () -> Unit): Button {
        val b = Button(act)
        b.isAllCaps = false
        b.text = t
        b.textSize = 15f * ech
        b.setTextColor(Color.WHITE)
        b.background = fond(Color.argb(170, 0, 0, 0))
        b.minHeight = dp(44)
        b.minimumHeight = dp(44)
        b.minWidth = dp(56)
        b.minimumWidth = dp(56)
        b.setPadding(dp(12), dp(4), dp(12), dp(4))
        b.setOnClickListener { surAction(); action() }
        return b
    }

    init {
        // Zone de gestes : au milieu de l'image, sans recouvrir les commandes du bas ni celles du haut
        val lpz = FrameLayout.LayoutParams(-1, -1)
        lpz.topMargin = dp(150)
        lpz.bottomMargin = dp(96)
        cadre.addView(zone, lpz)
        val detecteur = GestureDetector(act, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { if (!bloque) toucherSimple() else montrerDeverrou(); return true }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (bloque) { montrerDeverrou(); return true }
                val l = zone.width.coerceAtLeast(1)
                when {
                    e.x < l / 3f -> sauter(-10_000)
                    e.x > l * 2f / 3f -> sauter(10_000)
                    else -> toucherSimple()
                }
                return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (bloque || e1 == null) return false
                if (mode == 0) {
                    if (Math.abs(dy) < Math.abs(dx) * 1.2f || Math.abs(e2.y - e1.y) < dp(14)) return false
                    mode = if (e1.x < zone.width / 2f) 1 else 2
                    cumul = 0f
                    if (mode == 1 && luminosite < 0) luminosite = lumActuelle()
                }
                val h = (cadre.height - dp(246)).coerceAtLeast(dp(120)).toFloat()
                val delta = dy / h * 1.3f
                if (mode == 1) {
                    luminosite = (luminosite + delta).coerceIn(0.02f, 1f)
                    val lp = act.window.attributes
                    lp.screenBrightness = luminosite
                    act.window.attributes = lp
                    montrerIndic("Luminosité " + Math.round(luminosite * 100) + " %")
                } else {
                    cumul += delta * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val pas = cumul.toInt()
                    if (pas != 0) {
                        cumul -= pas
                        val v = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) + pas).coerceIn(0, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                    }
                    montrerIndic("Volume " + Math.round(audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) + " %")
                }
                return true
            }
        })
        detecteur.setIsLongpressEnabled(false)
        zone.setOnTouchListener { _, ev ->
            val r = detecteur.onTouchEvent(ev)
            if (ev.action == MotionEvent.ACTION_UP || ev.action == MotionEvent.ACTION_CANCEL) mode = 0
            r
        }

        // Boutons du haut : sauts, minuterie, verrouillage
        bande.orientation = LinearLayout.VERTICAL
        val r1 = LinearLayout(act)
        r1.orientation = LinearLayout.HORIZONTAL
        for ((t, ms) in listOf("−30 s" to -30_000L, "−10 s" to -10_000L, "+10 s" to 10_000L, "+30 s" to 30_000L)) {
            val b = petit(t) { sauter(ms) }
            b.contentDescription = if (ms < 0) "Reculer de ${-ms / 1000} secondes" else "Avancer de ${ms / 1000} secondes"
            Habillage.iconeBouton(act, b, if (ms < 0) "recule" else "avance", 22)
            val lp = LinearLayout.LayoutParams(-2, -2)
            lp.rightMargin = dp(6)
            r1.addView(b, lp)
        }
        bande.addView(r1)
        val r2 = LinearLayout(act)
        r2.orientation = LinearLayout.HORIZONTAL
        val bm = petit("Minuterie") { ouvrirMinuterie() }
        bm.contentDescription = "Minuterie de mise en veille"
        Habillage.iconeBouton(act, bm, "horloge", 22)
        val bv = petit("Verrouiller") { verrouille(true) }
        bv.contentDescription = "Verrouiller l'écran tactile"
        Habillage.iconeBouton(act, bv, "cadenas", 22)
        val lp2 = LinearLayout.LayoutParams(-2, -2)
        lp2.rightMargin = dp(6)
        lp2.topMargin = dp(6)
        r2.addView(bm, lp2)
        r2.addView(bv, lp2)
        bande.addView(r2)
        val lpb = FrameLayout.LayoutParams(-2, -2)
        lpb.gravity = Gravity.TOP or Gravity.START
        lpb.topMargin = dp(58)
        lpb.leftMargin = dp(12)
        cadre.addView(bande, lpb)

        // Indication au centre (luminosité, volume, saut)
        indic.setTextColor(Color.WHITE)
        indic.textSize = 22f * ech
        indic.gravity = Gravity.CENTER
        indic.setPadding(dp(18), dp(10), dp(18), dp(10))
        indic.background = fond(Color.argb(190, 0, 0, 0), 16)
        indic.visibility = View.GONE
        val lpi = FrameLayout.LayoutParams(-2, -2)
        lpi.gravity = Gravity.CENTER
        cadre.addView(indic, lpi)

        // Bandeau de reprise
        banniere.orientation = LinearLayout.HORIZONTAL
        banniere.gravity = Gravity.CENTER_VERTICAL
        banniere.background = fond(Color.argb(210, 0, 0, 0), 16)
        banniere.setPadding(dp(16), dp(6), dp(8), dp(6))
        texteBanniere.setTextColor(Color.WHITE)
        texteBanniere.textSize = 16f * ech
        banniere.addView(texteBanniere, LinearLayout.LayoutParams(-2, -2))
        val rec = petit("Recommencer") { pilote()?.aller(0); banniere.visibility = View.GONE }
        Habillage.iconeBouton(act, rec, "boucle", 22)
        val lpr = LinearLayout.LayoutParams(-2, -2)
        lpr.leftMargin = dp(10)
        banniere.addView(rec, lpr)
        banniere.visibility = View.GONE
        val lpbn = FrameLayout.LayoutParams(-2, -2)
        lpbn.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lpbn.bottomMargin = dp(104)
        cadre.addView(banniere, lpbn)

        // Déverrouillage : toucher l'écran fait apparaître ce bouton, il faut le maintenir appuyé
        deverrou.isAllCaps = false
        deverrou.text = "Maintiens ici pour déverrouiller"
        deverrou.textSize = 17f * ech
        deverrou.setTextColor(Color.WHITE)
        deverrou.background = fond(Color.argb(220, 30, 30, 30), 20)
        deverrou.minHeight = dp(56)
        deverrou.minimumHeight = dp(56)
        deverrou.setPadding(dp(22), dp(8), dp(22), dp(8))
        deverrou.visibility = View.GONE
        deverrou.setOnLongClickListener { verrouille(false); true }
        deverrou.setOnClickListener { texteTemporaire("Maintiens le bouton appuyé une seconde") }
        val lpd = FrameLayout.LayoutParams(-2, -2)
        lpd.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lpd.bottomMargin = dp(70)
        cadre.addView(deverrou, lpd)

        ui.postDelayed(tic, 4000)
    }

    /** À rappeler quand le lecteur ajoute ses propres vues : nos commandes repassent au-dessus. */
    fun monter() {
        cadre.bringChildToFront(zone)
        cadre.bringChildToFront(bande)
        cadre.bringChildToFront(banniere)
        cadre.bringChildToFront(indic)
        cadre.bringChildToFront(deverrou)
    }

    private fun lumActuelle(): Float {
        val w = act.window.attributes.screenBrightness
        if (w >= 0) return w
        return try { android.provider.Settings.System.getInt(act.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f } catch (e: Throwable) { 0.5f }
    }

    private fun texteTemporaire(t: String) = montrerIndic(t)

    private fun montrerIndic(t: String) {
        if (t != derniereIndic) android.util.Log.i("MaisonLecteur", "indication : $t")
        derniereIndic = t
        indic.text = t
        indic.visibility = View.VISIBLE
        ui.removeCallbacks(masquerIndic)
        ui.postDelayed(masquerIndic, 1800)
    }

    fun sauter(ms: Long) {
        val p = pilote() ?: return
        val duree = p.duree()
        var cible = p.position() + ms
        if (cible < 0) cible = 0
        if (duree > 0 && cible > duree - 1000) cible = duree - 1000
        p.aller(cible)
        montrerIndic((if (ms > 0) "+" else "−") + Math.abs(ms / 1000) + " s   " + LecteurVlc.temps(cible))
    }

    // ---- verrouillage de l'écran tactile ----

    fun poserVerrou(actif: Boolean) {
        bloque = actif
        val lp = zone.layoutParams as FrameLayout.LayoutParams
        if (actif) { lp.topMargin = 0; lp.bottomMargin = 0 } else { lp.topMargin = dp(150); lp.bottomMargin = dp(96) }
        zone.layoutParams = lp
        bande.visibility = if (actif) View.GONE else bande.visibility
        banniere.visibility = View.GONE
        if (actif) {
            monter()
            montrerIndic("Écran verrouillé")
            montrerDeverrou()
        } else {
            deverrou.visibility = View.GONE
            montrerIndic("Écran déverrouillé")
        }
    }

    private fun montrerDeverrou() {
        deverrou.visibility = View.VISIBLE
        ui.removeCallbacks(masquerDeverrou)
        ui.postDelayed(masquerDeverrou, 7000)
    }

    // ---- minuterie de mise en veille ----

    private var ouvrirMenuMinuterie: () -> Unit = { }
    fun surMinuterie(f: () -> Unit) { ouvrirMenuMinuterie = f }
    private fun ouvrirMinuterie() = ouvrirMenuMinuterie()

    fun minuterieRestante(): String {
        if (finVideo) return "à la fin de la vidéo"
        if (fin <= 0) return "Aucune"
        val m = ((fin - SystemClock.elapsedRealtime()) / 60000).toInt() + 1
        return "dans $m min"
    }

    /** minutes = 0 : annuler ; -1 : à la fin de la vidéo en cours. */
    fun programmer(minutes: Int) {
        finVideo = false
        fin = 0
        if (minutes > 0) fin = SystemClock.elapsedRealtime() + minutes * 60_000L
        if (minutes < 0) {
            val p = pilote()
            val duree = p?.duree() ?: 0L
            if (p != null && duree > 0) {
                val reste = ((duree - p.position()) / p.vitesse().coerceAtLeast(0.1f)).toLong()
                fin = SystemClock.elapsedRealtime() + reste + 1500
                finVideo = true
            }
        }
        montrerIndic(if (fin > 0) "Mise en veille " + minuterieRestante() else "Minuterie annulée")
    }

    private fun minuterieFinie() {
        finVideo = false
        sauvegarder()
        terminer()
    }

    // ---- reprise ----

    private fun sauvegarder() {
        if (!Reprises.actif(act)) return
        val p = pilote() ?: return
        val lien = lienCourant() ?: return
        Reprises.ecrire(act, lien, p.position(), p.duree())
    }

    fun annoncerReprise(ms: Long) {
        if (ms <= 0) return
        texteBanniere.text = "Reprise à " + LecteurVlc.temps(ms)
        banniere.visibility = View.VISIBLE
        ui.removeCallbacks(masquerBanniere)
        ui.postDelayed(masquerBanniere, 8000)
    }

    fun arreter() { sauvegarder() }

    fun liberer() {
        sauvegarder()
        libere = true
        ui.removeCallbacksAndMessages(null)
        if (luminosite >= 0) {
            val lp = act.window.attributes
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            act.window.attributes = lp
        }
    }
}
