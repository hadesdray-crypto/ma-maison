package fr.hadesdray.mamaison

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Noms des supports (disques, serveurs, téléphones…) : le nom d'origine, ou celui que l'utilisateur a choisi. */
object Supports {
    @Volatile private var ctx: Context? = null
    fun init(c: Context) { ctx = c.applicationContext }

    private fun prefs(): android.content.SharedPreferences? = ctx?.getSharedPreferences("maison", Context.MODE_PRIVATE)

    fun nom(cle: String, defaut: String): String {
        val v = prefs()?.getString("nom_support_$cle", null)
        return if (v.isNullOrBlank()) defaut else v
    }

    fun personnalise(cle: String): Boolean = !prefs()?.getString("nom_support_$cle", null).isNullOrBlank()

    fun renommer(cle: String, nom: String) {
        val e = prefs()?.edit() ?: return
        if (nom.isBlank()) e.remove("nom_support_$cle") else e.putString("nom_support_$cle", nom.trim())
        e.apply()
    }

    fun toutOublier() {
        val p = prefs() ?: return
        val e = p.edit()
        for (k in p.all.keys) if (k.startsWith("nom_support_")) e.remove(k)
        e.apply()
    }

    /** Clé et nom d'origine d'un disque du PC (« D: », « EMTEC · 1 To »). */
    fun cleDisque(lettre: String) = "pc:" + lettre.ifEmpty { "pc" }
    fun defautDisque(lettre: String, nomDisque: String): String =
        (if (lettre.isEmpty()) "Ce PC" else "Disque " + lettre.removeSuffix(":")) + (if (nomDisque.isNotEmpty()) " — $nomDisque" else "")
    fun nomDisque(lettre: String, nomDisque: String): String = nom(cleDisque(lettre), defautDisque(lettre, nomDisque))

    fun cleAppareil(a: AppareilReseau) = "res:" + a.cle

    // Liste des supports déjà vus (pour l'écran « Noms des supports »), gardée entre deux ouvertures
    fun retenir(cle: String, defaut: String) {
        val p = prefs() ?: return
        val o = try { JSONObject(p.getString("supports_vus", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        if (o.optString(cle) == defaut) return
        o.put(cle, defaut)
        p.edit().putString("supports_vus", o.toString()).apply()
    }

    fun vus(): List<Pair<String, String>> {
        val p = prefs() ?: return emptyList()
        val o = try { JSONObject(p.getString("supports_vus", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        val l = ArrayList<Pair<String, String>>()
        for (k in o.keys()) l.add(Pair(k, o.optString(k)))
        return l.sortedWith(compareBy({ !it.first.startsWith("pc:") }, { it.second.lowercase() }))
    }
}

/** Une vidéo trouvée, avec le support où elle se trouve. */
class VideoTrouvee(val nom: String, val lien: String, val taille: Long, val cle: String, val defautSupport: String, val dossier: String, val parents: String = "") {
    val support: String get() = Supports.nom(cle, defautSupport)
}

/** Un support parcouru : connecté ou non, et nombre de vidéos trouvées dedans. */
class SupportVu(val cle: String, val defaut: String, var connecte: Boolean, var nb: Int = 0, var note: String = "") {
    val nom: String get() = Supports.nom(cle, defaut)
}

/**
 * Parcourt tous les supports (disques du PC par la passerelle, serveurs de médias, dossiers partagés Windows,
 * téléphones avec Ma Maison) et rassemble toutes leurs vidéos au même endroit.
 */
class ToutesVideos(private val ctx: Context, private val passerelle: Passerelle, private val partages: Partages) {

    class Resultat(val videos: List<VideoTrouvee>, val supports: List<SupportVu>, val date: Long)

    private val prefs = ctx.getSharedPreferences("maison", Context.MODE_PRIVATE)

    fun collecter(appareils: List<AppareilReseau>, monIp: String?, repond: (AppareilReseau) -> Boolean,
                  progres: (String) -> Unit, annule: () -> Boolean): Resultat {
        val videos = CopyOnWriteArrayList<VideoTrouvee>()
        val supports = CopyOnWriteArrayList<SupportVu>()
        val vus = ConcurrentHashMap<String, Boolean>()
        val taches = ArrayList<Callable<Unit>>()

        progres("Recherche du PC de la maison…")
        val base = try { passerelle.trouver() } catch (e: Throwable) { null }
        val hotePc = base?.removePrefix("http://")?.substringBefore(":") ?: ""

        // ---- disques du PC (passerelle) ----
        if (base != null) {
            val t = Reseau.lire("$base/racines?type=videos", 25000)
            val tab = try { JSONObject(t ?: "{}").optJSONArray("racines") } catch (e: Exception) { null } ?: JSONArray()
            val groupes = LinkedHashMap<String, ArrayList<JSONObject>>()
            for (i in 0 until tab.length()) {
                val o = tab.optJSONObject(i) ?: continue
                groupes.getOrPut(o.optString("disque", "")) { ArrayList() }.add(o)
            }
            for ((lettre, liste) in groupes) {
                val nomDisque = liste.firstOrNull { it.optString("nomDisque").isNotEmpty() }?.optString("nomDisque") ?: ""
                val cle = Supports.cleDisque(lettre)
                val defaut = Supports.defautDisque(lettre, nomDisque)
                Supports.retenir(cle, defaut)
                val ok = liste.filter { it.optBoolean("connecte", true) }
                val sv = SupportVu(cle, defaut, ok.isNotEmpty())
                supports.add(sv)
                for (o in ok) {
                    taches.add(Callable {
                        val n = parcourirPc(base, o.optString("chemin"), cle, defaut, videos, vus, annule)
                        synchronized(sv) { sv.nb += n }
                        progres("${videos.size} vidéos trouvées…")
                    })
                }
            }
        }

        // ---- autres appareils du Wi-Fi ----
        for (a in appareils) {
            val cle = Supports.cleAppareil(a)
            if (hotePc.isNotEmpty() && a.ip == hotePc) continue   // déjà parcouru par la passerelle
            val dlna = a.dlna.isNotEmpty()
            val smb = a.genre == "pc" && (445 in a.ports || 139 in a.ports)
            val tel = a.genre == "telephone" && (prefs.getString("code_tel_${a.cle}", "") ?: "").isNotEmpty()
            if (!dlna && !smb && !tel) continue
            Supports.retenir(cle, a.nom)
            val sv = SupportVu(cle, a.nom, true)
            supports.add(sv)
            taches.add(Callable {
                if (annule()) return@Callable
                if (!repond(a)) { sv.connecte = false; sv.note = "éteint ou hors du Wi-Fi"; return@Callable }
                try {
                    if (dlna) sv.nb += parcourirDlna(a, cle, videos, vus, annule)
                    if (smb) sv.nb += parcourirSmb(a, cle, monIp, videos, vus, sv, annule)
                    if (tel) sv.nb += parcourirTel(a, cle, videos, sv)
                } catch (e: Throwable) { sv.note = "lecture impossible" }
                progres("${videos.size} vidéos trouvées…")
            })
        }

        val pool = Executors.newFixedThreadPool(6)
        try { pool.invokeAll(taches) } catch (e: Throwable) { } finally { pool.shutdownNow() }
        return Resultat(ArrayList(videos), ArrayList(supports), System.currentTimeMillis())
    }

    // ---- PC de la maison ----

    private fun parcourirPc(base: String, racine: String, cle: String, defaut: String, sortie: MutableList<VideoTrouvee>,
                            vus: ConcurrentHashMap<String, Boolean>, annule: () -> Boolean): Int {
        var n = 0
        val fin = System.currentTimeMillis() + 150_000
        var niveau: List<String> = listOf(racine)
        var profondeur = 0
        var dossiers = 0
        val pool = Executors.newFixedThreadPool(4)
        try {
            while (niveau.isNotEmpty() && profondeur <= 7 && dossiers < 4000 && System.currentTimeMillis() < fin && !annule()) {
                val courant = niveau
                dossiers += courant.size
                val reponses = pool.invokeAll(courant.map { ch ->
                    Callable<Pair<String, String?>> { Pair(ch, Reseau.lire("$base/liste?type=videos&chemin=" + Reseau.encode(ch), 20000)) }
                })
                val suivant = ArrayList<String>()
                for (f in reponses) {
                    val (ch, t) = try { f.get() } catch (e: Throwable) { continue }
                    if (t == null) continue
                    val o = try { JSONObject(t) } catch (e: Exception) { continue }
                    val ds = o.optJSONArray("dossiers") ?: JSONArray()
                    for (i in 0 until ds.length()) suivant.add(ds.getJSONObject(i).optString("chemin"))
                    val fs = o.optJSONArray("fichiers") ?: JSONArray()
                    val nomDossier = ch.trimEnd('\\', '/').substringAfterLast('\\').substringAfterLast('/')
                    for (i in 0 until fs.length()) {
                        val x = fs.getJSONObject(i)
                        val chemin = x.optString("chemin")
                        if (vus.putIfAbsent(chemin.lowercase(), true) != null) continue
                        sortie.add(VideoTrouvee(x.optString("nom"), "$base/fichier?chemin=" + Reseau.encode(chemin), x.optLong("taille"), cle, defaut, nomDossier, ch))
                        n++
                    }
                }
                niveau = suivant
                profondeur++
            }
        } catch (e: Throwable) { } finally { pool.shutdownNow() }
        return n
    }

    // ---- serveurs de médias ----

    private fun parcourirDlna(a: AppareilReseau, cle: String, sortie: MutableList<VideoTrouvee>,
                              vus: ConcurrentHashMap<String, Boolean>, annule: () -> Boolean): Int {
        var n = 0
        val fin = System.currentTimeMillis() + 60_000
        val file = ArrayDeque<Triple<String, String, Int>>()
        file.add(Triple("0", "", 0))
        var ouverts = 0
        while (file.isNotEmpty() && ouverts < 1500 && System.currentTimeMillis() < fin && !annule()) {
            val (objet, nomDossier, prof) = file.removeFirst()
            ouverts++
            val l = Dlna.parcourir(a.dlna, objet) ?: continue
            for (x in l) {
                if (x.dossier) { if (prof < 6) file.add(Triple(x.id, x.titre, prof + 1)); continue }
                val ext = x.titre.substringAfterLast('.', "").lowercase()
                if (!(x.type.startsWith("video") || ext in Partages.EXT_VIDEOS)) continue
                if (vus.putIfAbsent("dlna|" + a.dlna + "|" + x.lien, true) != null) continue
                sortie.add(VideoTrouvee(x.titre, x.lien, x.taille, cle, a.nom, nomDossier))
                n++
            }
        }
        return n
    }

    // ---- dossiers partagés Windows ----

    private fun parcourirSmb(a: AppareilReseau, cle: String, monIp: String?, sortie: MutableList<VideoTrouvee>,
                             vus: ConcurrentHashMap<String, Boolean>, sv: SupportVu, annule: () -> Boolean): Int {
        val liste = try { partages.partages(a.ip) } catch (e: Throwable) { sv.note = partages.raison(e); return 0 }
        var n = 0
        val fin = System.currentTimeMillis() + 90_000
        for (p in liste) {
            val file = ArrayDeque<Pair<String, Int>>()
            file.add(Pair(p.chemin, 0))
            var ouverts = 0
            while (file.isNotEmpty() && ouverts < 1500 && System.currentTimeMillis() < fin && !annule()) {
                val (ch, prof) = file.removeFirst()
                ouverts++
                val l = try { partages.lister(ch, Partages.EXT_VIDEOS) } catch (e: Throwable) { continue }
                val nomDossier = ch.trimEnd('/').substringAfterLast('/')
                for (x in l) {
                    if (x.dossier) { if (prof < 6) file.add(Pair(x.chemin, prof + 1)); continue }
                    if (vus.putIfAbsent(x.chemin.lowercase(), true) != null) continue
                    sortie.add(VideoTrouvee(x.nom, Relais.lienSmb(ctx, monIp, x.chemin), x.taille, cle, a.nom, nomDossier, ch))
                    n++
                }
            }
        }
        return n
    }

    // ---- téléphones avec Ma Maison ----

    private fun parcourirTel(a: AppareilReseau, cle: String, sortie: MutableList<VideoTrouvee>, sv: SupportVu): Int {
        val code = prefs.getString("code_tel_${a.cle}", "") ?: ""
        val base = "http://${a.ip}:${Relais.PORT}/partage"
        val t = Reseau.lire("$base/liste?type=videos&code=" + Reseau.encode(code), 20000)
        if (t == null) { sv.note = "code refusé ou partage arrêté"; return 0 }
        val l = try { JSONObject(t).optJSONArray("fichiers") } catch (e: Exception) { null } ?: return 0
        var n = 0
        for (i in 0 until l.length()) {
            val x = l.getJSONObject(i)
            val id = x.optLong("id").toString()
            sortie.add(VideoTrouvee(x.optString("nom"), "$base/fichier?type=videos&id=$id&code=" + Reseau.encode(code), x.optLong("taille"), cle, a.nom, x.optString("dossier")))
            n++
        }
        return n
    }
}
