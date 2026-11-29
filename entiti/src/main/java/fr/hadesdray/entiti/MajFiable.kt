package fr.hadesdray.entiti

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Mémoire des derniers événements utiles à l'état de la tablette : autotest, réparations, mise à jour (gardée entre deux lancements). */
object Suivi {
    private val fmt = SimpleDateFormat("dd/MM HH:mm:ss", Locale.FRANCE)
    private fun p(c: Context) = c.getSharedPreferences("entiti", Context.MODE_PRIVATE)
    private fun maintenant() = fmt.format(Date())

    fun maj(c: Context, ok: Boolean, texte: String) {
        p(c).edit().putString("suivi_maj", maintenant() + (if (ok) " : réussi : " else " : échec : ") + texte).apply()
        Journal.ajouter("Mise à jour : " + texte)
        Log.i("EntitiMaj", (if (ok) "réussi : " else "échec : ") + texte)
    }

    fun majNote(c: Context, texte: String) {
        p(c).edit().putString("suivi_maj", maintenant() + " : en cours : " + texte).apply()
        Journal.ajouter("Mise à jour : " + texte)
        Log.i("EntitiMaj", "en cours : " + texte)
    }

    fun autotest(c: Context, texte: String) {
        p(c).edit().putString("suivi_auto", maintenant() + " : " + texte).apply()
        Log.i("EntitiAuto", texte)
    }

    fun reparation(c: Context, texte: String) {
        val l = (p(c).getString("suivi_repar", "") ?: "").split("\n").filter { it.isNotBlank() }.toMutableList()
        l.add(maintenant() + " : " + texte)
        while (l.size > 12) l.removeAt(0)
        p(c).edit().putString("suivi_repar", l.joinToString("\n")).apply()
        Journal.ajouter("Réparation automatique : " + texte)
        Log.i("EntitiAuto", "réparation : " + texte)
    }

    fun dernierMaj(c: Context): String = p(c).getString("suivi_maj", "aucune mise à jour tentée") ?: ""
    fun dernierAutotest(c: Context): String = p(c).getString("suivi_auto", "pas encore fait") ?: ""
    fun reparations(c: Context): List<String> = (p(c).getString("suivi_repar", "") ?: "").split("\n").filter { it.isNotBlank() }

    fun json(c: Context): JSONObject = JSONObject().put("autotest", dernierAutotest(c)).put("reparations", JSONArray(reparations(c)))
        .put("miseAJour", dernierMaj(c)).put("installee", MiseAJour.installee(c)).put("prete", p(c).getInt("maj_prete", 0))
        .put("disponible", MiseAJour.disponible(c)?.optString("nom") ?: "")

    fun texte(c: Context): String =
        "Version installée : " + (try { c.packageManager.getPackageInfo(c.packageName, 0).versionName } catch (e: Throwable) { "?" }) + " (code " + MiseAJour.installee(c) + ")\n" +
            "Dernier autotest : " + dernierAutotest(c) + "\n" +
            "Dernières réparations : " + (reparations(c).takeLast(4).joinToString("\n   ").ifEmpty { "aucune" }) + "\n" +
            "Dernière mise à jour : " + dernierMaj(c)
}

/**
 * Mise à jour fiable : vérification au démarrage du service, toutes les 30 minutes et tout de suite si l'autotest échoue.
 * Téléchargement avec reprise (en-tête Range), contrôle de la taille et de la somme sha256 (entiti-version.json), 4 essais puis
 * nouvel essai 5 minutes plus tard. À défaut d'Internet, le fichier est pris sur le chef (réseau local). Une fois le fichier prêt, un
 * grand bouton plein écran « Installer la mise à jour » reste affiché jusqu'à ce que la nouvelle version soit en place.
 */
object AutoMaj {
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var boucle = false
    @Volatile private var enCours = false
    @Volatile private var reessai = false
    private const val PERIODE = 30 * 60 * 1000L
    private const val REESSAI = 5 * 60 * 1000L

    class Source(val code: Int, val nom: String, val url: String, val taille: Long, val sha: String, val origine: String)

    fun demarrer(c: Context) {
        if (boucle) return
        boucle = true
        val app = c.applicationContext
        bilan(app)
        val r = object : Runnable { override fun run() { if (!boucle) return; verifier(app); ui.postDelayed(this, PERIODE) } }
        ui.postDelayed(r, 20000)
    }

    fun arreter() { boucle = false }

    /** Au démarrage : si une mise à jour était prête et que la version installée la rejoint, on le note et on range les fichiers. */
    private fun bilan(c: Context) {
        val p = c.getSharedPreferences("entiti", Context.MODE_PRIVATE)
        val prete = p.getInt("maj_prete", 0)
        if (prete > 0 && MiseAJour.installee(c) >= prete) {
            Suivi.maj(c, true, "version " + MiseAJour.installee(c) + " installée")
            p.edit().remove("maj_prete").apply()
            File(c.cacheDir, "maj").listFiles()?.forEach { it.delete() }
        }
    }

    /** Clé de la liste des versions pour cet appareil : la première architecture (dans l'ordre de préférence d'Android) qui a sa propre entrée. */
    fun cle(o: JSONObject, base: String): String = cleDepuis(Build.SUPPORTED_ABIS.toList(), o, base)

    fun cleDepuis(abis: List<String>, o: JSONObject, base: String): String {
        for (a in abis) if (o.has(base + "_" + a)) return base + "_" + a
        return base
    }

    fun urlApk(o: JSONObject): String = o.optString(cle(o, "apk")).ifEmpty { o.optString("apk") }

    fun source(o: JSONObject): Source {
        Log.i("EntitiMaj", "choix du fichier : " + cle(o, "apk") + " (architectures de l'appareil : " + Build.SUPPORTED_ABIS.joinToString(",") + ")")
        return source2(o)
    }

    private fun source2(o: JSONObject): Source = Source(o.optInt("code"), o.optString("nom"), urlApk(o),
        o.optLong(cle(o, "taille"), o.optLong("taille", 0L)), o.optString(cle(o, "sha256"), o.optString("sha256", "")).lowercase(), "Internet")

    fun verifier(c: Context, tout: Boolean = false) {
        if (enCours) return
        enCours = true
        val app = c.applicationContext
        Thread {
            try { passe(app) } catch (e: Throwable) { Suivi.maj(app, false, "erreur inattendue : " + e) } finally { enCours = false }
        }.apply { isDaemon = true }.start()
    }

    private fun passe(c: Context) {
        Log.i("EntitiMaj", "vérification automatique de la version (installée : " + MiseAJour.installee(c) + ")")
        val p = c.getSharedPreferences("entiti", Context.MODE_PRIVATE)
        val t0 = System.currentTimeMillis()
        val o = MiseAJour.controlerEnFond(c)
        val joint = p.getLong("maj_verifiee", 0L) >= t0
        var src: Source? = if (o != null) source(o) else null
        if (src == null && !joint) { src = depuisChef(c); if (src == null) { Log.i("EntitiMaj", "pas de connexion à la liste des versions ni au chef"); return } }
        if (src == null) { Log.i("EntitiMaj", "à jour"); return }
        if (src.code <= MiseAJour.installee(c)) { Log.i("EntitiMaj", "à jour"); return }
        Log.i("EntitiMaj", "nouvelle version " + src.nom + " (" + src.origine + ") : téléchargement")
        val f = File(File(c.cacheDir, "maj").apply { mkdirs() }, "entiti-" + src.code + ".apk")
        if (!(f.exists() && controler(f, src) == null)) {
            f.delete()
            var erreur = telecharger(c, src, f)
            if (erreur != null && src.origine == "Internet") {
                val s2 = depuisChef(c)
                if (s2 != null && s2.code == src.code) { Log.i("EntitiMaj", "Internet en échec : essai sur le chef"); erreur = telecharger(c, s2, f); if (erreur == null) src = s2 }
            }
            if (erreur != null) { Suivi.maj(c, false, erreur); planifierReessai(c); return }
        }
        p.edit().putInt("maj_prete", src.code).putString("maj_fichier", f.absolutePath).apply()
        Suivi.majNote(c, "version " + src.nom + " prête, installation à confirmer (bouton plein écran)")
        Log.i("EntitiMaj", "installation proposée")
        ui.post { proposer(c) }
        Mur.chef?.pousserMaj()
    }

    private fun planifierReessai(c: Context) {
        if (reessai) return
        reessai = true
        ui.postDelayed({ reessai = false; verifier(c) }, REESSAI)
    }

    /** Télécharge avec reprise ; renvoie null si le fichier est complet et vérifié, sinon la raison de l'échec. */
    fun telecharger(c: Context, s: Source, f: File): String? {
        val part = File(f.parentFile, f.name + ".part")
        var derniere = "inconnu"
        for (essai in 1..4) {
            try {
                var deja = if (part.exists()) part.length() else 0L
                if (s.taille > 0 && deja > s.taille) { part.delete(); deja = 0L }
                if (s.taille > 0 && deja == s.taille) break
                val cx = URL(s.url).openConnection() as HttpURLConnection
                cx.connectTimeout = 15000; cx.readTimeout = 20000
                if (deja > 0) cx.setRequestProperty("Range", "bytes=" + deja + "-")
                val rc = cx.responseCode
                if (rc == 416) { part.delete(); cx.disconnect(); throw java.io.IOException("reprise refusée, on repart de zéro") }
                if (rc != 200 && rc != 206) { cx.disconnect(); throw java.io.IOException("réponse " + rc) }
                val ajout = rc == 206
                if (deja > 0) Log.i("EntitiMaj", if (ajout) "reprise à " + deja + " octets" else "le serveur ne gère pas la reprise : on repart de zéro")
                FileOutputStream(part, ajout).use { out ->
                    cx.inputStream.use { inp ->
                        val buf = ByteArray(32768); var n: Int; var total = if (ajout) deja else 0L; var dernierLog = 0L
                        while (inp.read(buf).also { n = it } > 0) {
                            out.write(buf, 0, n); total += n
                            if (total - dernierLog > 2000000) { dernierLog = total; Log.i("EntitiMaj", "reçu " + total / 1024 + " Ko") }
                        }
                    }
                }
                cx.disconnect()
                if (s.taille > 0 && part.length() < s.taille) throw java.io.IOException("fichier coupé à " + part.length() + " octets")
                break
            } catch (e: Throwable) {
                derniere = e.message ?: e.toString()
                Log.i("EntitiMaj", "essai " + essai + " échoué : " + derniere)
                try { Thread.sleep(2000L * essai) } catch (x: InterruptedException) { }
            }
        }
        if (!part.exists()) return "téléchargement impossible : " + derniere
        val pb = controler(part, s)
        if (pb != null) { part.delete(); return pb }
        if (!part.renameTo(f)) return "fichier non renommé"
        return null
    }

    /** Taille, signature de fichier zip et somme sha256 ; renvoie null si tout est bon. */
    fun controler(f: File, s: Source): String? {
        if (f.length() < 1000000) return "fichier trop petit (" + f.length() + " octets)"
        if (s.taille > 0 && f.length() != s.taille) return "taille incorrecte : " + f.length() + " au lieu de " + s.taille
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(65536); var n: Int; while (i.read(b).also { n = it } > 0) d.update(b, 0, n) }
        val h = d.digest().joinToString("") { String.format("%02x", it) }
        if (s.sha.isNotEmpty() && h != s.sha) return "somme sha256 incorrecte : " + h.take(12) + " au lieu de " + s.sha.take(12)
        Log.i("EntitiMaj", "somme vérifiée (" + f.length() + " octets, sha256 " + h.take(12) + (if (s.sha.isEmpty()) ", aucune somme attendue" else ", conforme") + ")")
        return null
    }

    /** Mise à jour proposée par le chef sur le réseau local (pas d'Internet nécessaire). */
    fun depuisChef(c: Context): Source? {
        val a = Mur.client?.adresseCourante ?: return null
        return try {
            val cx = URL("http://" + a.first + ":" + Diagnostic.PORT + "/version").openConnection() as HttpURLConnection
            cx.connectTimeout = 4000; cx.readTimeout = 4000
            val t = if (cx.responseCode == 200) cx.inputStream.bufferedReader().readText() else null
            cx.disconnect()
            val o = JSONObject(t ?: return null)
            if (o.optInt("code") <= MiseAJour.installee(c)) return null
            Source(o.optInt("code"), o.optString("nom"), "http://" + a.first + ":" + Diagnostic.PORT + "/apk", o.optLong("taille"), o.optString("sha256").lowercase(), "chef")
        } catch (e: Throwable) { null }
    }

    /** Ouvre le grand bouton plein écran (relancé par l'autotest tant que la mise à jour n'est pas installée). */
    fun proposer(c: Context) {
        val p = c.getSharedPreferences("entiti", Context.MODE_PRIVATE)
        if (p.getInt("maj_prete", 0) <= MiseAJour.installee(c)) return
        Mur.ouvrirDepuisFond(c, Intent(c, InstallerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    fun enAttente(c: Context): Boolean =
        c.getSharedPreferences("entiti", Context.MODE_PRIVATE).getInt("maj_prete", 0) > MiseAJour.installee(c)
}

/** Plein écran : un seul grand bouton « Installer la mise à jour », gardé tant que la nouvelle version n'est pas installée. */
class InstallerActivity : Activity() {
    private var info: TextView? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val d = resources.displayMetrics.density
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Color.rgb(8, 12, 24)); setPadding((24 * d).toInt(), (24 * d).toInt(), (24 * d).toInt(), (24 * d).toInt()) }
        col.addView(TextView(this).apply { text = "Entiti : mise à jour prête"; textSize = 26f; setTextColor(Color.WHITE); gravity = Gravity.CENTER })
        val bouton = Button(this).apply {
            text = "Installer la mise à jour"; textSize = 34f; setPadding((30 * d).toInt(), (40 * d).toInt(), (30 * d).toInt(), (40 * d).toInt())
            setOnClickListener { installer() }
        }
        col.addView(bouton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (28 * d).toInt(); bottomMargin = (20 * d).toInt() })
        info = TextView(this).apply { textSize = 16f; setTextColor(Color.rgb(170, 190, 220)); gravity = Gravity.CENTER }
        col.addView(info)
        val cadre = CadreZone(this); cadre.addView(col, android.widget.FrameLayout.LayoutParams(-1, -1))
        setContentView(cadre)
    }

    override fun onNewIntent(i: Intent?) { super.onNewIntent(i); setIntent(i) }

    override fun onResume() {
        super.onResume()
        val p = getSharedPreferences("entiti", MODE_PRIVATE)
        if (MiseAJour.installee(this) >= p.getInt("maj_prete", 0)) { finish(); return }
        val f = File(p.getString("maj_fichier", "") ?: "")
        info?.text = if (f.exists()) "Appuie sur le bouton, puis sur « Installer » dans la fenêtre d'Android." else "Le fichier a disparu : nouveau téléchargement en cours."
        if (!f.exists()) AutoMaj.verifier(this)
    }

    private fun installer() {
        val p = getSharedPreferences("entiti", MODE_PRIVATE)
        val f = File(p.getString("maj_fichier", "") ?: "")
        if (!f.exists()) { info?.text = "Le fichier a disparu : nouveau téléchargement."; AutoMaj.verifier(this); return }
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            info?.text = "Autorise d'abord Entiti à installer des applis, puis reviens ici."
            try { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + packageName))) } catch (e: Throwable) { }
            return
        }
        if (Build.VERSION.SDK_INT < 26 && Settings.Secure.getInt(contentResolver, Settings.Secure.INSTALL_NON_MARKET_APPS, 0) == 0) {
            info?.text = "Android bloque les applis hors Play Store : autorise « Sources inconnues » dans la page qui s'ouvre, puis reviens ici."
            try { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) } catch (e: Throwable) { }
            return
        }
        try {
            val i = Intent(Intent.ACTION_VIEW)
            if (Build.VERSION.SDK_INT >= 24) {
                val uri = androidx.core.content.FileProvider.getUriForFile(this, packageName + ".fichiers", f)
                i.setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                // Android 6 : l'installeur ne lit pas les adresses content:// ; on passe par le dossier externe de l'appli (lisible par lui)
                val ext = externalCacheDir ?: cacheDir
                val g = File(ext, "entiti-maj.apk"); f.copyTo(g, true); g.setReadable(true, false)
                i.setDataAndType(Uri.fromFile(g), "application/vnd.android.package-archive")
            }
            startActivity(i)
            Log.i("EntitiMaj", "installation lancée")
            Journal.ajouter("Installation lancée par le bouton")
        } catch (e: Throwable) { info?.text = "Installation impossible : " + e; Suivi.maj(this, false, "installation impossible : " + e) }
    }
}
