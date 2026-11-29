package fr.hadesdray.entiti

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Essais des messages importants : numéros, accusés, file pendant une coupure, renvoi, doublons, qualité de liaison. */
class FiabiliteTest {
    private fun msg(n: Int) = JSONObject().put("t", "essai").put("n", n)

    @Test fun lesMessagesPartentNumerotesDansLOrdre() {
        val s = SortieFiable()
        val a = s.preparer(msg(1), 1000); val b = s.preparer(msg(2), 1001)
        assertEquals(1L, a.getLong("q")); assertEquals(2L, b.getLong("q"))
        assertEquals(s.ep, a.getString("ep"))
        assertEquals(2, s.enAttente())
    }

    @Test fun unAccuseCumulatifVideLaFile() {
        val s = SortieFiable()
        for (i in 1..5) s.preparer(msg(i), 1000)
        s.acquitter(s.ep, 3)
        assertEquals(2, s.enAttente())
        assertEquals(listOf(4, 5), s.toutRenvoyer(2000).map { it.getInt("n") })
        s.acquitter("autre-session", 99)
        assertEquals("un accusé d'une autre session est ignoré", 2, s.enAttente())
    }

    @Test fun pendantUneCoupureToutAttendPuisRepartDansLOrdre() {
        val s = SortieFiable()
        for (i in 1..5) s.preparer(msg(i), 1000)
        val r = EntreeFiable()
        // la liaison revient : tout repart, le récepteur traite chaque message une seule fois
        val recus = ArrayList<Int>()
        for (m in s.toutRenvoyer(9000)) if (r.neuf(m)) recus.add(m.getInt("n"))
        assertEquals(listOf(1, 2, 3, 4, 5), recus)
        s.acquitter(s.ep, r.accuse().getLong("a"))
        assertEquals(0, s.enAttente())
    }

    @Test fun unDoublonEstIgnoreMaisAcquitte() {
        val s = SortieFiable()
        val m1 = s.preparer(msg(1), 1000); val m2 = s.preparer(msg(2), 1000)
        val r = EntreeFiable()
        assertTrue(r.neuf(m1)); assertTrue(r.neuf(m2))
        // l'accusé s'est perdu : l'émetteur renvoie tout, le récepteur n'en traite aucun, mais accuse encore
        for (m in s.toutRenvoyer(5000)) assertFalse(r.neuf(m))
        assertEquals(2L, r.accuse().getLong("a"))
        assertEquals(s.ep, r.accuse().getString("ep"))
    }

    @Test fun lEmetteurRedemarreRepartDeZero() {
        val r = EntreeFiable()
        val s1 = SortieFiable()
        for (i in 1..3) assertTrue(r.neuf(s1.preparer(msg(i), 0)))
        val s2 = SortieFiable()
        assertTrue("nouvelle session : le numéro 1 est de nouveau accepté", r.neuf(s2.preparer(msg(1), 0)))
        assertEquals(1L, r.accuse().getLong("a"))
    }

    @Test fun leRenvoiAttendLeDelaiPuisNeRepartQuUneFois() {
        val s = SortieFiable()
        s.preparer(msg(1), 1000)
        assertTrue(s.aRenvoyer(2000, 3000).isEmpty())
        assertEquals(1, s.aRenvoyer(4200, 3000).size)
        assertTrue("renvoyé à l'instant : pas encore une deuxième fois", s.aRenvoyer(4300, 3000).isEmpty())
        assertEquals(1, s.aRenvoyer(7500, 3000).size)
    }

    @Test fun lesVieuxMessagesPerimentEtLaFileEstBornee() {
        val s = SortieFiable(maxAttente = 5, duree = 10000)
        for (i in 1..8) s.preparer(msg(i), 1000)
        assertEquals(5, s.enAttente())
        assertEquals(listOf(4, 5, 6, 7, 8), s.toutRenvoyer(1500).map { it.getInt("n") })
        assertTrue("passé 10 s, plus personne n'attend ces ordres", s.toutRenvoyer(20000).isEmpty())
    }

    @Test fun unNumeroManquantApresPeremptionNeBloquePasLaSuite() {
        val r = EntreeFiable()
        val s = SortieFiable(duree = 1000)
        s.preparer(msg(1), 0)               // périmé avant la reconnexion
        val m2 = s.preparer(msg(2), 5000)
        assertTrue(r.neuf(m2))
    }

    @Test fun lesBonsMessagesSontClassesImportants() {
        assertTrue(Fiabilite.importantVersChef(JSONObject().put("t", "zoom").put("f", true)))
        assertFalse(Fiabilite.importantVersChef(JSONObject().put("t", "zoom")))
        assertFalse(Fiabilite.importantVersChef(JSONObject().put("t", "toucher")))
        assertFalse(Fiabilite.importantVersChef(JSONObject().put("t", "sante")))
        assertFalse(Fiabilite.importantVersChef(JSONObject().put("t", "hub").put("a", "tete")))
        assertTrue(Fiabilite.importantVersChef(JSONObject().put("t", "hub").put("a", "theme")))
        assertTrue(Fiabilite.importantVersChef(JSONObject().put("t", "scene")))
        assertTrue(Fiabilite.importantVersTablette(JSONObject().put("t", "appli")))
        assertTrue(Fiabilite.importantVersTablette(JSONObject().put("t", "maj")))
        assertFalse(Fiabilite.importantVersTablette(JSONObject().put("t", "plan")))
        assertFalse(Fiabilite.importantVersTablette(JSONObject().put("t", "bureau")))
    }

    @Test fun unMessageDeSanteAvecUneCleQNEstPasUnMessageNumerote() {
        // régression 1.6.1 : « q » (qualité) dans un message de santé remettait le compteur du récepteur à zéro, les renvois repassaient
        val sante = JSONObject().put("t", "sante").put("q", 100)
        assertFalse(Fiabilite.numerote(sante))
        val s = SortieFiable()
        val m = s.preparer(msg(1), 0)
        assertTrue(Fiabilite.numerote(m))
        val r = EntreeFiable()
        var traites = 0
        fun recoit(o: JSONObject) { if (Fiabilite.numerote(o)) { if (r.neuf(o)) traites++ } else traites += 0 }
        recoit(m); recoit(sante); recoit(m); recoit(sante); recoit(m)
        assertEquals("traité une seule fois malgré les messages de santé entre les renvois", 1, traites)
    }

    @Test fun laQualiteDeLiaisonMonteAvecLesProblemes() {
        assertEquals(0, Fiabilite.niveauQualite(20, 800, 0, true))
        assertEquals(1, Fiabilite.niveauQualite(250, 800, 0, true))
        assertEquals(1, Fiabilite.niveauQualite(20, 4000, 0, true))
        assertEquals(1, Fiabilite.niveauQualite(20, 800, 2, true))
        assertEquals(2, Fiabilite.niveauQualite(700, 800, 0, true))
        assertEquals(2, Fiabilite.niveauQualite(20, 7000, 0, true))
        assertEquals(2, Fiabilite.niveauQualite(20, 100, 0, false))
    }

    @Test fun laLatenceEstLisseeEtLeMaximumGarde() {
        val m = MesureLatence()
        m.ajouter(10); m.ajouter(10); m.ajouter(300)
        assertEquals(3, m.nombre)
        assertEquals(300L, m.maximum)
        assertTrue(m.moyenne > 10.0 && m.moyenne < 300.0)
        m.remettre()
        assertEquals(0L, m.maximum)
    }

    @Test fun laMiseAJourChoisitLeFichierDeLaBonneArchitecture() {
        val o = JSONObject().put("apk", "commun").put("apk_arm64-v8a", "a64").put("apk_armeabi-v7a", "a32").put("apk_x86_64", "x64")
        assertEquals("apk_arm64-v8a", AutoMaj.cleDepuis(listOf("arm64-v8a", "armeabi-v7a"), o, "apk"))
        assertEquals("apk_armeabi-v7a", AutoMaj.cleDepuis(listOf("armeabi-v7a", "armeabi"), o, "apk"))
        assertEquals("un appareil x86_64 qui sait aussi traduire l'ARM prend le x86_64", "apk_x86_64", AutoMaj.cleDepuis(listOf("x86_64", "x86", "arm64-v8a"), o, "apk"))
        assertEquals("apk", AutoMaj.cleDepuis(listOf("mips"), o, "apk"))
        assertEquals("sha256_armeabi-v7a", AutoMaj.cleDepuis(listOf("armeabi-v7a"), JSONObject().put("sha256_armeabi-v7a", "x"), "sha256"))
    }
}
