package fr.hadesdray.entiti

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException

/** Essais de la fenêtre d'appli : flux, taille de capture, correspondance fenêtre/image, gestes, double tapotement, lancer. */
class AppliTest {
    private fun fen(x: Double = 0.0, y: Double = 0.0, w: Double = 160.0, h: Double = 100.0): Fenetre {
        val f = Fenetre(1, "appli", x, y, w, h, 1); f.vw = 1280; f.vh = 800; f.hote = "a"; f.pkg = "p"; return f
    }

    @Test fun fluxAllerRetour() {
        val sortie = ByteArrayOutputStream()
        val o = DataOutputStream(sortie)
        FluxAppli.ecrireEntete(o)
        FluxAppli.ecrirePaquet(o, FluxAppli.paquetDim(1152, 720))
        FluxAppli.ecrirePaquet(o, PaquetVideo(FluxAppli.CONFIG, 0L, byteArrayOf(0, 0, 0, 1, 103)))
        FluxAppli.ecrirePaquet(o, PaquetVideo(FluxAppli.CLE, 33000L, ByteArray(500) { it.toByte() }))
        FluxAppli.ecrirePaquet(o, PaquetVideo(FluxAppli.BATTEMENT, 0L, ByteArray(0)))
        val i = DataInputStream(ByteArrayInputStream(sortie.toByteArray()))
        assertTrue(FluxAppli.lireEntete(i))
        val dim = FluxAppli.lirePaquet(i)!!
        assertArrayEquals(intArrayOf(1152, 720), FluxAppli.lireDim(dim))
        assertEquals(FluxAppli.CONFIG, FluxAppli.lirePaquet(i)!!.type)
        val cle = FluxAppli.lirePaquet(i)!!
        assertEquals(FluxAppli.CLE, cle.type); assertEquals(33000L, cle.pts); assertEquals(500, cle.donnees.size); assertEquals(7, cle.donnees[7].toInt())
        assertEquals(FluxAppli.BATTEMENT, FluxAppli.lirePaquet(i)!!.type)
        try { FluxAppli.lirePaquet(i); assertTrue("fin du flux attendue", false) } catch (e: EOFException) { }
    }

    @Test fun fluxIncoherentRefuse() {
        val o = ByteArrayOutputStream(); val d = DataOutputStream(o)
        d.writeByte(9); d.writeLong(0); d.writeInt(4); d.write(ByteArray(4))
        assertNull(FluxAppli.lirePaquet(DataInputStream(ByteArrayInputStream(o.toByteArray()))))
        val o2 = ByteArrayOutputStream(); val d2 = DataOutputStream(o2)
        d2.writeByte(FluxAppli.CLE); d2.writeLong(0); d2.writeInt(FluxAppli.MAX + 1)
        assertNull(FluxAppli.lirePaquet(DataInputStream(ByteArrayInputStream(o2.toByteArray()))))
        assertFalse(FluxAppli.lireEntete(DataInputStream(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)))))
        assertNull(FluxAppli.lireDim(PaquetVideo(FluxAppli.DIM, 0, ByteArray(3))))
    }

    @Test fun tailleDeCapture() {
        assertArrayEquals(intArrayOf(1152, 720), CaptureCalc.taille(1280, 800))
        assertArrayEquals(intArrayOf(1280, 720), CaptureCalc.taille(2560, 1440))
        assertArrayEquals(intArrayOf(720, 1152), CaptureCalc.taille(800, 1280))
        val p = CaptureCalc.taille(1024, 600)
        assertTrue(p[0] % 16 == 0 && p[1] % 16 == 0 && p[0] <= 1280 && p[1] <= 720)
        val g = CaptureCalc.taille(2560, 1800)
        assertTrue(g[0] <= 1280 && g[1] <= 720 && g[0] % 16 == 0 && g[1] % 16 == 0)
        assertTrue(CaptureCalc.debit(1280, 720, 0) > CaptureCalc.debit(1280, 720, 2))
        assertTrue(CaptureCalc.debit(1280, 720, 3) >= 450_000)
    }

    @Test fun fenetreVersImage() {
        val f = fen(0.0, 0.0, 160.0, 11.0 + 100.0)   // corps 160 x 100 = rapport 1,6
        val c = MurAppli.contenu(f)
        assertEquals(0.0, c[0], 1e-6); assertEquals(11.0, c[1], 1e-6); assertEquals(160.0, c[2], 1e-6); assertEquals(111.0, c[3], 1e-6)
        val m = MurAppli.versImage(f, 80.0, 61.0)!!
        assertEquals(0.5, m[0], 1e-6); assertEquals(0.5, m[1], 1e-6)
        assertNull(MurAppli.versImage(f, 80.0, 5.0))   // barre de titre : pas dans l'image
        val b = MurAppli.versImageBorne(f, 500.0, -40.0)
        assertEquals(1.0, b[0], 1e-9); assertEquals(0.0, b[1], 1e-9)
        // fenêtre plus large que l'image : bandes noires sur les côtés
        val l = fen(0.0, 0.0, 300.0, 111.0)
        val cl = MurAppli.contenu(l)
        assertEquals(160.0, cl[2] - cl[0], 1e-6); assertEquals(70.0, cl[0], 1e-6)
        assertNull(MurAppli.versImage(l, 10.0, 60.0))
    }

    @Test fun gabaritCentreAuxQuatreCinquiemes() {
        val g = MurAppli.gabarit(doubleArrayOf(0.0, 0.0, 600.0, 300.0), 1.6)
        assertEquals(1.6, g[2] / (g[3] - MurBureau.BARRE), 1e-6)
        assertTrue(g[2] <= 600 * MurAppli.PART + 1e-6 && g[3] <= 300 * MurAppli.PART + 1e-6)
        assertEquals(300.0, g[0] + g[2] / 2, 1e-6); assertEquals(150.0, g[1] + g[3] / 2, 1e-6)
    }

    @Test fun tabletteEntiere() {
        val a = EcranMur("a", "A", 1280, 800, 7.0, 100.0, 50.0, 0, true)
        val b = EcranMur("b", "B", 1280, 800, 7.0, 300.0, 50.0, 0, true)
        val ab = a.actif()
        val f = fen(ab[0] + 5, ab[1] + 5, 60.0, 40.0)
        assertEquals("a", MurAppli.tabletteEntiere(f, listOf(a, b)))
        f.x = ab[2] - 30   // à cheval sur le bord
        assertNull(MurAppli.tabletteEntiere(f, listOf(a, b)))
        b.connecte = false
        val bb = b.actif(); f.x = bb[0] + 5; f.y = bb[1] + 5
        assertNull(MurAppli.tabletteEntiere(f, listOf(a, b)))
    }

    @Test fun gesteTapAppuiGlisse() {
        val tap = GesteAppli.resumer(listOf(PointGeste(0.5, 0.5, 0), PointGeste(0.501, 0.5, 80)))!!
        assertEquals("tap", tap.genre); assertEquals(1, tap.points.size)
        val appui = GesteAppli.resumer(listOf(PointGeste(0.5, 0.5, 0), PointGeste(0.5, 0.5, 900)))!!
        assertEquals("appui", appui.genre); assertEquals(900L, appui.duree)
        val brut = (0..100).map { PointGeste(0.1 + it * 0.008, 0.5, it * 10L) }
        val g = GesteAppli.resumer(brut)!!
        assertEquals("glisse", g.genre)
        assertTrue(g.points.size <= 24 && g.points.size >= 2)
        assertEquals(0.1, g.points.first().u, 1e-9); assertEquals(0.9, g.points.last().u, 1e-9)
        for (k in 1 until g.points.size) assertTrue(g.points[k].t > g.points[k - 1].t)
        assertNull(GesteAppli.resumer(emptyList()))
        val long = GesteAppli.resumer(listOf(PointGeste(0.1, 0.1, 0), PointGeste(0.9, 0.9, 60000)))!!
        assertEquals(GesteAppli.DUREE_MAX, long.duree)
    }

    @Test fun doubleTapotement() {
        val d = DetecteurDoubleTap()
        assertFalse(d.tapote(1, 10.0, 10.0, 1000))
        assertTrue(d.tapote(1, 12.0, 11.0, 1250))
        assertFalse(d.tapote(1, 12.0, 11.0, 1300))   // le double a été consommé
        assertFalse(d.tapote(1, 10.0, 10.0, 5000))
        assertFalse(d.tapote(1, 10.0, 10.0, 6000))   // trop lent
        assertFalse(d.tapote(2, 10.0, 10.0, 6100))   // autre fenêtre
        assertFalse(d.tapote(2, 200.0, 10.0, 6200))  // trop loin
    }

    @Test fun lancerRalentitEtS_arrete() {
        val i = Inertie(900.0, 0.0)
        var x = 0.0; var n = 0
        while (!i.fini && n < 1000) { x += i.pas(1.0 / 30)[0]; n++ }
        assertTrue(i.fini)
        assertTrue("distance raisonnable : $x", x > 150 && x < 450)
        assertTrue(n < 200)
    }

    @Test fun fileVideoJetteLesDifferentiellesEnRetard() {
        val q = FileVideo(3)
        assertTrue(q.offrir(PaquetVideo(FluxAppli.DIM, 0, ByteArray(8))))
        assertTrue(q.offrir(PaquetVideo(FluxAppli.CONFIG, 0, ByteArray(2))))
        assertTrue(q.offrir(PaquetVideo(FluxAppli.DELTA, 1, ByteArray(2))))   // pas encore d'image complète : jetée
        assertTrue(q.offrir(PaquetVideo(FluxAppli.CLE, 2, ByteArray(2))))
        assertFalse(q.offrir(PaquetVideo(FluxAppli.DELTA, 3, ByteArray(2))))  // file pleine : débordement
        // seules les images de contrôle sont gardées, puis on attend la prochaine image complète
        assertEquals(FluxAppli.DIM, q.prendre(10)!!.type)
        assertEquals(FluxAppli.CONFIG, q.prendre(10)!!.type)
        assertNull(q.prendre(10))
        assertTrue(q.attendreCle)
        assertTrue(q.offrir(PaquetVideo(FluxAppli.DELTA, 4, ByteArray(2))))
        assertNull(q.prendre(10))
        assertTrue(q.offrir(PaquetVideo(FluxAppli.CLE, 5, ByteArray(2))))
        assertEquals(FluxAppli.CLE, q.prendre(10)!!.type)
    }

    @Test fun fenetreAppliAllerRetourJson() {
        val f = fen(10.0, 20.0, 150.0, 110.0)
        f.titre = "YouPub"; f.hote = "t1"; f.pkg = "fr.hadesdray.youpub"; f.vw = 1152; f.vh = 720
        val g = Fenetre.depuisJson(JSONObject(f.versJson().toString()))
        assertEquals("appli", g.type); assertEquals("t1", g.hote); assertEquals("fr.hadesdray.youpub", g.pkg)
        assertEquals(1152, g.vw); assertEquals(720, g.vh); assertEquals("YouPub", g.titre)
        assertNotNull(g)
    }

    @Test fun tuilesAvecApplis() {
        assertEquals("Applis", MurBureau.TUILES.last())
        val a = Fenetre(1, "accueil", 0.0, 0.0, 200.0, 140.0, 1)
        for (i in MurBureau.TUILES.indices) {
            val t = MurBureau.rectTuile(a, i)
            assertEquals(i, MurBureau.tuile(a, (t[0] + t[2]) / 2, (t[1] + t[3]) / 2))
        }
    }
}

class VueMurTest {
    private fun t(id: String, cx: Double) = EcranMur(id, id, 1280, 800, 7.0, cx, 0.0, 0, true)

    @Test fun zoomIdentiteEtMinimum() {
        val a = t("a", 0.0); val l0 = a.actif(); val b2 = t("b", l0[2] - l0[0]); val c2 = t("c", 2 * (l0[2] - l0[0]))
        val plan = listOf(a, b2, c2)
        val b = MurGeo.boite(plan)
        val mn = VueMur.smin(plan)
        assertTrue(mn < 0.4 && mn > 0.2)
        val c1 = VueMur.centre(b, 1.0, mn, 5.0, 5.0)
        assertEquals((b[0] + b[2]) / 2, c1[0], 1e-9)
        val p = VueMur.versPhysique(b, 1.0, c1, 10.0, 20.0)
        assertEquals(10.0, p[0], 1e-9); assertEquals(20.0, p[1], 1e-9)
        // au minimum, tout le mur tient dans la tablette-ancre (a)
        val ca = VueMur.centre(b, mn, mn, 0.0, 0.0)
        val q0 = VueMur.versPhysique(b, mn, ca, b[0], b[1]); val q1 = VueMur.versPhysique(b, mn, ca, b[2], b[3])
        val ac = a.actif()
        assertTrue(q0[0] >= ac[0] && q0[1] >= ac[1] && q1[0] <= ac[2] && q1[1] <= ac[3])
        // aller-retour toucher
        val r = VueMur.versMur(b, mn, ca, 3.0, 4.0); val s = VueMur.versPhysique(b, mn, ca, r[0], r[1])
        assertEquals(3.0, s[0], 1e-9); assertEquals(4.0, s[1], 1e-9)
        assertFalse(VueMur.dansLeMur(b, b[2] + 1, 0.0))
    }
}
