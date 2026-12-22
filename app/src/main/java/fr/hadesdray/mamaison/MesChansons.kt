package fr.hadesdray.mamaison

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * « Mes chansons » : les chansons de l'utilisateur gardées sur l'appareil, rangées par groupe (un dossier par groupe).
 * Elles s'écoutent sans connexion et sans PC. Elles arrivent par un fichier .zip, par des fichiers audio,
 * ou toutes seules depuis le dossier rangé du PC quand il est joignable.
 */
object MesChansons {

    /** Nom du dossier rangé sur le PC (dans D:\Partage\chansons, déjà partagé par la passerelle). */
    const val DOSSIER_PC = "0 - Mes chansons"
    const val GROUPE_AJOUTS = "90 - Ajoutées par moi"

    class Groupe(val dossier: File, val titre: String, val chansons: List<File>)

    private fun racine(c: Context): File = File(c.getExternalFilesDir(null) ?: c.filesDir, "chansons").also { it.mkdirs() }

    private fun estAudio(nom: String) = nom.substringAfterLast('.', "").lowercase() in Partages.EXT_MUSIQUE

    /** « 03 - Léonie » -> « Léonie » ; l'ordre vient du numéro, il n'est pas affiché. */
    fun titre(nom: String): String = nom.replace(Regex("^\\d+ - "), "")
    fun titreChanson(f: File): String = titre(f.nameWithoutExtension)

    fun groupes(c: Context): List<Groupe> = (racine(c).listFiles() ?: emptyArray())
        .filter { it.isDirectory }
        .sortedBy { it.name.lowercase() }
        .map { d -> Groupe(d, titre(d.name), (d.listFiles() ?: emptyArray()).filter { it.isFile && estAudio(it.name) }.sortedBy { it.name.lowercase() }) }
        .filter { it.chansons.isNotEmpty() }

    /** Nom de fichier ou de dossier sans danger (jamais de chemin). */
    private fun propre(nom: String): String = nom.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), " ").trim().trimStart('.').take(120).ifEmpty { "Sans nom" }

    /** Écrit d'abord à côté, puis renomme : une copie coupée ne laisse jamais une chanson abîmée. Vrai si la chanson est nouvelle. */
    private fun poser(c: Context, groupe: String, nom: String, flux: InputStream, attendu: Long = -1): Boolean {
        val d = File(racine(c), propre(groupe)).also { it.mkdirs() }
        val cible = File(d, propre(nom))
        val neuve = !cible.exists()
        val tmp = File(d, cible.name + ".partiel")
        try {
            val n = tmp.outputStream().use { flux.copyTo(it, 65536) }
            if (n == 0L || (attendu > 0 && n != attendu)) throw java.io.IOException("copie incomplète")
            cible.delete()
            if (!tmp.renameTo(cible)) throw java.io.IOException("écriture impossible")
        } finally { tmp.delete() }
        return neuve
    }

    private fun nomDe(c: Context, u: Uri): String {
        try {
            c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) return it.getString(0) ?: "" }
        } catch (e: Exception) { }
        return u.lastPathSegment ?: ""
    }

    /** Ajoute les fichiers choisis (un .zip rangé par dossiers, ou des chansons seules). Rend le nombre de chansons lues. */
    fun importer(c: Context, uris: List<Uri>, avance: (Int) -> Unit): Int {
        var n = 0
        for (u in uris) {
            val nom = nomDe(c, u)
            val flux = c.contentResolver.openInputStream(u) ?: continue
            flux.buffered().use { b ->
                // Un .zip se reconnaît à ses deux premiers octets, même si son nom a changé
                b.mark(4)
                val zip = b.read() == 'P'.code && b.read() == 'K'.code
                b.reset()
                if (!zip) {
                    if (estAudio(nom)) { poser(c, GROUPE_AJOUTS, nom, b); n++; avance(n) }
                    return@use
                }
                val z = ZipInputStream(b)
                while (true) {
                    val e = z.nextEntry ?: break
                    val morceaux = e.name.replace('\\', '/').split('/').filter { it.isNotEmpty() }
                    if (e.isDirectory || morceaux.isEmpty() || !estAudio(morceaux.last())) continue
                    val groupe = if (morceaux.size >= 2) morceaux[morceaux.size - 2] else GROUPE_AJOUTS
                    poser(c, groupe, morceaux.last(), z)
                    n++; avance(n)
                }
            }
        }
        return n
    }

    @Volatile private var enCours = false

    /**
     * Copie depuis le PC ce qui manque sur l'appareil. À appeler hors du fil de l'écran.
     * Rend le nombre de chansons ajoutées, -1 si aucun PC ne répond, -2 si le dossier rangé est introuvable.
     */
    fun synchroniser(c: Context, bases: List<String>, avance: (Int) -> Unit): Int {
        if (enCours) return 0
        enCours = true
        try {
            var repondu = false
            var trouve = false
            var n = 0
            for (base in bases) {
                val racines = try { JSONObject(Reseau.lire("$base/racines?type=musique", 20000) ?: continue).optJSONArray("racines") } catch (e: Exception) { null } ?: continue
                repondu = true
                for (i in 0 until racines.length()) {
                    val r = racines.getJSONObject(i)
                    if (r.optBoolean("entier") || !r.optBoolean("connecte", true)) continue
                    val dossiers = lister(base, r.optString("chemin"))?.optJSONArray("dossiers") ?: continue
                    for (j in 0 until dossiers.length()) {
                        val d = dossiers.getJSONObject(j)
                        if (!d.optString("nom").startsWith(DOSSIER_PC)) continue
                        trouve = true
                        n += copierGroupes(c, base, d.optString("chemin"), n, avance)
                    }
                }
                if (trouve) break
            }
            return if (!repondu) -1 else if (!trouve) -2 else n
        } finally { enCours = false }
    }

    private fun lister(base: String, chemin: String): JSONObject? = try {
        JSONObject(Reseau.lire("$base/liste?type=musique&chemin=" + Reseau.encode(chemin), 15000) ?: "")
    } catch (e: Exception) { null }

    private fun copierGroupes(c: Context, base: String, chemin: String, deja: Int, avance: (Int) -> Unit): Int {
        var n = 0
        val groupes = lister(base, chemin)?.optJSONArray("dossiers") ?: return 0
        for (g in 0 until groupes.length()) {
            val gr = groupes.getJSONObject(g)
            val fichiers = lister(base, gr.optString("chemin"))?.optJSONArray("fichiers") ?: continue
            for (k in 0 until fichiers.length()) {
                val f = fichiers.getJSONObject(k)
                val nom = f.optString("nom")
                val taille = f.optLong("taille", 0)
                val ici = File(File(racine(c), propre(gr.optString("nom"))), propre(nom))
                if (!estAudio(nom) || (ici.exists() && (taille <= 0 || ici.length() == taille))) continue
                var h: HttpURLConnection? = null
                try {
                    h = URL("$base/fichier?chemin=" + Reseau.encode(f.optString("chemin"))).openConnection() as HttpURLConnection
                    h.connectTimeout = 8000; h.readTimeout = 30000
                    if (h.responseCode != 200) continue
                    h.inputStream.use { poser(c, gr.optString("nom"), nom, it, taille) }
                    n++; avance(deja + n)
                } catch (e: Exception) {
                    // Coupure : cette chanson sera reprise à la prochaine ouverture
                } finally { h?.disconnect() }
            }
        }
        return n
    }
}
