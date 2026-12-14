package fr.hadesdray.mamaison

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Vérification des vidéos : parcourt tous les supports connus (disques des PC, partages Windows, serveurs de médias, téléphones)
 * et contrôle que chaque vidéo s'ouvre (lecture des premiers octets). Un disque absent est noté « non connecté », sans erreur en masse.
 */
object VerifVideos {

    class Mauvaise(val nom: String, val cle: String, val support: String, val dossier: String) {
        val id: String get() = "$cle|$nom|$dossier"
    }

    class Support(val cle: String, val defaut: String, val connecte: Boolean, val nb: Int, val ok: Int, val note: String) {
        val nom: String get() = Supports.nom(cle, defaut)
    }

    class Etat(val date: Long, val total: Int, val ok: Int, val nonControlees: Int, val mauvaises: List<Mauvaise>, val supports: List<Support>) {
        /** Liste complète des vidéos trouvées, pour garder l'écran « Toutes les vidéos » à jour (non gardée entre deux lancements). */
        @Volatile var resultat: ToutesVideos.Resultat? = null
    }

    @Volatile var enCours = false
        private set

    private fun prefs(c: Context) = c.getSharedPreferences("maison", Context.MODE_PRIVATE)

    /** Le contrôle de chaque jour est actif : par défaut dès qu'une première vérification a eu lieu, sauf si l'utilisateur l'a coupé. */
    fun autoActive(c: Context) = prefs(c).getBoolean("verif_auto", prefs(c).contains("verif_derniere"))
    fun regler(c: Context, actif: Boolean) { prefs(c).edit().putBoolean("verif_auto", actif).apply() }

    /** La vérification de chaque jour est due ? (plus de 23 heures depuis la dernière) */
    fun due(c: Context): Boolean =
        autoActive(c) && System.currentTimeMillis() - prefs(c).getLong("verif_derniere", 0L) > 23L * 3600_000

    fun lire(c: Context): Etat? {
        val t = prefs(c).getString("verif_videos", null) ?: return null
        return try {
            val o = JSONObject(t)
            val m = o.getJSONArray("mauvaises")
            val s = o.getJSONArray("supports")
            Etat(o.getLong("date"), o.getInt("total"), o.getInt("ok"), o.optInt("nonControlees"),
                (0 until m.length()).map { val x = m.getJSONObject(it); Mauvaise(x.getString("nom"), x.getString("cle"), x.getString("support"), x.optString("dossier")) },
                (0 until s.length()).map { val x = s.getJSONObject(it); Support(x.getString("cle"), x.getString("defaut"), x.getBoolean("connecte"), x.getInt("nb"), x.getInt("ok"), x.optString("note")) })
        } catch (e: Exception) { null }
    }

    private fun garder(c: Context, e: Etat) {
        val m = JSONArray()
        for (x in e.mauvaises.take(500)) m.put(JSONObject().put("nom", x.nom).put("cle", x.cle).put("support", x.support).put("dossier", x.dossier))
        val s = JSONArray()
        for (x in e.supports) s.put(JSONObject().put("cle", x.cle).put("defaut", x.defaut).put("connecte", x.connecte).put("nb", x.nb).put("ok", x.ok).put("note", x.note))
        val o = JSONObject().put("date", e.date).put("total", e.total).put("ok", e.ok).put("nonControlees", e.nonControlees).put("mauvaises", m).put("supports", s)
        prefs(c).edit().putString("verif_videos", o.toString()).putLong("verif_derniere", e.date).apply()
    }

    /** Une vidéo s'ouvre-t-elle ? On demande les 16 premiers octets (le fichier n'est pas lu en entier). */
    private fun ouvre(lien: String): Boolean {
        var cx: HttpURLConnection? = null
        return try {
            val k = URL(lien).openConnection() as HttpURLConnection
            cx = k
            k.connectTimeout = 6000
            k.readTimeout = 8000
            k.setRequestProperty("Range", "bytes=0-15")
            val code = k.responseCode
            val vide = k.contentLength == 0
            when (code) {
                206 -> k.inputStream.use { it.read(ByteArray(16)) >= 0 }
                200 -> k.inputStream.use { it.read(ByteArray(16)) >= 0 || vide }
                416 -> true   // fichier vide : il existe, rien à lire
                else -> false
            }
        } catch (e: Throwable) { false } finally { try { cx?.disconnect() } catch (e: Throwable) { } }
    }

    /**
     * Cherche toutes les vidéos puis contrôle chacune. Garde le résultat. Si [notifier] et que des vidéos sont devenues
     * inaccessibles depuis la vérification d'avant, envoie une notification.
     */
    fun verifier(c: Context, notifier: Boolean, progres: (String) -> Unit, annule: () -> Boolean): Etat? {
        if (enCours) return null
        enCours = true
        try {
            val app = c.applicationContext
            Supports.init(app)
            Relais.demarrer(app)   // les partages Windows sont lus par le petit relais de l'appli
            val reseau = ReseauMaison(app)
            val avant = lire(app)
            val appareils = reseau.connus().filter { it.genre != "camera" }
            val res = ToutesVideos(app, Passerelle(app), Partages(app)).collecter(appareils, reseau.monIp(), { a -> reseau.repond(a) },
                { t -> progres(t) }, annule)
            val videos = res.videos
            val fin = System.currentTimeMillis() + 300_000
            val fait = AtomicInteger(0)
            val pool = Executors.newFixedThreadPool(8)
            val bons = BooleanArray(videos.size)
            val controlee = BooleanArray(videos.size)
            try {
                val taches = videos.mapIndexed { i, v ->
                    Callable<Unit> {
                        if (System.currentTimeMillis() < fin && !annule()) {
                            bons[i] = ouvre(v.lien)
                            controlee[i] = true
                            val n = fait.incrementAndGet()
                            if (n % 25 == 0) progres("Contrôle des vidéos : $n sur ${videos.size}…")
                        }
                    }
                }
                pool.invokeAll(taches)
            } catch (e: Throwable) { } finally { pool.shutdownNow(); try { pool.awaitTermination(2, TimeUnit.SECONDS) } catch (e: Throwable) { } }

            // Par support : si presque tout est inaccessible, le support vient de se couper : « non connecté », pas d'erreurs en masse
            val mauvaises = ArrayList<Mauvaise>()
            val supports = ArrayList<Support>()
            var ok = 0
            var non = 0
            for (s in res.supports) {
                val idx = videos.indices.filter { videos[it].cle == s.cle }
                val controlees = idx.filter { controlee[it] }
                val ratees = controlees.filter { !bons[it] }
                val coupe = !s.connecte || (controlees.size >= 10 && ratees.size * 10 >= controlees.size * 9)
                non += idx.size - controlees.size
                if (coupe) {
                    supports.add(Support(s.cle, s.defaut, false, 0, 0, if (s.connecte) "s'est coupé pendant le contrôle" else s.note))
                    continue
                }
                for (i in ratees) mauvaises.add(Mauvaise(videos[i].nom, s.cle, s.nom, videos[i].dossier))
                ok += controlees.size - ratees.size
                supports.add(Support(s.cle, s.defaut, true, idx.size, controlees.size - ratees.size, s.note))
            }
            val total = supports.filter { it.connecte }.sumOf { it.nb }
            val etat = Etat(System.currentTimeMillis(), total, ok, non, mauvaises, supports)
            etat.resultat = res
            if (supports.none { it.connecte }) {
                // Aucun support joignable (PC éteint…) : on garde la dernière vérification et on réessaie dans quelques heures
                prefs(app).edit().putLong("verif_derniere", System.currentTimeMillis() - 20L * 3600_000).apply()
                return etat
            }
            garder(app, etat)

            if (notifier && avant != null) {
                val anciens = avant.mauvaises.map { it.id }.toSet()
                val neuves = mauvaises.filter { it.id !in anciens }
                if (neuves.isNotEmpty()) {
                    val noms = neuves.take(3).joinToString(", ") { "« ${it.nom} » (${it.support})" }
                    Notifs.envoyer(app, if (neuves.size == 1) "1 vidéo ne s'ouvre plus" else "${neuves.size} vidéos ne s'ouvrent plus",
                        noms + if (neuves.size > 3) " et ${neuves.size - 3} autre(s). Détail : Vidéos > État des vidéos." else ". Détail : Vidéos > État des vidéos.")
                }
            }
            return etat
        } finally { enCours = false }
    }
}
