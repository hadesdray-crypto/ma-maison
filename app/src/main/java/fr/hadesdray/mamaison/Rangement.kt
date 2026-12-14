package fr.hadesdray.mamaison

import android.content.Context
import java.text.Normalizer

/**
 * Rangement des films par catégorie (en plus de l'âge conseillé), et des photos et musiques par dossier.
 * Une catégorie ou un âge choisi sur un dossier vaut pour tout son contenu ; sans choix, la catégorie se déduit du nom du dossier.
 */
object Rangement {

    val CATEGORIES = listOf("Jeunesse", "Animation", "Aventure", "Action", "Comédie", "Science-fiction", "Documentaire", "Horreur", "Drame", "Autre")

    private fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    /** Mots du nom d'un dossier qui donnent la catégorie toute seule (le plus précis d'abord). */
    private val MOTS = listOf(
        "Documentaire" to listOf("docu", "reportage"),
        "Animation" to listOf("dessin", "anime", "animation", "cartoon", "pixar", "disney"),
        "Jeunesse" to listOf("jeunesse", "enfant", "kids", "junior", "famille"),
        "Science-fiction" to listOf("science-fiction", "science fiction", "sci-fi", "scifi"),
        "Horreur" to listOf("horreur", "epouvante", "terreur"),
        "Comédie" to listOf("comedie", "humour", "comique"),
        "Aventure" to listOf("aventure"),
        "Action" to listOf("action"),
        "Drame" to listOf("drame")
    )

    /** Catégorie déduite d'un nom de dossier (ou null). « sf » compte seulement comme mot entier. */
    fun deviner(nom: String): String? {
        val n = norm(nom)
        if (n.isEmpty()) return null
        for ((cat, mots) in MOTS) if (mots.any { n.contains(it) && !(it == "docu" && n.contains("document")) }) return cat
        if (Regex("(^|[^a-z])sf([^a-z]|$)").containsMatchIn(n)) return "Science-fiction"
        return null
    }

    private fun segments(parents: String): List<String> =
        parents.split('/', '\\').map { it.trim() }.filter { it.isNotEmpty() && !(it.length == 2 && it[1] == ':') }

    /** Catégorie d'un film ou d'un dossier : son choix, sinon celui d'un dossier au-dessus, sinon le mot du nom d'un dossier. */
    fun categorie(ctx: Context, nom: String, parents: String = ""): String? {
        val p = ctx.getSharedPreferences("maison", Context.MODE_PRIVATE)
        p.getString("cat_$nom", null)?.let { return it }
        val seg = segments(parents)
        for (s in seg.asReversed()) p.getString("cat_$s", null)?.let { return it }
        for (s in seg.asReversed()) deviner(s)?.let { return it }
        return deviner(nom)
    }

    /** Vrai si la catégorie vient d'un choix de l'utilisateur (pas d'une déduction). */
    fun choisie(ctx: Context, nom: String): Boolean =
        ctx.getSharedPreferences("maison", Context.MODE_PRIVATE).getString("cat_$nom", null) != null

    fun definir(ctx: Context, nom: String, cat: String?) {
        val e = ctx.getSharedPreferences("maison", Context.MODE_PRIVATE).edit()
        if (cat == null) e.remove("cat_$nom") else e.putString("cat_$nom", cat)
        e.apply()
    }

    /** Âge d'un film : son choix, sinon celui du dossier qui le contient. */
    fun codeAge(ctx: Context, nom: String, parents: String = ""): String? {
        val p = ctx.getSharedPreferences("maison", Context.MODE_PRIVATE)
        p.getString("age_$nom", null)?.let { return it }
        for (s in segments(parents).asReversed()) p.getString("age_$s", null)?.let { return it }
        return null
    }

    fun peutFairePeur(code: String?) = code == "12" || code == "16" || code == "18"
    const val MENTION_PEUR = "Peut faire peur aux enfants"

    // ---------- photos et musique : rangement par dossier ----------

    private val MOIS = listOf("janvier", "fevrier", "mars", "avril", "mai", "juin", "juillet", "aout", "septembre", "octobre", "novembre", "decembre")
    private val MOIS_AFFICHES = listOf("Janvier", "Février", "Mars", "Avril", "Mai", "Juin", "Juillet", "Août", "Septembre", "Octobre", "Novembre", "Décembre")

    /** Année et mois lus dans le nom d'un dossier de photos (« 2024 », « 2024-03 », « Mars 2024 », « 03-2024 »). Mois 0 = année seule. */
    fun dateDeDossier(nom: String): Pair<Int, Int>? {
        val n = norm(nom)
        val an = Regex("(?<![0-9])((19|20)[0-9]{2})(?![0-9])").find(n)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        var mois = MOIS.indexOfFirst { Regex("(^|[^a-z])$it([^a-z]|$)").containsMatchIn(n) }.let { if (it >= 0) it + 1 else 0 }
        if (mois == 0) {
            val m = Regex("(?<![0-9])(0[1-9]|1[0-2])(?![0-9])").find(n.replace(an.toString(), " "))?.groupValues?.get(1)?.toIntOrNull()
            if (m != null) mois = m
        }
        return Pair(an, mois)
    }

    fun libelleDate(d: Pair<Int, Int>): String =
        if (d.second in 1..12) MOIS_AFFICHES[d.second - 1] + " " + d.first
        else d.first.toString()

    /** Rangement d'un dossier de musique : 0 = « Musiques faites par l'IA », 1 = « Artistes », 2 = autre. */
    fun groupeMusique(nom: String): Int {
        val n = norm(nom)
        if (n.contains("par l ia") || n.contains("par l'ia") || n.contains("par ia") || n.contains("suno") || n.contains("udio") ||
            Regex("(^|[^a-z])ia([^a-z]|$)").containsMatchIn(n)) return 0
        if (n.contains("artiste")) return 1
        return 2
    }

    fun libelleMusique(g: Int) = when (g) { 0 -> "Musiques faites par l'IA"; 1 -> "Artistes"; else -> null }

    /** Ordre des dossiers d'un type donné (indices) : musique IA puis artistes ; photos de la plus récente à la plus ancienne. */
    fun ordreDossiers(type: String, noms: List<String>): List<Int> {
        val idx = noms.indices.toList()
        return when (type) {
            "musique" -> if (noms.any { groupeMusique(it) < 2 }) idx.sortedBy { groupeMusique(noms[it]) } else idx
            "photos" -> if (noms.any { dateDeDossier(it) != null }) idx.sortedWith(
                compareByDescending<Int> { dateDeDossier(noms[it])?.first ?: 0 }.thenByDescending { dateDeDossier(noms[it])?.second ?: 0 }) else idx
            else -> idx
        }
    }
}
