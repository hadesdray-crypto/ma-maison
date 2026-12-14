package fr.hadesdray.mamaison

import android.content.SharedPreferences
import java.text.Normalizer
import java.util.Locale

class Piece(val id: String, val nom: String, val icone: String)

/** Rangement des appareils par pièce : le choix de l'utilisateur, sinon une pièce devinée d'après le nom de l'appareil. */
object Pieces {
    val toutes = listOf(
        Piece("salon", "Salon", "salon"), Piece("chambre", "Chambre", "chambre"), Piece("bureau", "Bureau", "bureau"),
        Piece("cuisine", "Cuisine", "cuisine"), Piece("sdb", "Salle de bain", "salle_de_bain"),
        Piece("jardin", "Jardin", "jardin"), Piece("garage", "Garage", "garage"), Piece("autre", "Autres appareils", "domotique")
    )

    fun par(id: String): Piece = toutes.firstOrNull { it.id == id } ?: toutes.last()

    private fun sans(t: String) = Normalizer.normalize(t.lowercase(Locale.FRANCE), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")

    fun devinee(nom: String): String {
        val n = sans(nom)
        return when {
            n.contains("salon") || n.contains("sejour") -> "salon"
            n.contains("chambre") -> "chambre"
            n.contains("bureau") -> "bureau"
            n.contains("cuisine") -> "cuisine"
            n.contains("bain") || n.contains("douche") || n.contains("sdb") || n.contains("wc") -> "sdb"
            n.contains("jardin") || n.contains("terrasse") || n.contains("exterieur") -> "jardin"
            n.contains("garage") -> "garage"
            else -> "autre"
        }
    }

    fun de(p: SharedPreferences, a: Appareil): String = p.getString("piece|" + a.id, null) ?: devinee(a.nom)

    fun choisir(p: SharedPreferences, a: Appareil, piece: String) { p.edit().putString("piece|" + a.id, piece).apply() }
}
