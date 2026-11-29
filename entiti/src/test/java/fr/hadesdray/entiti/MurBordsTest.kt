package fr.hadesdray.entiti

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Essais des bords par côté, de l'intégration d'une bulle au bord le plus proche et de la superposition. */
class MurBordsTest {
    private fun tab(id: String) = EcranMur(id, id, 1280, 800, 7.0, 0.0, 0.0, 0)

    @Test fun bordsTournentAvecLaTablette() {
        val e = tab("a"); e.rot = 90
        e.bords = doubleArrayOf(1.0, 2.0, 3.0, 4.0)   // gauche, haut, droite, bas de la tablette
        // tournée de 90° : son bas est à gauche du mur, sa gauche en haut, son haut à droite, sa droite en bas
        assertArrayEquals(doubleArrayOf(4.0, 1.0, 2.0, 3.0), e.bordsMur(8.0), 1e-9)
        e.rot = 180
        assertArrayEquals(doubleArrayOf(3.0, 4.0, 1.0, 2.0), e.bordsMur(8.0), 1e-9)
        e.rot = 270
        assertArrayEquals(doubleArrayOf(2.0, 3.0, 4.0, 1.0), e.bordsMur(8.0), 1e-9)
        e.bords = null
        assertArrayEquals(doubleArrayOf(8.0, 8.0, 8.0, 8.0), e.bordsMur(8.0), 1e-9)
    }

    @Test fun cadreExterieurCoteParCote() {
        val e = tab("a")
        e.bords = doubleArrayOf(1.0, 2.0, 3.0, 4.0)
        val a = e.actif(); val x = e.externe(8.0)
        assertEquals(a[0] - 1.0, x[0], 1e-9); assertEquals(a[1] - 2.0, x[1], 1e-9)
        assertEquals(a[2] + 3.0, x[2], 1e-9); assertEquals(a[3] + 4.0, x[3], 1e-9)
    }

    @Test fun bulleIntegreeAuBordLePlusProcheBordContreBord() {
        val chef = tab("chef")
        val n = tab("n"); n.detache = true
        val c = MurGeo.integrer(n, listOf(chef, n), 5000.0, 0.0, 8.0)
        assertEquals(2, c); assertTrue(!n.detache)
        assertEquals(chef.externe(8.0)[2], n.externe(8.0)[0], 1e-6)
        val m = tab("m"); m.detache = true
        assertEquals(0, MurGeo.integrer(m, listOf(chef, n, m), -5000.0, 0.0, 8.0))
        assertEquals(chef.externe(8.0)[0], m.externe(8.0)[2], 1e-6)
        val h = tab("h"); h.detache = true
        assertEquals(1, MurGeo.integrer(h, listOf(chef, n, m, h), 0.0, -5000.0, 8.0))
        assertEquals(chef.externe(8.0)[1], h.externe(8.0)[3], 1e-6)
        val b = tab("b"); b.detache = true
        assertEquals(3, MurGeo.integrer(b, listOf(chef, n, m, h, b), 0.0, 5000.0, 8.0))
        assertEquals(chef.externe(8.0)[3], b.externe(8.0)[1], 1e-6)
    }

    @Test fun bordsPropresRespectesALIntegration() {
        val chef = tab("chef"); chef.bords = doubleArrayOf(2.0, 2.0, 5.0, 2.0)
        val n = tab("n"); n.detache = true; n.bords = doubleArrayOf(1.0, 2.0, 2.0, 2.0)
        MurGeo.integrer(n, listOf(chef, n), 9000.0, 0.0, 8.0)
        // les deux bords qui se font face (5 mm du chef + 1 mm de la tablette) séparent les images
        assertEquals(6.0, n.actif()[0] - chef.actif()[2], 1e-6)
    }

    @Test fun boiteIgnoreLesBullesEtUneSeuleTabletteIntegreeEstUnMur() {
        val chef = tab("chef"); val b = tab("b"); b.detache = true; b.cx = 9999.0
        val x = MurGeo.boite(listOf(chef, b))
        assertEquals(chef.actif()[2], x[2], 1e-9)
        val seul = tab("s"); seul.detache = true
        val c = MurGeo.integrer(seul, listOf(seul), 12.0, 34.0, 8.0)
        assertEquals(2, c); assertEquals(12.0, seul.cx, 1e-9)
    }

    @Test fun tabletteSuperposeeNeCompteQueSurSaCouche() {
        val a = tab("a"); val b = tab("b"); b.couche = 1
        b.cx = 10.0
        assertTrue(!MurGeo.chevauche(a, b, 8.0))   // couches différentes : superposition voulue, pas d'alerte
        b.couche = 0
        assertTrue(MurGeo.chevauche(a, b, 8.0))
    }
}
