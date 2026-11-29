package fr.hadesdray.entiti

import org.junit.Assert.assertEquals
import org.junit.Test

/** Un seul chef, même quand deux tablettes aux scores proches se croient chefs en même temps. */
class ElectionTest {
    private fun v(id: String, score: Int, chefVu: String = "") = Voisin(id, id, score, "10.0.0.1", 47912, 1000L, true, 0, "", chefVu)

    @Test fun deuxChefsSeTranchentSansMarge() {
        val a = v("a", 760, "a"); val b = v("b", 700, "b")
        assertEquals("a", Election.choisir(a, listOf(b), 1000L, "", "a"))
        assertEquals("a", Election.choisir(b, listOf(a), 1000L, "", "b"))
    }

    @Test fun scoresEgauxPlusPetitIdentifiant() {
        val a = v("a", 700, "a"); val b = v("b", 700, "b")
        assertEquals("a", Election.choisir(a, listOf(b), 1000L, "", "a"))
        assertEquals("a", Election.choisir(b, listOf(a), 1000L, "", "b"))
    }

    @Test fun unChefEnPlaceGardeSaPlaceFaceAUnLegerPlusPuissant() {
        val a = v("a", 700, "a"); val b = v("b", 760, "a")
        assertEquals("a", Election.choisir(a, listOf(b), 1000L, "", "a"))
        assertEquals("a", Election.choisir(b, listOf(a), 1000L, "", "a"))
    }

    @Test fun troisTablettesUnSeulChef() {
        val l = listOf(v("n", 760, "n"), v("l", 740, "l"), v("m", 720, "m"))
        for (moi in l) assertEquals("n", Election.choisir(moi, l.filter { it.id != moi.id }, 1000L, "", moi.id))
    }
}
