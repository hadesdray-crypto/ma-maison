package fr.hadesdray.entiti

import org.junit.Assert.assertTrue
import org.junit.Test

/** Essais du mur d'écrans : portions de chaque écran, synchro d'horloge, dérive vidéo, diaporama, écosystème partagé. */
class MurCoeurTest {
    private fun ok(c: Boolean, m: String) = assertTrue(m, c)

    @Test fun geometrieHorlogeSynchroEcosysteme() {

    // géométrie : Nexus 7 (1280x800, 7") et Logicom (1024x600, 10") côte à côte
    val a = EcranMur("a","Nexus",1280,800,7.0, 0.0,0.0,0)
    ok(Math.abs(a.largeurMm - 150.8) < 2.0, "largeur Nexus ${a.largeurMm}")
    val b = EcranMur("b","Logicom",1024,600,10.0, 0.0,0.0,0)
    b.cx = a.actif()[2] + 10 + b.largeurMm/2; b.cy = 0.0
    val bx = MurGeo.boite(listOf(a,b))
    val c = MurGeo.contenu(bx, 16.0/9, false)
    ok(c[0] >= bx[0]-1e-6 && c[2] <= bx[2]+1e-6 && c[1] >= bx[1]-1e-6 && c[3] <= bx[3]+1e-6, "contenu dans la boite")
    ok(Math.abs((c[2]-c[0])/(c[3]-c[1]) - 16.0/9) < 1e-6, "aspect conserve")
    val cr = MurGeo.contenu(bx, 16.0/9, true)
    ok(cr[0] <= bx[0]+1e-6 && cr[2] >= bx[2]-1e-6 && cr[1] <= bx[1]+1e-6 && cr[3] >= bx[3]-1e-6, "remplir couvre la boite")
    val pa = MurGeo.portion(a, cr); val pb = MurGeo.portion(b, cr)
    ok(pa[2] <= pb[0] + 1e-9, "portions disjointes (trou entre les ecrans) ${pa[2]} ${pb[0]}")
    ok(pa[0] >= 0 && pb[2] <= 1.0, "portions dans 0..1")
    // aller-retour pixel/mur pour chaque rotation
    for (r in listOf(0,90,180,270)) {
        val e = EcranMur("x","t",1280,800,7.0, 123.0, -45.0, r)
        for (p in listOf(doubleArrayOf(0.0,0.0), doubleArrayOf(1279.0,799.0), doubleArrayOf(640.0,400.0), doubleArrayOf(100.0,700.0))) {
            val m = MurGeo.versMur(e, p[0], p[1]); val q = MurGeo.versPixel(e, m[0], m[1])
            ok(Math.abs(q[0]-p[0])<1e-6 && Math.abs(q[1]-p[1])<1e-6, "aller-retour rot $r")
            val ac = e.actif(); ok(m[0] >= ac[0]-1e-6 && m[0] <= ac[2]+1e-6 && m[1] >= ac[1]-1e-6 && m[1] <= ac[3]+1e-6, "pixel dans zone actif rot $r")
        }
    }
    // rotation 90 : le haut du mur est a droite/gauche de l'ecran
    val e90 = EcranMur("x","t",1280,800,7.0, 0.0, 0.0, 90)
    ok(e90.actif()[2]-e90.actif()[0] < e90.actif()[3]-e90.actif()[1], "rot 90 = portrait")
    val cadre = MurGeo.cadrePx(e90); ok(cadre[0]==800 && cadre[1]==1280, "cadre echange")
    // placement
    val pl = MurGeo.placer(a, cr)
    ok(pl.largeur > 0 && Math.abs(pl.largeur/a.pxParMm - (cr[2]-cr[0])) < 1e-6, "placement taille")
    // horloge : decalage 5000 ms, latences asymetriques
    val h = EstimHorloge()
    val chefDe = { local: Long -> local + 5000 }
    var t = 1000L
    val aller = listOf(40L, 8L, 25L, 60L); val retour = listOf(10L, 6L, 30L, 5L)
    for (i in 0 until 4) { val t0 = t; val tc = chefDe(t0 + aller[i]); val t1 = t0 + aller[i] + retour[i]; h.ajouter(t0, tc, t1); t += 1000 }
    ok(Math.abs(h.decalage - 5000) <= 3, "horloge decalage ${h.decalage}")
    ok(h.precision <= 7, "precision ${h.precision}")
    // derive
    ok(MurSynchro.corriger(10).vitesse == 1f && !MurSynchro.corriger(10).saut, "pas de correction < 25ms")
    ok(MurSynchro.corriger(300).vitesse < 1f, "en avance -> ralentir")
    ok(MurSynchro.corriger(-300).vitesse > 1f, "en retard -> accelerer")
    ok(MurSynchro.corriger(-2000).saut, "grand ecart -> saut")
    ok(MurSynchro.corriger(5000).vitesse == 1f, "saut vitesse 1")
    ok(MurSynchro.posAttendue(1000, 50000, 52500, true) == 3500L, "pos attendue")
    ok(MurSynchro.posAttendue(1000, 50000, 52500, false) == 1000L, "pos pause")
    ok(MurSynchro.indicePhoto(1000, 1000, 10000, 5) == 0 && MurSynchro.indicePhoto(1000, 31000, 10000, 5) == 3 && MurSynchro.indicePhoto(1000, 61000, 10000, 5) == 1, "diaporama")
    ok(MurSynchro.indicePhoto(5000, 100, 10000, 5) == 4, "diaporama avant debut")
    // ecosysteme : deux tablettes, memes evenements, ordres d'arrivee differents -> meme resultat
    val s1 = SimEco(42, 0.0,0.0,500.0,300.0); val s2 = SimEco(42, 0.0,0.0,500.0,300.0)
    val ev1 = EvenementEco(300, "lancer", 100.0, 100.0, 300.0, 50.0); val ev2 = EvenementEco(900, "toucher", 250.0, 150.0, 0.0, 0.0)
    s1.ajouter(ev1); s1.ajouter(ev2); s1.avancerJusque(3000)
    s2.avancerJusque(1200); s2.ajouter(ev2); s2.ajouter(ev1)  // evenements en retard : rejoue depuis un instantane
    s2.avancerJusque(3000)
    ok(s1.empreinte() == s2.empreinte(), "simulation identique malgre evenements tardifs")
    val s3 = SimEco(42, 0.0,0.0,500.0,300.0); s3.ajouter(ev1); s3.ajouter(ev2); s3.avancerJusque(1500); s3.avancerJusque(3000)
    ok(s1.empreinte() == s3.empreinte(), "simulation identique par etapes")
    ok(s1.etat.poissons.all { it.x in 0.0..500.0 && it.y in 0.0..300.0 }, "poissons dans le mur")
    val sx = SimEco(7, 0.0,0.0,500.0,300.0); sx.avancerJusque(60*3600L)
    ok(sx.etat.poissons.all { it.x in 0.0..500.0 && it.y in 0.0..300.0 }, "1 heure : toujours dans le mur")
    ok(s1.etat.objets.isEmpty() || s1.etat.objets.all { it.x in 0.0..500.0 }, "objets bornes")
    }

    @Test fun evenementsTardifsMultiples() {

    val e1 = EvenementEco(300, "lancer", 100.0, 100.0, 300.0, 50.0); val e2 = EvenementEco(700, "toucher", 250.0, 150.0, 0.0, 0.0); val e3 = EvenementEco(1000, "lancer", 50.0, 50.0, -200.0, 90.0)
    val a = SimEco(5, 0.0,0.0,500.0,300.0); a.ajouter(e1); a.ajouter(e2); a.ajouter(e3); a.avancerJusque(4000)
    val b = SimEco(5, 0.0,0.0,500.0,300.0); b.avancerJusque(2500); b.ajouter(e3); b.ajouter(e2); b.ajouter(e1); b.avancerJusque(3000); b.ajouter(EvenementEco(2900,"toucher",10.0,10.0,0.0,0.0)); b.avancerJusque(4000)
    val c = SimEco(5, 0.0,0.0,500.0,300.0); c.ajouter(e1); c.ajouter(e2); c.ajouter(e3); c.ajouter(EvenementEco(2900,"toucher",10.0,10.0,0.0,0.0)); c.avancerJusque(4000)
    ok(b.empreinte()==c.empreinte(), "evenements tardifs multiples")

    }

    @Test fun bureauFenetresToucherEtNavigateur() {
        val b = Bureau()
        val box = doubleArrayOf(0.0, 0.0, 400.0, 150.0)
        val g = MurBureau.gabarit("accueil", box)
        val a = Fenetre(1, "accueil", g[0], g[1], g[2], g[3], 1); b.fenetres.add(a)
        val n = Fenetre(2, "nav", 100.0, 20.0, 200.0, 120.0, 2); b.fenetres.add(n)
        ok(b.toucher(120.0, 25.0)!!.first.id == 2 && b.toucher(120.0, 25.0)!!.second == "titre", "titre de la fenetre du dessus")
        ok(b.toucher(290.0, 25.0)!!.second == "fermer", "fermer")
        ok(b.toucher(280.0, 25.0)!!.second == "plein", "plein mur")
        ok(b.toucher(295.0, 135.0)!!.second == "redim", "poignee de redimensionnement")
        ok(b.toucher(5.0, 5.0) == null, "le fond n'est aucune fenetre")
        for (i in MurBureau.TUILES.indices) {
            val t = MurBureau.rectTuile(a, i)
            ok(MurBureau.tuile(a, (t[0] + t[2]) / 2, (t[1] + t[3]) / 2) == i, "tuile $i touchable")
            ok(t[2] <= a.x + a.w && t[3] <= a.y + a.h, "tuile $i dans la fenetre")
        }
        n.entrees = (0 until 40).map { Entree("n$it", it % 2 == 0, "c$it", "") }
        val c = n.corps(); val par = MurBureau.lignesParPage(n)
        ok(par >= 5, "lignes par page")
        ok(MurBureau.cibleNav(n, c[0] + 10, c[1] + 3) == "retour", "retour")
        ok(MurBureau.cibleNav(n, c[0] + 10, c[3] - 3) == "prec" && MurBureau.cibleNav(n, c[2] - 10, c[3] - 3) == "suiv", "pages")
        ok(MurBureau.cibleNav(n, c[0] + 30, c[1] + MurBureau.ENTETE + 1) == "ligne:0", "ligne 0")
        n.page = 1
        ok(MurBureau.cibleNav(n, c[0] + 30, c[1] + MurBureau.ENTETE + MurBureau.RANGEE + 1) == "ligne:" + (par + 1), "page 2 ligne 1")
        n.x = -500.0; n.y = 900.0; MurBureau.limiter(n, box)
        ok(n.x >= box[0] - n.w && n.y <= box[3], "une fenetre ne sort jamais entierement du mur")
    }
}

class ZoomAimanteTest {
    @org.junit.Test fun presqueUnRevientAUn() {
        org.junit.Assert.assertEquals(1.0, VueMur.aimanter(0.95), 0.0)
        org.junit.Assert.assertEquals(0.6, VueMur.aimanter(0.6), 0.0)
    }
    @org.junit.Test fun noteNeufEvitePartieBasse() {
        org.junit.Assert.assertEquals(0.5f, ZoneAbimee.parDefaut("SM-N960F"), 0f)
        org.junit.Assert.assertEquals(0f, ZoneAbimee.parDefaut("Nexus 7"), 0f)
        org.junit.Assert.assertEquals(0f, ZoneAbimee.parDefaut(null), 0f)
    }
}

class HublotGeoTest {
    private val pa = doubleArrayOf(-100.0, -60.0, 0.0); private val pb = doubleArrayOf(100.0, -60.0, 0.0); private val pc = doubleArrayOf(-100.0, 60.0, 0.0)

    @org.junit.Test fun oeilCentreProjetteSymetrique() {
        val m = HublotGeo.kooima(pa, pb, pc, doubleArrayOf(0.0, 0.0, 400.0), 50.0, 5000.0)
        // un point juste derrière le centre de l'écran tombe au centre
        val c = HublotGeo.appliquer(m, 0.0, 0.0, -300.0)
        org.junit.Assert.assertEquals(0.0, c[0] / c[2], 1e-6); org.junit.Assert.assertEquals(0.0, c[1] / c[2], 1e-6)
        // les bords de l'écran dans son plan tombent exactement sur les bords de l'image
        val g = HublotGeo.appliquer(m, -100.0, -60.0, 0.0); val d = HublotGeo.appliquer(m, 100.0, 60.0, 0.0)
        org.junit.Assert.assertEquals(-1.0, g[0] / g[2], 1e-5); org.junit.Assert.assertEquals(-1.0, g[1] / g[2], 1e-5)
        org.junit.Assert.assertEquals(1.0, d[0] / d[2], 1e-5); org.junit.Assert.assertEquals(1.0, d[1] / d[2], 1e-5)
    }

    @org.junit.Test fun oeilDecaleFaitBougerLeDecorDansLeSensInverse() {
        val m0 = HublotGeo.kooima(pa, pb, pc, doubleArrayOf(0.0, 0.0, 400.0), 50.0, 5000.0)
        val m1 = HublotGeo.kooima(pa, pb, pc, doubleArrayOf(100.0, 0.0, 400.0), 50.0, 5000.0)
        val a = HublotGeo.appliquer(m0, 0.0, 0.0, -600.0); val b = HublotGeo.appliquer(m1, 0.0, 0.0, -600.0)
        org.junit.Assert.assertTrue("le décor lointain glisse vers la gauche quand l'œil va à droite", b[0] / b[2] < a[0] / a[2] - 0.05)
        // les points du plan de l'écran ne bougent pas (c'est la fenêtre)
        val e0 = HublotGeo.appliquer(m0, 50.0, 20.0, 0.0); val e1 = HublotGeo.appliquer(m1, 50.0, 20.0, 0.0)
        org.junit.Assert.assertEquals(e0[0] / e0[2], e1[0] / e1[2], 1e-5)
    }

    @org.junit.Test fun orthoCouvreLEcran() {
        val m = HublotGeo.ortho(pa, pb, pc)
        val g = HublotGeo.appliquer(m, -100.0, -60.0, 0.0); val d = HublotGeo.appliquer(m, 100.0, 60.0, 0.0)
        org.junit.Assert.assertEquals(-1.0, g[0], 1e-5); org.junit.Assert.assertEquals(1.0, d[1], 1e-5)
    }

    @org.junit.Test fun visageProcheEtLoin() {
        val proche = HublotGeo.oeilDepuisVisage(0.0, 0.0, 0.5, 60.0, 0.0, 0.0)
        val loin = HublotGeo.oeilDepuisVisage(0.0, 0.0, 0.1, 60.0, 0.0, 0.0)
        org.junit.Assert.assertTrue(proche[2] < loin[2])
    }

    @org.junit.Test fun postureDeLAccelerometre() {
        org.junit.Assert.assertEquals("plat", Posture.classer(0.1, 0.2, 9.8))
        org.junit.Assert.assertEquals("plat", Posture.classer(0.1, 0.2, -9.8))
        org.junit.Assert.assertEquals("vertical", Posture.classer(0.2, 9.8, 0.5))
        org.junit.Assert.assertEquals("penche", Posture.classer(0.0, 6.9, 6.9))
        org.junit.Assert.assertEquals("sol", Posture.role("plat", true))
        org.junit.Assert.assertEquals("fenetre", Posture.role("vertical", false))
    }
}
