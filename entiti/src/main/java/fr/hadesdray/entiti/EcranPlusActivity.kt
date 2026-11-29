package fr.hadesdray.entiti

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * « Écran en plus » du mur d'écrans : plein écran noir, sans menus, prêt à recevoir ce que montre le chef.
 * Se relie tout seul au chef (et se reconnecte après une coupure du Wi-Fi). Quitter : appui long caché de 5 s
 * dans le coin en bas à droite (menu : Séparer / Quitter ce mode), ou depuis le chef.
 */
class EcranPlusActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private var vue: TerminalVue? = null
    private var hote: FrameLayout? = null
    private var dialogue: AlertDialog? = null

    private val surveille = object : Runnable {
        override fun run() {
            // le chef a dit « Séparer » (ou ce rôle a été quitté, ou cette tablette est devenue chef) : on laisse la place
            val r = Mur.role(this@EcranPlusActivity)
            if (r.isEmpty() || Mur.chef != null) { startActivity(Intent(this@EcranPlusActivity, MainActivity::class.java)); finish(); return }
            if (Mur.mode(this@EcranPlusActivity) == "separer") { Mur.lancerSelonMode(applicationContext, "separer"); finish(); return }
            ui.postDelayed(this, 700)
        }
    }

    private val appui = Runnable { menuCache() }

    @Suppress("DEPRECATION")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Mur.demarrer(applicationContext)
        if (Mur.role(this).isEmpty() || Mur.chef != null) { startActivity(Intent(this, MainActivity::class.java)); finish(); return }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)
        val h = FrameLayout(this)   // 1.7.1 : plein écran complet, la zone abîmée ne concerne que l'écran physique du chef
        h.setBackgroundColor(0xFF000000.toInt())
        setContentView(h)
        hote = h
        // 1.7.0 : plus aucun dessin de scène ici, seulement l'image que le chef calcule pour cette tablette
        val v = TerminalVue(this)
        vue = v
        h.addView(v, FrameLayout.LayoutParams(-1, -1))
        // zone cachée en bas à droite : appui long de 5 secondes
        val zone = View(this)
        val t = (140 * resources.displayMetrics.density).toInt()
        val lp = FrameLayout.LayoutParams(t, t)
        lp.gravity = android.view.Gravity.BOTTOM or android.view.Gravity.END
        zone.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> ui.postDelayed(appui, 5000)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> ui.removeCallbacks(appui)
            }
            true
        }
        h.addView(zone, lp)
        // bouton rond « ≡ » toujours visible : ouvre le menu (séparer, réglages, quitter)
        val d = resources.displayMetrics.density
        val menu = android.widget.TextView(this)
        menu.text = "≡"; menu.setTextColor(0xFFFFFFFF.toInt()); menu.textSize = 26f; menu.gravity = android.view.Gravity.CENTER
        menu.background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(android.graphics.Color.argb(120, 20, 24, 34)); setStroke((1 * d).toInt(), android.graphics.Color.argb(150, 255, 255, 255)) }
        menu.contentDescription = "Menu d'Entiti"
        menu.setOnClickListener { menuCache() }
        menu.setOnLongClickListener { menuCache(); true }
        val lm = FrameLayout.LayoutParams((52 * d).toInt(), (52 * d).toInt())
        lm.gravity = android.view.Gravity.TOP or android.view.Gravity.END
        lm.setMargins((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
        h.addView(menu, lm)
        Mur.surProposition = { proposerRole() }
        immersif()
    }

    private var proposition: AlertDialog? = null

    /** Mode Robot : à son arrivée, la tablette choisit son rôle. */
    private fun proposerRole() {
        if (isFinishing) return
        proposition?.dismiss()
        val d = AlertDialog.Builder(this).setTitle("Cette tablette sert à quoi ?")
            .setMessage("Mode Robot : cette tablette peut montrer l'environnement visuel du décor, ou devenir un morceau du robot.")
            .setPositiveButton("Morceau du robot") { _, _ -> Mur.choisirRole("morceau") }
            .setNegativeButton("Environnement visuel") { _, _ -> Mur.choisirRole("env") }
            .setCancelable(false).create()
        proposition = d
        d.show(); ZoneAbimee.cadrer(this, d)
    }

    @Suppress("DEPRECATION")
    private fun immersif() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
    }

    private fun etatChef(): String {
        val m = Mur.moteur
        val sb = StringBuilder()
        val nom = m?.nomChef ?: ""
        sb.append("Chef : ").append(if (nom.isEmpty()) "inconnu" else nom).append(if (m?.lie == true) " (relié)" else " (liaison en cours)").append("\n")
        val n = m?.plan?.count { it.connecte && !it.detache } ?: 0
        sb.append("Tablettes sur le mur : ").append(n).append("\n")
        sb.append("Vue : ").append(if ((m?.zoom ?: 1.0) < 0.999) "réduite à " + Math.round((m?.zoom ?: 1.0) * 100) + " %" else "normale (100 %)")
        sb.append("\nPosture de cette tablette : ").append(Posture.nomFr(Posture.courante)).append(if (Posture.immobile) ", immobile" else "")
        val z = ZoneAbimee.fraction(this)
        if (z > 0f) sb.append("\nZone abîmée évitée sur cette tablette : ").append(Math.round(z * 100)).append(" % du bas")
        return sb.toString()
    }

    private fun menuCache() {
        if (isFinishing) return
        dialogue?.dismiss()
        val d = resources.displayMetrics.density
        val col = android.widget.LinearLayout(this)
        col.orientation = android.widget.LinearLayout.VERTICAL
        col.setPadding((16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
        val etat = android.widget.TextView(this)
        etat.text = etatChef(); etat.textSize = 15f
        col.addView(etat)
        var dlg: AlertDialog? = null
        fun bouton(t: String, a: () -> Unit) {
            val b = android.widget.Button(this)
            b.text = t; b.isAllCaps = false
            b.setOnClickListener { dlg?.dismiss(); a() }
            col.addView(b, android.widget.LinearLayout.LayoutParams(-1, -2))
        }
        bouton("Remettre la vue normale (zoom à 100 %)") {
            Log.i("EntitiZoom", "menu ≡ : retour à l'échelle 1 partout")
            val m = Mur.moteur; m?.zoom = 1.0; m?.zoomLocalJusqua = 0L; m?.surGeom?.invoke()
            Mur.client?.envoyer(org.json.JSONObject().put("t", "zoom").put("s", 1.0).put("ax", 0.0).put("ay", 0.0).put("f", true))
        }
        bouton("Ouvrir le menu Ma Maison sur cette tablette") {
            Log.i("EntitiGeste", "menu ≡ : demande du menu au chef")
            Mur.client?.envoyer(org.json.JSONObject().put("t", "menu"))
        }
        val sc = Mur.moteur?.scene ?: "bureau"
        fun scene(n: String) = Mur.client?.envoyer(org.json.JSONObject().put("t", "scene").put("s", n))
        if (Scenes.permises.size > 1) bouton("Scène : bureau" + (if (sc == "bureau") " (actuelle)" else "")) { scene("bureau") }
        if (Scenes.ok("hublot")) bouton("Scène : hublot" + (if (sc == "hublot") " (actuelle)" else "")) { scene("hublot") }
        if (Scenes.ok("circuit")) bouton("Scène : circuit" + (if (sc == "circuit") " (actuelle)" else "")) { scene("circuit") }
        if (Scenes.ok("robot")) bouton("Scène : robot" + (if (sc == "robot") " (actuelle)" else "")) { scene("robot") }
        if (sc == "hublot") {
            val th = Mur.moteur?.hub?.theme ?: "sous-marin"
            bouton("Hublot : passer au décor " + (if (th == "espace") "sous-marin" else "spatial")) { Mur.client?.envoyer(org.json.JSONObject().put("t", "hub").put("a", "theme").put("v", if (th == "espace") "sous-marin" else "espace")) }
            bouton("Hublot : spectateur plus loin (+10 cm)") { Mur.client?.envoyer(org.json.JSONObject().put("t", "hub").put("a", "dist").put("v", (Mur.moteur?.hub?.distance ?: 500.0) + 100.0)) }
            bouton("Hublot : spectateur plus près (−10 cm)") { Mur.client?.envoyer(org.json.JSONObject().put("t", "hub").put("a", "dist").put("v", (Mur.moteur?.hub?.distance ?: 500.0) - 100.0)) }
            val suit = Mur.moteur?.hub?.camId == Mur.moteur?.monId
            bouton(if (suit) "Cette tablette ne suit plus ma tête" else "Cette tablette suit ma tête (caméra avant)") { Mur.client?.envoyer(org.json.JSONObject().put("t", "hub").put("a", "camera").put("on", !suit)) }
        }
        bouton("Recaler les tablettes par un trait (une minute)") { Mur.client?.envoyer(org.json.JSONObject().put("t", "recalage")) }
        bouton("Séparer les tablettes") { Mur.demander("separer") }
        bouton("Réglages d'Entiti") {
            Mur.suspendreReveil(180000)
            startActivity(Intent(this, ReglagesActivity::class.java))
        }
        bouton("Page d'Entiti de cette tablette") {
            Mur.suspendreReveil(180000)
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            finish()
        }
        bouton("Quitter ce mode (cette tablette sort du mur)") { Mur.quitterRole(applicationContext); finish() }
        val defil = android.widget.ScrollView(this)
        defil.addView(col)
        dlg = AlertDialog.Builder(this).setTitle("Entiti").setView(defil).setNegativeButton("Fermer", null).create()
        dialogue = dlg
        dlg.show()
        ZoneAbimee.cadrer(this, dlg)
    }

    /** Essais automatiques (adb) : le même chemin que le pincement et le bouton ≡ d'un écran en plus. */
    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
        val a = i.getStringExtra("murEssai") ?: return
        i.removeExtra("murEssai")
        if (a.startsWith("liaison-") || a == "detecteur-visage") { LiaisonEssai.executer(a, i.getStringExtra("url") ?: "", this); return }
        val m = Mur.moteur ?: return
        when (a) {
            "zoom-client" -> {
                val v = VueMur.aimanter((i.getStringExtra("url")?.toDoubleOrNull() ?: 1.0).coerceIn(m.zoomMin(), 1.0))
                Log.i("EntitiZoom", "essai : pincement simulé sur l'écran en plus, échelle " + String.format("%.2f", v))
                m.zoom = v; m.zoomLocalJusqua = 0L; m.surGeom?.invoke()
                Mur.client?.envoyer(org.json.JSONObject().put("t", "zoom").put("s", v).put("ax", 0.0).put("ay", 0.0).put("f", true))
            }
            "menu-client" -> Mur.client?.envoyer(org.json.JSONObject().put("t", "menu"))
            "toucher-terminal" -> vue?.essaiToucher()
            "ouvrir-menu" -> menuCache()
            "camera-client" -> Mur.client?.envoyer(org.json.JSONObject().put("t", "hub").put("a", "camera").put("on", true))
            "scene-client" -> Mur.client?.envoyer(org.json.JSONObject().put("t", "scene").put("s", i.getStringExtra("url") ?: "bureau"))
            "role-client" -> { proposition?.dismiss(); Mur.choisirRole(i.getStringExtra("url") ?: "morceau") }
        }
    }

    override fun onResume() {
        super.onResume()
        PremierPlan.reprise(this)
        immersif()
        ui.removeCallbacks(surveille)
        ui.postDelayed(surveille, 700)
    }

    override fun onWindowFocusChanged(a: Boolean) { super.onWindowFocusChanged(a); if (a) immersif() }

    override fun onPause() {
        PremierPlan.pause(this)
        ui.removeCallbacks(surveille)
        ui.removeCallbacks(appui)
        super.onPause()
    }

    override fun onDestroy() {
        Mur.surProposition = null
        proposition?.dismiss()
        dialogue?.dismiss()
        super.onDestroy()
    }

    @Deprecated("Retour : ouvre le menu d'Entiti, jamais un écran vide")
    override fun onBackPressed() { menuCache() }
}

/** Au démarrage de la tablette : un « écran en plus » reprend tout seul sa place (noir, en attente du chef). */
class MurDemarrage : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Mur.migrer(c)
        if (Mur.role(c).isEmpty()) return
        Mur.demarrer(c)
        LiaisonService.synchroniser(c)
    }
}
