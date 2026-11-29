package fr.hadesdray.entiti

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Essais du choix automatique du chef : puissance, élection, reprise, choix imposé d'un geste. */
class ReunionTest {
    private fun v(id: String, score: Int, vu: Long = 1000, eligible: Boolean = true) = Voisin(id, id, score, "10.0.0.1", 47912, vu, eligible)

    @Test fun puissanceClasseLesTablettes() {
        val nexus = Puissance.score(4, 1.3, 1024, 25)
        val logicom = Puissance.score(4, 1.3, 1024, 25)
        val archos = Puissance.score(4, 1.5, 2048, 24)
        val recente = Puissance.score(8, 2.8, 8192, 34)
        assertTrue("la récente est de loin la plus puissante", recente > 3 * archos)
        assertTrue("Archos plus puissante que Nexus", archos > nexus)
        assertEquals(nexus, logicom)
    }

    @Test fun lePlusPuissantEstChef() {
        val moi = v("nexus", 760, 5000)
        val l = listOf(v("archos", 1000, 5000), v("recente", 2800, 5000))
        assertEquals("recente", Election.choisir(moi, l, 5000, "", ""))
        // seule, une tablette est son propre chef
        assertEquals("nexus", Election.choisir(moi, emptyList(), 5000, "", ""))
    }

    @Test fun reprisesiLeChefDisparait() {
        val moi = v("archos", 1000, 20000)
        val recente = v("recente", 2800, 20000)
        assertEquals("recente", Election.choisir(moi, listOf(recente), 20000, "", ""))
        // la récente n'a plus donné signe de vie depuis plus de 7 s : l'Archos reprend
        recente.vuLe = 20000 - 8000
        assertEquals("archos", Election.choisir(moi, listOf(recente), 20000, "", "recente"))
        // elle revient : elle reprend la main
        recente.vuLe = 20000
        assertEquals("recente", Election.choisir(moi, listOf(recente), 20000, "", "archos"))
    }

    @Test fun pasDeVaEtVientPourUneToutePetiteDifference() {
        val moi = v("a", 1000, 100)
        val b = v("b", 1100, 100)
        assertEquals("a", Election.choisir(moi, listOf(b), 100, "", "a"))   // +10 % : le chef en place reste
        b.score = 1300
        assertEquals("b", Election.choisir(moi, listOf(b), 100, "", "a"))   // +30 % : changement
    }

    @Test fun egaliteDepartageeParIdentifiant() {
        val a = v("aaa", 500, 100); val b = v("bbb", 500, 100)
        assertEquals("aaa", Election.choisir(a, listOf(b), 100, "", ""))
        assertEquals("aaa", Election.choisir(b, listOf(a), 100, "", ""))
    }

    @Test fun chefImposeEtRetourAuto() {
        val moi = v("nexus", 760, 100)
        val recente = v("recente", 2800, 100)
        assertEquals("nexus", Election.choisir(moi, listOf(recente), 100, "nexus", "recente"))
        // le chef imposé a disparu : on retombe sur le choix automatique
        assertEquals("recente", Election.choisir(moi, listOf(recente), 100, "fantome", "nexus"))
        // les tablettes « jamais chef » ne sont jamais élues
        val ecran = v("ecran", 99999, 100, false)
        assertEquals("recente", Election.choisir(moi, listOf(recente, ecran), 100, "", ""))
        assertEquals("", Election.choisir(ecran, emptyList(), 100, "", ""))
    }

    @Test fun lePlusRecentGesteGagne() {
        assertTrue(Election.emporte(0, "", 1, "nexus"))
        assertTrue(!Election.emporte(2, "nexus", 1, "recente"))
        assertTrue(Election.emporte(3, "z", 3, "a"))
        assertTrue(!Election.emporte(3, "a", 3, "a"))
    }
}
