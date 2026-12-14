package fr.hadesdray.mamaison

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Réveil et extinction des PC de la maison, à distance. À appeler hors du fil de l'écran. */
object PcDistant {
    const val PORT_ECRAN = 47914

    fun hoteDe(base: String): String = base.removePrefix("http://").substringBefore(":")

    private fun octetsMac(mac: String): ByteArray? {
        val p = mac.split(':', '-').filter { it.isNotEmpty() }
        if (p.size != 6) return null
        return try { ByteArray(6) { p[it].toInt(16).toByte() } } catch (e: Exception) { null }
    }

    /** Diffusion de réseau (ex. 192.168.1.255) calculée depuis la connexion Wi-Fi. */
    private fun diffusion(c: Context): InetAddress? = try {
        val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION") val d = wm.dhcpInfo
        if (d == null || d.ipAddress == 0 || d.netmask == 0) null else {
            val b = (d.ipAddress and d.netmask) or d.netmask.inv()
            InetAddress.getByAddress(byteArrayOf((b and 0xff).toByte(), (b shr 8 and 0xff).toByte(), (b shr 16 and 0xff).toByte(), (b shr 24 and 0xff).toByte()))
        }
    } catch (e: Exception) { null }

    /** Paquet magique (Wake-on-LAN) sur les portes 9 et 7, en diffusion sur le réseau local. Renvoie le nombre d'envois réussis. */
    fun reveiller(c: Context, macs: String, ipConnue: String? = null): Int {
        var envois = 0
        val cibles = ArrayList<InetAddress>()
        try { cibles.add(InetAddress.getByName("255.255.255.255")) } catch (e: Exception) { }
        diffusion(c)?.let { cibles.add(it) }
        if (!ipConnue.isNullOrEmpty()) try { cibles.add(InetAddress.getByName(ipConnue)) } catch (e: Exception) { }
        for (m in macs.split(',').filter { it.isNotBlank() }) {
            val mac = octetsMac(m.trim()) ?: continue
            val trame = ByteArray(6 + 16 * 6)
            for (i in 0 until 6) trame[i] = 0xff.toByte()
            for (i in 0 until 16) System.arraycopy(mac, 0, trame, 6 + i * 6, 6)
            try {
                DatagramSocket().use { s ->
                    s.broadcast = true
                    for (cible in cibles) for (port in intArrayOf(9, 7)) {
                        try { s.send(DatagramPacket(trame, trame.size, cible, port)); envois++ } catch (e: Exception) { }
                    }
                }
            } catch (e: Exception) { }
        }
        return envois
    }

    /** Demande à la passerelle d'éteindre le PC (l'appli a déjà demandé confirmation). */
    fun eteindre(base: String): Boolean = try {
        val c = URL("$base/eteindre").openConnection() as HttpURLConnection
        c.connectTimeout = 4000; c.readTimeout = 10000
        c.requestMethod = "POST"; c.doOutput = true
        c.outputStream.use { it.write("{}".toByteArray()) }
        val ok = c.responseCode in 200..299
        c.disconnect()
        ok
    } catch (e: Exception) { false }

    /** Entiti PC (partage d'écran) est-il ouvert sur ce PC ? 0 = ne répond pas, 404 = trop ancien pour la commande, 200 = prêt. */
    fun etatEcran(hote: String): Int = Reseau.lireAvecCode("http://$hote:$PORT_ECRAN/etat", 2500).first
}

/**
 * Écran d'un PC de la maison, en plein écran, avec souris et clavier :
 * toucher = clic, double toucher = double clic, appui long = clic droit, glisser = souris, deux doigts = molette.
 * L'image vient d'Entiti PC (flux MJPEG, port 47914) ; les commandes partent vers le même programme, avec le code d'appairage.
 */
class EcranPcActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var hote: String
    private lateinit var th: Theme
    private lateinit var vue: ImageView
    private lateinit var etat: TextView
    private var bmp: Bitmap? = null
    @Volatile private var actif = false
    private var fil: Thread? = null
    private val envoi = Executors.newSingleThreadExecutor()
    private val deplacementEnCours = AtomicBoolean(false)
    private var codeDemande = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val prefs by lazy { getSharedPreferences("maison", Context.MODE_PRIVATE) }
    private fun code() = prefs.getString("pc_code|$hote", "") ?: ""

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        hote = intent.getStringExtra("hote") ?: ""
        val nom = intent.getStringExtra("nom") ?: "PC"
        th = Theme.choisi(prefs)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        val racine = LinearLayout(this)
        racine.orientation = LinearLayout.VERTICAL
        racine.setBackgroundColor(Color.BLACK)
        racine.fitsSystemWindows = true
        val barre = LinearLayout(this)
        barre.orientation = LinearLayout.HORIZONTAL
        barre.gravity = Gravity.CENTER_VERTICAL
        barre.setBackgroundColor(th.fond)
        barre.setPadding(dp(8), dp(4), dp(8), dp(4))
        fun bouton(icone: String, desc: String, action: () -> Unit) {
            val v = ImageView(this)
            v.setImageBitmap(Visuels.icone(this, th, icone))
            v.contentDescription = desc
            v.setPadding(dp(4), dp(4), dp(4), dp(4))
            v.isClickable = true
            v.setOnClickListener { action() }
            barre.addView(v, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        bouton("retour", "Retour") { finish() }
        val t = TextView(this)
        t.text = nom
        t.setTextColor(th.texte)
        t.textSize = 18f
        t.setTypeface(android.graphics.Typeface.SERIF, android.graphics.Typeface.BOLD)
        t.setPadding(dp(10), 0, dp(10), 0)
        barre.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        bouton("clavier", "Clavier") { clavier() }
        bouton("fermer", "Fermer l'écran du PC") { finish() }
        racine.addView(barre, LinearLayout.LayoutParams(-1, -2))
        etat = TextView(this)
        etat.setTextColor(th.gris)
        etat.textSize = 12f
        etat.gravity = Gravity.CENTER
        etat.setBackgroundColor(th.fond)
        etat.setPadding(dp(8), 0, dp(8), dp(4))
        etat.text = "Connexion à l'écran du PC…"
        racine.addView(etat, LinearLayout.LayoutParams(-1, -2))
        vue = ImageView(this)
        vue.scaleType = ImageView.ScaleType.FIT_CENTER
        vue.setBackgroundColor(Color.BLACK)
        racine.addView(vue, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(racine)
        brancherToucher()
    }

    override fun onResume() {
        super.onResume()
        actif = true
        fil = Thread { lireFlux() }.also { it.start() }
        if (code().isEmpty()) ui.postDelayed({ demanderCode() }, 600)
    }

    override fun onPause() {
        actif = false
        super.onPause()
    }

    override fun onDestroy() {
        actif = false
        envoi.shutdownNow()
        super.onDestroy()
    }

    // ---------- image ----------

    private fun montrer(t: String) { ui.post { if (!isFinishing) etat.text = t } }

    private fun ligne(ins: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = ins.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 300) return sb.toString()
            sb.append(c.toChar())
        }
    }

    private fun lireFlux() {
        val e = PcDistant.etatEcran(hote)
        if (e == 0) { montrer("Entiti PC ne répond pas. Ouvre Entiti PC sur le PC (il doit être allumé sur le même Wi-Fi)."); }
        else if (e == 404) montrer("Cet Entiti PC est trop ancien pour la souris et le clavier : remplace entiti_pc.py sur le PC.")
        while (actif) {
            try {
                val c = URL("http://$hote:${PcDistant.PORT_ECRAN}/flux").openConnection() as HttpURLConnection
                c.connectTimeout = 4000
                c.readTimeout = 10000
                val ins = BufferedInputStream(c.inputStream, 64 * 1024)
                var longueur = -1
                var premiere = true
                while (actif) {
                    val l = ligne(ins) ?: break
                    if (l.startsWith("Content-Length:", true)) longueur = l.substring(15).trim().toIntOrNull() ?: -1
                    else if (l.isEmpty() && longueur > 0) {
                        val buf = ByteArray(longueur)
                        var lu = 0
                        while (lu < longueur) { val n = ins.read(buf, lu, longueur - lu); if (n < 0) throw java.io.IOException("fin"); lu += n }
                        longueur = -1
                        val im = BitmapFactory.decodeByteArray(buf, 0, buf.size) ?: continue
                        val p = premiere
                        premiere = false
                        ui.post {
                            if (isFinishing) return@post
                            val ancien = bmp
                            bmp = im
                            vue.setImageBitmap(im)
                            if (p) etat.text = "Toucher = clic · double = double clic · appui long = clic droit · glisser = souris · deux doigts = molette"
                            ancien?.recycle()
                        }
                    }
                }
                c.disconnect()
            } catch (x: Exception) { }
            if (actif) { montrer("Reconnexion à l'écran du PC…"); try { Thread.sleep(1500) } catch (x: InterruptedException) { } }
        }
    }

    // ---------- commandes ----------

    private fun envoyer(o: JSONObject, deplacement: Boolean = false) {
        if (deplacement && !deplacementEnCours.compareAndSet(false, true)) return
        try {
            envoi.execute {
                try {
                    o.put("code", code())
                    val c = URL("http://$hote:${PcDistant.PORT_ECRAN}/commande").openConnection() as HttpURLConnection
                    c.connectTimeout = 3000; c.readTimeout = 4000
                    c.requestMethod = "POST"; c.doOutput = true
                    c.outputStream.use { it.write(o.toString().toByteArray()) }
                    val rep = c.responseCode
                    c.disconnect()
                    if (rep == 401) ui.post { if (!isFinishing) demanderCode(true) }
                    else if (rep == 429) montrer("Trop d'essais de code : attends une minute.")
                    else if (rep == 404) montrer("Entiti PC est trop ancien : remplace entiti_pc.py sur le PC.")
                    else if (rep >= 400) montrer("Le PC a refusé la commande.")
                } catch (e: Exception) { }
                finally { if (deplacement) deplacementEnCours.set(false) }
            }
        } catch (e: Exception) { if (deplacement) deplacementEnCours.set(false) }
    }

    private fun demanderCode(faux: Boolean = false) {
        if (codeDemande || isFinishing) return
        codeDemande = true
        val e = EditText(this)
        e.inputType = InputType.TYPE_CLASS_NUMBER
        e.hint = "6 chiffres"
        val cadre = FrameLayout(this)
        cadre.setPadding(dp(20), dp(8), dp(20), 0)
        cadre.addView(e)
        AlertDialog.Builder(this)
            .setTitle(if (faux) "Code faux" else "Code d'appairage")
            .setMessage("Tape le code affiché dans la fenêtre d'Entiti PC, sur le PC. Il est demandé une seule fois : l'appli le retient. Il est aussi dans le fichier code-appairage.txt, dans le dossier EntitiPC du PC.")
            .setView(cadre)
            .setPositiveButton("Valider") { _, _ -> prefs.edit().putString("pc_code|$hote", e.text.toString().trim()).apply(); codeDemande = false }
            .setNegativeButton("Annuler") { _, _ -> codeDemande = false }
            .setOnCancelListener { codeDemande = false }
            .afficher()
    }

    private fun clavier() {
        val racine = LinearLayout(this)
        racine.orientation = LinearLayout.VERTICAL
        racine.setPadding(dp(16), dp(8), dp(16), 0)
        val champ = EditText(this)
        champ.hint = "Texte à taper sur le PC"
        champ.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        racine.addView(champ)
        val grille = GridLayout(this)
        grille.columnCount = 4
        val touches = listOf(
            "Entrée" to "entree", "Effacer" to "retour", "Échap" to "echap", "Tab" to "tab",
            "←" to "gauche", "↑" to "haut", "↓" to "bas", "→" to "droite",
            "Suppr" to "suppr", "Début" to "debut", "Fin" to "fin", "Windows" to "windows",
            "Page ↑" to "pageprec", "Page ↓" to "pagesuiv", "Espace" to "espace", "F5" to "f5"
        )
        for ((lib, nom) in touches) {
            val b = android.widget.Button(this)
            b.text = lib
            b.isAllCaps = false
            b.textSize = 13f
            b.setOnClickListener { envoyer(JSONObject().put("action", "touche").put("touche", nom)) }
            val lp = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f))
            lp.width = 0
            grille.addView(b, lp)
        }
        racine.addView(grille)
        val sv = android.widget.ScrollView(this)
        sv.addView(racine)
        AlertDialog.Builder(this)
            .setTitle("Clavier du PC")
            .setView(sv)
            .setPositiveButton("Envoyer le texte") { _, _ -> if (champ.text.isNotEmpty()) envoyer(JSONObject().put("action", "texte").put("texte", champ.text.toString())) }
            .setNegativeButton("Fermer", null)
            .afficher()
    }

    // ---------- gestes ----------

    private fun fraction(x: Float, y: Float): Pair<Double, Double>? {
        val b = bmp ?: return null
        val s = min(vue.width.toFloat() / b.width, vue.height.toFloat() / b.height)
        val w = b.width * s
        val h = b.height * s
        val g = (vue.width - w) / 2f
        val hh = (vue.height - h) / 2f
        return Pair(((x - g) / w).coerceIn(0f, 1f).toDouble(), ((y - hh) / h).coerceIn(0f, 1f).toDouble())
    }

    private fun cmd(action: String, f: Pair<Double, Double>?) = JSONObject().put("action", action).also { if (f != null) it.put("x", f.first).put("y", f.second) }

    private fun brancherToucher() {
        var x0 = 0f; var y0 = 0f
        var bouge = false
        var deuxDoigts = false
        var longFait = false
        var ySuivi = 0f
        var dernierToucher = 0L
        var dernierMouv = 0L
        var clicEnAttente: Runnable? = null
        val seuil = dp(10).toFloat()
        val pas = dp(28).toFloat()
        val longue = Runnable {
            longFait = true
            fraction(x0, y0)?.let { envoyer(cmd("droit", it)) }
        }
        vue.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.x; y0 = e.y; bouge = false; deuxDoigts = false; longFait = false
                    ui.postDelayed(longue, 600)
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    deuxDoigts = true
                    ui.removeCallbacks(longue)
                    ySuivi = (e.getY(0) + e.getY(1)) / 2f
                }
                MotionEvent.ACTION_MOVE -> {
                    if (e.pointerCount >= 2) {
                        val m = (e.getY(0) + e.getY(1)) / 2f
                        if (abs(m - ySuivi) > pas) {
                            // doigts vers le haut = le contenu défile vers le bas (molette négative)
                            envoyer(JSONObject().put("action", "molette").put("pas", if (m < ySuivi) -1 else 1))
                            ySuivi = m
                        }
                    } else if (!deuxDoigts && !longFait) {
                        if (abs(e.x - x0) > seuil || abs(e.y - y0) > seuil) { bouge = true; ui.removeCallbacks(longue) }
                        val maintenant = System.currentTimeMillis()
                        if (bouge && maintenant - dernierMouv > 40) {
                            dernierMouv = maintenant
                            fraction(e.x, e.y)?.let { envoyer(cmd("deplacer", it), true) }
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    ui.removeCallbacks(longue)
                    if (!bouge && !deuxDoigts && !longFait) {
                        val f = fraction(e.x, e.y)
                        val maintenant = System.currentTimeMillis()
                        if (f != null) {
                            if (clicEnAttente != null && maintenant - dernierToucher < 350) {
                                ui.removeCallbacks(clicEnAttente!!)
                                clicEnAttente = null
                                envoyer(cmd("double", f))
                            } else {
                                val r = Runnable { clicEnAttente = null; envoyer(cmd("clic", f)) }
                                clicEnAttente = r
                                ui.postDelayed(r, 260)
                            }
                            dernierToucher = maintenant
                        }
                    }
                    v.performClick()
                }
                MotionEvent.ACTION_CANCEL -> ui.removeCallbacks(longue)
            }
            true
        }
    }
}
