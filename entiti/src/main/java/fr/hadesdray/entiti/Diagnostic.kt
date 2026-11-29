package fr.hadesdray.entiti

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

/**
 * Pilotage à distance de secours (le débogage sans fil se perd au redémarrage des appareils sans root) :
 * petit serveur HTTP sur le réseau local, port fixe 47950, réservé aux adresses privées et protégé par un code à 6 chiffres
 * généré une fois et affiché dans les Réglages.
 *   /etat?code=...      version, rôle, chef, zoom, mémoire, adresse IP
 *   /journal?code=...   300 dernières lignes du journal de l'appli
 *   /relancer?code=...  relance la liaison du mur (ajoute &dur=1 pour relancer toute l'appli)
 *   /zoom1?code=...     remet le zoom à 1 sur tout le mur
 */
object Diagnostic {
    const val PORT = 47950
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var serveur: ServerSocket? = null
    private val echecs = HashMap<String, MutableList<Long>>()

    fun code(c: Context): String {
        val p = c.getSharedPreferences("entiti", Context.MODE_PRIVATE)
        p.getString("diag_code", null)?.let { return it }
        val n = String.format("%06d", java.security.SecureRandom().nextInt(1000000))
        p.edit().putString("diag_code", n).apply()
        return n
    }

    fun adresseIp(): String = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull { !it.isLoopbackAddress && estPrivee(it.hostAddress ?: "") }?.hostAddress ?: "inconnue"
    } catch (e: Throwable) { "inconnue" }

    fun estPrivee(a: String): Boolean {
        if (a.startsWith("10.") || a.startsWith("192.168.") || a.startsWith("127.") || a.startsWith("169.254.")) return true
        if (a.startsWith("172.")) { val n = a.split(".").getOrNull(1)?.toIntOrNull() ?: return false; return n in 16..31 }
        return false
    }

    @Synchronized fun demarrer(c: Context) {
        if (serveur != null) return
        val app = c.applicationContext
        code(app)
        try {
            val s = ServerSocket().apply { reuseAddress = true; bind(java.net.InetSocketAddress(PORT)) }
            serveur = s
            Log.i("EntitiDiag", "serveur de diagnostic prêt, port " + PORT)
            Thread({
                while (serveur === s) {
                    val x = try { s.accept() } catch (e: Exception) { if (serveur === s) { Thread.sleep(300); continue } else break }
                    Thread({ servir(app, x) }, "entiti-diag").apply { isDaemon = true }.start()
                }
            }, "entiti-diag-accept").apply { isDaemon = true }.start()
        } catch (e: Throwable) { Log.i("EntitiDiag", "port " + PORT + " indisponible : " + e) }
    }

    @Synchronized fun arreter() { try { serveur?.close() } catch (e: Exception) { }; serveur = null }

    private fun reponse(x: Socket, code: Int, type: String, corps: String) {
        val b = corps.toByteArray(Charsets.UTF_8)
        val o = x.getOutputStream()
        o.write(("HTTP/1.1 " + code + " X\r\nContent-Type: " + type + "; charset=utf-8\r\nContent-Length: " + b.size + "\r\nConnection: close\r\n\r\n").toByteArray())
        o.write(b); o.flush()
    }

    private fun servir(c: Context, x: Socket) {
        try {
            x.soTimeout = 4000
            val ip = x.inetAddress.hostAddress ?: ""
            val ligne = x.getInputStream().bufferedReader().readLine() ?: return
            if (!estPrivee(ip)) { reponse(x, 403, "text/plain", "reseau local seulement"); return }
            val parts = ligne.split(" ")
            val url = parts.getOrNull(1) ?: "/"
            val chemin = url.substringBefore("?")
            val q = HashMap<String, String>()
            url.substringAfter("?", "").split("&").forEach { val k = it.substringBefore("="); if (k.isNotEmpty()) q[k] = it.substringAfter("=", "") }
            val now = System.currentTimeMillis()
            synchronized(echecs) {
                val l = echecs.getOrPut(ip) { ArrayList() }; l.removeAll { now - it > 60000 }
                if (l.size >= 8) { reponse(x, 429, "text/plain", "trop d'essais"); return }
                if (q["code"] != code(c)) { l.add(now); reponse(x, 401, "text/plain", "code invalide"); return }
            }
            when (chemin) {
                "/etat" -> reponse(x, 200, "application/json", etat(c).toString(2))
                "/journal" -> reponse(x, 200, "text/plain", journal())
                "/relancer" -> { reponse(x, 200, "text/plain", "relance"); relancer(c, q["dur"] == "1") }
                "/zoom1" -> { ui.post { zoom1() }; reponse(x, 200, "text/plain", "zoom remis a 1") }
                else -> reponse(x, 404, "text/plain", "/etat /journal /relancer /zoom1")
            }
        } catch (e: Throwable) { } finally { try { x.close() } catch (e: Exception) { } }
    }

    fun etat(c: Context): JSONObject {
        val m = Mur.moteur
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo(); am.getMemoryInfo(mi)
        val rt = Runtime.getRuntime()
        return JSONObject().put("version", try { c.packageManager.getPackageInfo(c.packageName, 0).versionName } catch (e: Throwable) { "?" })
            .put("code", MiseAJour.installee(c)).put("appareil", Build.MODEL).put("android", Build.VERSION.SDK_INT)
            .put("role", if (Mur.chef != null) "chef" else if (Mur.client != null) "ecran" else Mur.role(c).ifEmpty { "aucun" })
            .put("roleChoisi", Mur.role(c)).put("chef", m?.nomChef ?: "").put("mode", Mur.mode(c)).put("scene", m?.scene ?: "")
            .put("zoom", m?.zoom ?: 1.0).put("ip", adresseIp())
            .put("memoireLibreMo", mi.availMem / 1048576).put("memoireTotaleMo", mi.totalMem / 1048576).put("tasUtiliseMo", (rt.totalMemory() - rt.freeMemory()) / 1048576)
            .put("posture", Posture.courante).put("zoneAbimee", ZoneAbimee.fraction(c.applicationContext).toDouble())
            .put("tablettes", m?.plan?.count { it.connecte } ?: 0)
    }

    fun journal(): String {
        try {
            val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "300", "-v", "time"))
            val t = p.inputStream.bufferedReader().readText()
            if (t.isNotBlank()) return t
        } catch (e: Throwable) { }
        return Journal.dernieres(300).reversed().joinToString("\n")
    }

    private fun zoom1() {
        val ch = Mur.chef; val m = Mur.moteur ?: return
        Log.i("EntitiZoom", "diagnostic : zoom remis à 1")
        m.zoom = 1.0; m.zoomLocalJusqua = 0L; m.surGeom?.invoke()
        if (ch != null) ch.fixerZoom(1.0, 0.0, 0.0) else Mur.client?.envoyer(JSONObject().put("t", "zoom").put("s", 1.0).put("ax", 0.0).put("ay", 0.0).put("f", true))
    }

    fun relancer(c: Context, dur: Boolean) {
        val app = c.applicationContext
        Log.i("EntitiDiag", "relance demandée (" + (if (dur) "toute l'appli" else "liaison") + ")")
        ui.post {
            try {
                if (dur) {
                    val i = Intent(app, MurDemarrage::class.java).setAction("fr.hadesdray.entiti.RELANCE")
                    val pi = PendingIntent.getBroadcast(app, 9, i, PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))
                    (app.getSystemService(Context.ALARM_SERVICE) as AlarmManager).set(AlarmManager.RTC, System.currentTimeMillis() + 3000, pi)
                    ui.postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 600)
                } else {
                    val role = Mur.role(app)
                    Mur.arreter()
                    Mur.demarrer(app)
                    LiaisonService.synchroniser(app)
                    if (role.isEmpty()) return@post
                }
            } catch (e: Throwable) { }
        }
    }
}

/** Mise à jour automatique : au démarrage du service puis toutes les 30 minutes, sans action de l'utilisateur (sauf la confirmation d'installation d'Android). */
object AutoMaj {
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var boucle = false
    private const val PERIODE = 30 * 60 * 1000L

    fun demarrer(c: Context) {
        if (boucle) return
        boucle = true
        val app = c.applicationContext
        val r = object : Runnable { override fun run() { if (!boucle) return; verifier(app); ui.postDelayed(this, PERIODE) } }
        ui.postDelayed(r, 20000)
    }

    fun arreter() { boucle = false }

    fun urlApk(o: JSONObject): String {
        val abis = Build.SUPPORTED_ABIS.toList()
        val cle = if (abis.contains("arm64-v8a")) "apk_arm64-v8a" else if (abis.contains("armeabi-v7a")) "apk_armeabi-v7a" else "apk"
        return o.optString(cle).ifEmpty { o.optString("apk") }
    }

    fun verifier(c: Context) {
        Thread {
            try {
                Log.i("EntitiMaj", "vérification automatique de la version (installée : " + MiseAJour.installee(c) + ")")
                val o = MiseAJour.controlerEnFond(c)
                if (o == null) { Log.i("EntitiMaj", "à jour (ou pas de connexion)"); return@Thread }
                val p = c.getSharedPreferences("entiti", Context.MODE_PRIVATE)
                val code = o.optInt("code")
                // une tentative par version et par heure au plus
                if (p.getInt("maj_auto_code", 0) == code && System.currentTimeMillis() - p.getLong("maj_auto_t", 0L) < 3600000L) return@Thread
                p.edit().putInt("maj_auto_code", code).putLong("maj_auto_t", System.currentTimeMillis()).apply()
                val u = urlApk(o)
                Log.i("EntitiMaj", "nouvelle version " + o.optString("nom") + " : téléchargement")
                val octets = Reseau.octets(u, 60000) ?: run { Log.i("EntitiMaj", "téléchargement impossible"); return@Thread }
                if (octets.size < 1000000) { Log.i("EntitiMaj", "fichier trop petit, ignoré"); return@Thread }
                val d = java.io.File(c.cacheDir, "maj"); d.mkdirs(); val f = java.io.File(d, "entiti-maj.apk")
                f.writeBytes(octets)
                if (Build.VERSION.SDK_INT >= 26 && !c.packageManager.canRequestPackageInstalls()) { Log.i("EntitiMaj", "installation non autorisée : ouvrir Réglages > Entiti > installer des applis inconnues"); Journal.ajouter("Mise à jour prête mais installation non autorisée pour Entiti"); return@Thread }
                val uri = androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".fichiers", f)
                val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                Journal.ajouter("Mise à jour automatique " + o.optString("nom") + " : installation proposée")
                Log.i("EntitiMaj", "installation proposée")
                ui.post { Mur.ouvrirDepuisFond(c, i) }
            } catch (e: Throwable) { Log.i("EntitiMaj", "erreur : " + e) }
        }.apply { isDaemon = true }.start()
    }
}
