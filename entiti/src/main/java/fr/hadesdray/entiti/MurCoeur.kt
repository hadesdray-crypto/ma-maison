package fr.hadesdray.entiti

import org.json.JSONArray
import org.json.JSONObject

/*
 * Mur d'écrans : calculs purs (sans Android) — géométrie du plan, horloge commune, correction de dérive vidéo,
 * indice de diaporama et écosystème déterministe. Tout est en millimètres dans le repère du « grand écran ».
 */

/** Une tablette dans le plan : centre (cx, cy) en mm, rotation en degrés (0, 90, 180, 270) dont la tablette est tournée. */
class EcranMur(
    val id: String,
    var nom: String,
    var wPx: Int,
    var hPx: Int,
    var diag: Double,
    var cx: Double = 0.0,
    var cy: Double = 0.0,
    var rot: Int = 0,
    var connecte: Boolean = false
) {
    /** Bulle : tablette reliée mais pas encore glissée dans le grand écran (cx, cy = sa bulle sur le mur). */
    var detache = false
    /** Bords de la tablette en mm : gauche, haut, droite, bas (dans le repère de la tablette) ; null = marge générale. */
    var bords: DoubleArray? = null
    /** > 0 : posée par-dessus les autres (tablette sans bord superposée à une tablette à bords). */
    var couche = 0
    /** Proximité du chef, de 0 (loin) à 100 (contre lui) : Bluetooth si disponible, sinon qualité du Wi-Fi. */
    var proximite = 100
    val impair: Boolean get() = ((rot % 180) + 180) % 180 == 90

    /** Pixels par millimètre (taille réelle : diagonale en pouces). */
    val pxParMm: Double get() {
        val d = Math.max(0.5, diag) * 25.4
        return Math.hypot(wPx.toDouble(), hPx.toDouble()) / d
    }
    val largeurMm: Double get() = wPx / pxParMm
    val hauteurMm: Double get() = hPx / pxParMm

    /** Zone d'image dans le repère du mur (déjà tournée). */
    fun actif(): DoubleArray {
        val hw = (if (impair) hauteurMm else largeurMm) / 2
        val hh = (if (impair) largeurMm else hauteurMm) / 2
        return doubleArrayOf(cx - hw, cy - hh, cx + hw, cy + hh)
    }

    /** Bords dans le repère du mur : gauche, haut, droite, bas (la tablette tournée de 90° a ses bords tournés avec elle). */
    fun bordsMur(marge: Double): DoubleArray {
        val b = bords ?: doubleArrayOf(marge, marge, marge, marge)
        return when (((rot % 360) + 360) % 360) {
            90 -> doubleArrayOf(b[3], b[0], b[1], b[2])
            180 -> doubleArrayOf(b[2], b[3], b[0], b[1])
            270 -> doubleArrayOf(b[1], b[2], b[3], b[0])
            else -> doubleArrayOf(b[0], b[1], b[2], b[3])
        }
    }

    /** Cadre extérieur de la tablette (image + bords, côté par côté). */
    fun externe(marge: Double): DoubleArray {
        val a = actif()
        val b = bordsMur(marge)
        return doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] + b[2], a[3] + b[3])
    }

    /** Rayon de la bulle (mm) : plus la tablette est grande, plus la bulle l'est. */
    fun rayonBulle(): Double = 10.0 + 1.1 * Math.max(3.0, diag)

    fun versJson(): JSONObject {
        val o = JSONObject().put("id", id).put("nom", nom).put("w", wPx).put("h", hPx).put("diag", diag)
            .put("cx", cx).put("cy", cy).put("rot", rot).put("c", connecte)
        if (detache) o.put("db", true)
        if (couche != 0) o.put("co", couche)
        if (proximite != 100) o.put("px", proximite)
        bords?.let { o.put("bd", JSONArray().put(it[0]).put(it[1]).put(it[2]).put(it[3])) }
        return o
    }

    companion object {
        fun depuisJson(o: JSONObject): EcranMur {
            val e = EcranMur(
                o.getString("id"), o.optString("nom", "Tablette"), o.optInt("w", 1280), o.optInt("h", 800), o.optDouble("diag", 7.0),
                o.optDouble("cx", 0.0), o.optDouble("cy", 0.0), o.optInt("rot", 0), o.optBoolean("c", false)
            )
            e.detache = o.optBoolean("db", false)
            e.couche = o.optInt("co", 0)
            e.proximite = o.optInt("px", 100)
            val b = o.optJSONArray("bd")
            if (b != null && b.length() == 4) e.bords = doubleArrayOf(b.optDouble(0), b.optDouble(1), b.optDouble(2), b.optDouble(3))
            return e
        }
    }
}

/** Position d'une vue dans le cadre de l'écran (pixels, repère aligné sur le mur avant rotation du cadre). */
class Placement(val gauche: Double, val haut: Double, val largeur: Double, val hauteur: Double)

object MurGeo {
    /** Boîte englobante des zones d'image (x0, y0, x1, y1). */
    fun boite(l0: List<EcranMur>): DoubleArray {
        val l = l0.filter { !it.detache }
        if (l.isEmpty()) return doubleArrayOf(0.0, 0.0, 100.0, 100.0)
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        for (e in l) {
            val a = e.actif()
            x0 = Math.min(x0, a[0]); y0 = Math.min(y0, a[1]); x1 = Math.max(x1, a[2]); y1 = Math.max(y1, a[3])
        }
        return doubleArrayOf(x0, y0, x1, y1)
    }

    /** Rectangle du contenu (rapport l/h = aspect) dans la boîte : entier (contain) ou qui remplit tout (cover). */
    fun contenu(b: DoubleArray, aspect: Double, remplir: Boolean): DoubleArray {
        val bw = b[2] - b[0]; val bh = b[3] - b[1]
        val a = if (aspect > 0.01) aspect else 1.7778
        var w: Double; var h: Double
        val boiteLarge = bw / bh >= a
        if (boiteLarge != remplir) { h = bh; w = bh * a } else { w = bw; h = bw / a }
        val x = b[0] + (bw - w) / 2; val y = b[1] + (bh - h) / 2
        return doubleArrayOf(x, y, x + w, y + h)
    }

    /** Où poser le contenu dans le cadre aligné de cet écran (le cadre est ensuite tourné de -rot degrés). */
    fun placer(e: EcranMur, c: DoubleArray): Placement {
        val a = e.actif()
        val k = e.pxParMm
        return Placement((c[0] - a[0]) * k, (c[1] - a[1]) * k, (c[2] - c[0]) * k, (c[3] - c[1]) * k)
    }

    /** Taille en pixels du cadre aligné (largeur et hauteur échangées si la tablette est tournée de 90 ou 270). */
    fun cadrePx(e: EcranMur): IntArray = if (e.impair) intArrayOf(e.hPx, e.wPx) else intArrayOf(e.wPx, e.hPx)

    /** Pixel de l'écran -> point du mur (mm). */
    fun versMur(e: EcranMur, px: Double, py: Double): DoubleArray {
        val dx = px - e.wPx / 2.0; val dy = py - e.hPx / 2.0
        val r = Math.toRadians(e.rot.toDouble())
        val fx = dx * Math.cos(r) - dy * Math.sin(r)
        val fy = dx * Math.sin(r) + dy * Math.cos(r)
        return doubleArrayOf(e.cx + fx / e.pxParMm, e.cy + fy / e.pxParMm)
    }

    /** Point du mur (mm) -> pixel de l'écran. */
    fun versPixel(e: EcranMur, x: Double, y: Double): DoubleArray {
        val fx = (x - e.cx) * e.pxParMm; val fy = (y - e.cy) * e.pxParMm
        val r = Math.toRadians(-e.rot.toDouble())
        return doubleArrayOf(e.wPx / 2.0 + fx * Math.cos(r) - fy * Math.sin(r), e.hPx / 2.0 + fx * Math.sin(r) + fy * Math.cos(r))
    }

    /** Proportion (0..1) du rectangle du contenu qui apparaît sur cet écran : x0, y0, x1, y1. */
    fun portion(e: EcranMur, c: DoubleArray): DoubleArray {
        val a = e.actif()
        val cw = c[2] - c[0]; val ch = c[3] - c[1]
        return doubleArrayOf(
            ((a[0] - c[0]) / cw).coerceIn(0.0, 1.0), ((a[1] - c[1]) / ch).coerceIn(0.0, 1.0),
            ((a[2] - c[0]) / cw).coerceIn(0.0, 1.0), ((a[3] - c[1]) / ch).coerceIn(0.0, 1.0)
        )
    }

    /** Les écrans se touchent ou se chevauchent-ils (pour avertir) ? */
    fun chevauche(a: EcranMur, b: EcranMur, marge: Double): Boolean {
        if (a.couche != b.couche || a.detache || b.detache) return false
        val p = a.externe(marge); val q = b.externe(marge)
        return p[0] < q[2] - 0.5 && q[0] < p[2] - 0.5 && p[1] < q[3] - 0.5 && q[1] < p[3] - 0.5
    }

    /**
     * Place la tablette e contre le bord du grand écran le plus proche du point (x, y) où on a lâché sa bulle.
     * Renvoie le côté choisi : 0 gauche, 1 haut, 2 droite, 3 bas. Les cadres extérieurs se touchent exactement.
     */
    private fun borne(v: Double, a: Double, b: Double): Double = if (a > b) (a + b) / 2 else v.coerceIn(a, b)

    fun integrer(e: EcranMur, autres: List<EcranMur>, x: Double, y: Double, marge: Double): Int {
        val l = autres.filter { !it.detache && it.id != e.id }
        if (l.isEmpty()) { e.cx = x; e.cy = y; e.detache = false; return 2 }
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        for (o in l) { val a = o.externe(marge); x0 = Math.min(x0, a[0]); y0 = Math.min(y0, a[1]); x1 = Math.max(x1, a[2]); y1 = Math.max(y1, a[3]) }
        // distance du point lâché à chacun des quatre bords (segments), qu'il soit dans le mur ou à côté
        fun seg(ax: Double, ay: Double, bx: Double, by: Double): Double {
            val px = x.coerceIn(Math.min(ax, bx), Math.max(ax, bx)); val py = y.coerceIn(Math.min(ay, by), Math.max(ay, by))
            return Math.hypot(x - px, y - py)
        }
        val d = doubleArrayOf(seg(x0, y0, x0, y1), seg(x0, y0, x1, y0), seg(x1, y0, x1, y1), seg(x0, y1, x1, y1))
        var c = 2
        for (i in 0..3) if (d[i] < d[c] - 1e-9) c = i
        e.detache = false
        val b = e.bordsMur(marge)
        val demiL = (e.actif()[2] - e.actif()[0]) / 2; val demiH = (e.actif()[3] - e.actif()[1]) / 2
        val cxm = (x0 + x1) / 2; val cym = (y0 + y1) / 2
        when (c) {
            0 -> { e.cx = x0 - b[2] - demiL; e.cy = borne(y, cym - (y1 - y0) / 2 - demiH + 20, cym + (y1 - y0) / 2 + demiH - 20) }
            2 -> { e.cx = x1 + b[0] + demiL; e.cy = borne(y, cym - (y1 - y0) / 2 - demiH + 20, cym + (y1 - y0) / 2 + demiH - 20) }
            1 -> { e.cy = y0 - b[3] - demiH; e.cx = borne(x, cxm - (x1 - x0) / 2 - demiL + 20, cxm + (x1 - x0) / 2 + demiL - 20) }
            else -> { e.cy = y1 + b[1] + demiH; e.cx = borne(x, cxm - (x1 - x0) / 2 - demiL + 20, cxm + (x1 - x0) / 2 + demiL - 20) }
        }
        // alignement doux sur le bord d'un voisin
        for (o in l) {
            val a = o.actif(); val m = e.actif()
            if (c == 0 || c == 2) {
                if (Math.abs(m[1] - a[1]) < 8) e.cy += a[1] - m[1] else if (Math.abs(m[3] - a[3]) < 8) e.cy += a[3] - m[3]
            } else {
                if (Math.abs(m[0] - a[0]) < 8) e.cx += a[0] - m[0] else if (Math.abs(m[2] - a[2]) < 8) e.cx += a[2] - m[2]
            }
        }
        return c
    }

    /** Aimantation d'une tablette qu'on déplace en (nx, ny) : cadres extérieurs bord contre bord, alignement sur les voisines. */
    fun aimanterTablette(e: EcranMur, plan: List<EcranMur>, m: Double, nx0: Double, ny0: Double): DoubleArray {
        var nx = nx0; var ny = ny0
        val me = e.actif()
        val bd = e.bordsMur(m)
        val demiL = (me[2] - me[0]) / 2; val demiH = (me[3] - me[1]) / 2
        for (o in plan) {
            if (o.id == e.id || o.detache || e.couche > 0) continue
            val oe = o.externe(m)
            if (Math.abs((nx - demiL - bd[0]) - oe[2]) < 9) nx = oe[2] + demiL + bd[0]
            if (Math.abs((nx + demiL + bd[2]) - oe[0]) < 9) nx = oe[0] - demiL - bd[2]
            if (Math.abs((ny - demiH - bd[1]) - oe[3]) < 9) ny = oe[3] + demiH + bd[1]
            if (Math.abs((ny + demiH + bd[3]) - oe[1]) < 9) ny = oe[1] - demiH - bd[3]
            if (Math.abs(ny - o.cy) < 6) ny = o.cy
            if (Math.abs(nx - o.cx) < 6) nx = o.cx
        }
        return doubleArrayOf(nx, ny)
    }

    /** Position où une bulle attend : près du bord droit du grand écran, les unes sous les autres. */
    fun placeBulle(boite: DoubleArray, rang: Int, rayon: Double): DoubleArray {
        val x = boite[2] - rayon - 14
        val y = boite[1] + rayon + 14 + rang * (2 * rayon + 8)
        return doubleArrayOf(Math.max(boite[0] + rayon, x), Math.min(boite[3] - rayon, y))
    }

    fun planVersJson(l: List<EcranMur>): JSONArray { val a = JSONArray(); for (e in l) a.put(e.versJson()); return a }
    fun planDepuisJson(a: JSONArray?): MutableList<EcranMur> {
        val l = ArrayList<EcranMur>()
        if (a != null) for (i in 0 until a.length()) try { l.add(EcranMur.depuisJson(a.getJSONObject(i))) } catch (e: Exception) { }
        return l
    }
}

/** Horloge commune type NTP : on garde le meilleur échange (celui dont l'aller-retour est le plus court). */
class EstimHorloge {
    private val offsets = ArrayList<DoubleArray>() // [rtt, offset]
    var decalage = 0L
        private set
    var precision = Long.MAX_VALUE
        private set
    val pret: Boolean get() = offsets.isNotEmpty()

    /** t0 : heure locale d'envoi ; tc : heure du chef à la réception ; t1 : heure locale du retour. */
    fun ajouter(t0: Long, tc: Long, t1: Long) {
        val rtt = (t1 - t0).toDouble()
        if (rtt < 0) return
        val off = tc - (t0 + t1) / 2.0
        offsets.add(doubleArrayOf(rtt, off))
        if (offsets.size > 10) offsets.removeAt(0)
        val m = offsets.minByOrNull { it[0] }!!
        decalage = Math.round(m[1])
        precision = Math.round(m[0] / 2)
    }

    fun versChef(local: Long): Long = local + decalage
    fun reinitialiser() { offsets.clear(); decalage = 0; precision = Long.MAX_VALUE }
}

/** Correction de dérive d'une vidéo : petits ajustements de vitesse, saut seulement si l'écart est grand. */
class Correction(val saut: Boolean, val vitesse: Float)

object MurSynchro {
    fun posAttendue(pos0: Long, t0: Long, maintenantChef: Long, lecture: Boolean): Long =
        if (!lecture) pos0 else pos0 + (maintenantChef - t0)

    /** ecart = position du lecteur - position attendue (ms) : positif = en avance. */
    fun corriger(ecart: Long): Correction = when {
        Math.abs(ecart) > 700 -> Correction(true, 1f)
        Math.abs(ecart) <= 25 -> Correction(false, 1f)
        else -> Correction(false, (1.0 - (ecart / 1500.0).coerceIn(-0.06, 0.06)).toFloat())
    }

    fun indicePhoto(t0: Long, maintenant: Long, intervalle: Long, n: Int): Int {
        if (n <= 0 || intervalle <= 0) return 0
        val k = Math.floorDiv(maintenant - t0, intervalle)
        return Math.floorMod(k, n.toLong()).toInt()
    }
}

/** Petit générateur déterministe (identique sur toutes les tablettes). */
class Hasard(var graine: Long) {
    fun suivant(): Long {
        var x = graine
        x = x xor (x shl 13); x = x xor (x ushr 7); x = x xor (x shl 17)
        if (x == 0L) x = 88172645463325252L
        graine = x
        return x
    }
    /** nombre dans [0, 1) */
    fun reel(): Double = ((suivant() ushr 11) % 1000000L) / 1000000.0
    fun entre(a: Double, b: Double) = a + (b - a) * reel()
}

/** Événement de l'écosystème : survient à un pas de simulation précis, partout en même temps. */
class EvenementEco(val pas: Long, val genre: String, val x: Double, val y: Double, val vx: Double, val vy: Double)

/**
 * Écosystème vivant, déterministe : mêmes graine, mêmes événements, même résultat sur toutes les tablettes.
 * Pas de calcul fixe de 1/60 s ; position en mm dans le repère du mur ; bornes = boîte du plan.
 */
class SimEco(val graine: Long, val bx0: Double, val by0: Double, val bx1: Double, val by1: Double, val nombre: Int = 14) {
    companion object {
        const val DT = 1.0 / 60.0
        const val PAS_PAR_S = 60
    }

    class Poisson(var x: Double, var y: Double, var cap: Double, var vitesse: Double, val taille: Double, val teinte: Int, var virage: Double, var bat: Double)
    class Onde(val x: Double, val y: Double, val pasDebut: Long)
    class Objet(var x: Double, var y: Double, var vx: Double, var vy: Double, var vie: Int)

    class Etat(
        var pas: Long, var poissons: ArrayList<Poisson>, var ondes: ArrayList<Onde>, var objets: ArrayList<Objet>, var hasard: Hasard
    ) {
        fun copie() = Etat(pas, ArrayList(poissons.map { Poisson(it.x, it.y, it.cap, it.vitesse, it.taille, it.teinte, it.virage, it.bat) }),
            ArrayList(ondes), ArrayList(objets.map { Objet(it.x, it.y, it.vx, it.vy, it.vie) }), Hasard(hasard.graine))
    }

    private val evenements = ArrayList<EvenementEco>()
    private val instantanes = ArrayList<Etat>()
    var etat: Etat = initial()
        private set

    init { instantanes.add(etat.copie()) }

    private fun initial(): Etat {
        val h = Hasard(graine * 2654435761L + 12345)
        repeat(5) { h.suivant() }
        val l = ArrayList<Poisson>()
        for (i in 0 until nombre) {
            val t = h.entre(22.0, 46.0)
            l.add(Poisson(h.entre(bx0, bx1), h.entre(by0, by1), h.entre(0.0, 6.28318), h.entre(25.0, 60.0), t, i, 0.0, h.entre(0.0, 6.0)))
        }
        return Etat(0, l, ArrayList(), ArrayList(), h)
    }

    /** Événement reçu : s'il concerne un pas déjà simulé, on repart d'un instantané ancien. Faux = trop vieux, ignoré. */
    fun ajouter(e: EvenementEco): Boolean {
        for (x in evenements) if (x.pas == e.pas && x.genre == e.genre && x.x == e.x && x.y == e.y) return true
        var i = evenements.size
        while (i > 0 && evenements[i - 1].pas > e.pas) i--
        evenements.add(i, e)
        if (e.pas > etat.pas) return true
        val cible = etat.pas
        var depart: Etat? = null
        for (s in instantanes) if (s.pas < e.pas) depart = s
        if (depart == null) { evenements.remove(e); return false }
        instantanes.removeAll { it.pas >= e.pas }
        etat = depart!!.copie()
        avancerJusque(cible)
        return true
    }

    fun avancerJusque(cible: Long) {
        if (cible - etat.pas > 60L * PAS_PAR_S * 60 * 6) { etat = initial(); instantanes.clear(); instantanes.add(etat.copie()) }
        while (etat.pas < cible) {
            pas()
            if (etat.pas % 600L == 0L) {
                instantanes.add(etat.copie())
                if (instantanes.size > 20) instantanes.removeAt(0)
            }
        }
    }

    private fun pas() {
        val s = etat
        s.pas++
        for (e in evenements) {
            if (e.pas < s.pas) continue
            if (e.pas > s.pas) break
            when (e.genre) {
                "toucher" -> {
                    s.ondes.add(Onde(e.x, e.y, s.pas))
                    for (p in s.poissons) {
                        val dx = p.x - e.x; val dy = p.y - e.y
                        val d = Math.sqrt(dx * dx + dy * dy)
                        if (d < 220.0) { p.cap = StrictMath.atan2(dy, dx); p.vitesse = 150.0 }
                    }
                }
                "lancer" -> {
                    s.objets.add(Objet(e.x, e.y, e.vx, e.vy, 60 * 14))
                    s.ondes.add(Onde(e.x, e.y, s.pas))
                }
            }
        }
        // objets lancés : ils glissent, ralentissent, rebondissent sur les bords du mur
        val it = s.objets.iterator()
        while (it.hasNext()) {
            val o = it.next()
            o.x += o.vx * DT; o.y += o.vy * DT
            o.vx *= 0.9925; o.vy *= 0.9925
            if (o.x < bx0) { o.x = bx0; o.vx = -o.vx * 0.8 }
            if (o.x > bx1) { o.x = bx1; o.vx = -o.vx * 0.8 }
            if (o.y < by0) { o.y = by0; o.vy = -o.vy * 0.8 }
            if (o.y > by1) { o.y = by1; o.vy = -o.vy * 0.8 }
            o.vie--
            if (o.vie <= 0) it.remove()
        }
        val oit = s.ondes.iterator()
        while (oit.hasNext()) if (s.pas - oit.next().pasDebut > 150) oit.remove()
        for (p in s.poissons) {
            // les poissons suivent doucement l'objet lancé le plus proche
            var cible = Double.NaN
            var meilleur = 400.0
            for (o in s.objets) {
                val d = Math.hypot(o.x - p.x, o.y - p.y)
                if (d < meilleur) { meilleur = d; cible = StrictMath.atan2(o.y - p.y, o.x - p.x) }
            }
            if (!cible.isNaN()) {
                var diff = cible - p.cap
                while (diff > Math.PI) diff -= 2 * Math.PI
                while (diff < -Math.PI) diff += 2 * Math.PI
                p.cap += diff * 0.06
            } else {
                if (s.hasard.reel() < 0.012) p.virage = s.hasard.entre(-0.9, 0.9)
                p.cap += p.virage * DT
                p.virage *= 0.995
            }
            val base = 25.0 + (p.teinte % 5) * 8.0
            p.vitesse += (base - p.vitesse) * 0.02
            p.x += StrictMath.cos(p.cap) * p.vitesse * DT
            p.y += StrictMath.sin(p.cap) * p.vitesse * DT
            // bords : demi-tour en douceur
            val marge = 30.0
            if (p.x < bx0 + marge) { p.cap = StrictMath.atan2(StrictMath.sin(p.cap), Math.abs(StrictMath.cos(p.cap))) }
            if (p.x > bx1 - marge) { p.cap = StrictMath.atan2(StrictMath.sin(p.cap), -Math.abs(StrictMath.cos(p.cap))) }
            if (p.y < by0 + marge) { p.cap = StrictMath.atan2(Math.abs(StrictMath.sin(p.cap)), StrictMath.cos(p.cap)) }
            if (p.y > by1 - marge) { p.cap = StrictMath.atan2(-Math.abs(StrictMath.sin(p.cap)), StrictMath.cos(p.cap)) }
            p.x = p.x.coerceIn(bx0, bx1); p.y = p.y.coerceIn(by0, by1)
            p.bat += 0.2 + p.vitesse * 0.004
        }
    }

    /** Résumé de l'état pour comparer deux simulations (essais). */
    fun empreinte(): Long {
        var h = etat.pas
        for (p in etat.poissons) { h = h * 31 + java.lang.Double.doubleToLongBits(p.x); h = h * 31 + java.lang.Double.doubleToLongBits(p.y) }
        for (o in etat.objets) { h = h * 31 + java.lang.Double.doubleToLongBits(o.x) }
        return h
    }
}

/** Spectre simulé (quand la tablette ne peut pas analyser le son) : bandes qui dansent, calculées d'après l'heure commune. */
object SpectreSimule {
    fun bandes(t: Long, n: Int): FloatArray = FloatArray(n) { i ->
        val a = Math.sin(t / 310.0 + i * 0.7) * 0.5 + 0.5
        val b = Math.sin(t / 170.0 - i * 1.3) * 0.5 + 0.5
        (0.15 + 0.85 * a * (0.4 + 0.6 * b) * (1.0 - i * 0.5 / n)).toFloat()
    }
}

// ======================================================================================================
// Bureau virtuel du mur : un seul « bureau » de la taille du mur, des fenêtres, tenu par le chef et dessiné par chaque tablette
// ======================================================================================================

class Entree(val nom: String, val dossier: Boolean, val chemin: String, val lien: String)

fun Bureau.parType2(type: String, url: String): Fenetre? = fenetres.firstOrNull { it.type == type && it.url == url }

class Fenetre(var id: Int, var type: String, var x: Double, var y: Double, var w: Double, var h: Double, var z: Int) {
    var titre = ""
    var url = ""
    var urls: List<String> = emptyList()
    var pos0 = 0L
    var t0 = 0L
    var lecture = true
    var iv = 10000L
    var remplir = false
    var sonTous = false
    var rubrique = ""
    var chemin = ""
    var page = 0
    var entrees: List<Entree> = emptyList()
    var attente = false
    var info = ""
    /** Fenêtre d'appli : tablette qui fait tourner l'appli, paquet, taille de l'image reçue. « applis » : tablette dont on liste les applis. */
    var hote = ""
    var pkg = ""
    var vw = 0
    var vh = 0

    val redimensionnable: Boolean get() = type != "horloge"
    /** Zone sous la barre de titre. */
    fun corps(): DoubleArray = doubleArrayOf(x, y + MurBureau.BARRE, x + w, y + h)

    fun geometrieJson(): org.json.JSONArray = org.json.JSONArray().put(id).put(x).put(y).put(w).put(h).put(z)

    fun versJson(): JSONObject {
        val o = JSONObject().put("id", id).put("ty", type).put("x", x).put("y", y).put("w", w).put("h", h).put("z", z)
            .put("ti", titre).put("u", url).put("p0", pos0).put("t0", t0).put("l", lecture).put("iv", iv).put("r", remplir).put("st", sonTous)
            .put("ru", rubrique).put("ch", chemin).put("pg", page).put("at", attente).put("in", info)
            .put("ho", hote).put("pk", pkg).put("vw", vw).put("vh", vh)
        val a = JSONArray(); for (u in urls) a.put(u); o.put("us", a)
        val e = JSONArray()
        for (n in entrees.take(300)) e.put(JSONObject().put("n", n.nom).put("d", n.dossier).put("c", n.chemin).put("l", n.lien))
        o.put("en", e)
        return o
    }

    companion object {
        fun depuisJson(o: JSONObject): Fenetre {
            val f = Fenetre(o.optInt("id"), o.optString("ty"), o.optDouble("x"), o.optDouble("y"), o.optDouble("w"), o.optDouble("h"), o.optInt("z"))
            f.titre = o.optString("ti"); f.url = o.optString("u"); f.pos0 = o.optLong("p0"); f.t0 = o.optLong("t0"); f.lecture = o.optBoolean("l", true)
            f.iv = o.optLong("iv", 10000L); f.remplir = o.optBoolean("r"); f.sonTous = o.optBoolean("st"); f.rubrique = o.optString("ru")
            f.chemin = o.optString("ch"); f.page = o.optInt("pg"); f.attente = o.optBoolean("at"); f.info = o.optString("in")
            f.hote = o.optString("ho"); f.pkg = o.optString("pk"); f.vw = o.optInt("vw"); f.vh = o.optInt("vh")
            val a = o.optJSONArray("us")
            f.urls = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }
            val e = o.optJSONArray("en")
            f.entrees = if (e == null) emptyList() else (0 until e.length()).map { val j = e.getJSONObject(it); Entree(j.optString("n"), j.optBoolean("d"), j.optString("c"), j.optString("l")) }
            return f
        }
    }
}

class Bureau {
    val fenetres = ArrayList<Fenetre>()
    var fond = true          // écosystème vivant en fond de bureau
    var graine = 7L
    var t0 = 0L
    var suivant = 1

    fun parId(id: Int): Fenetre? = fenetres.firstOrNull { it.id == id }
    fun parType(t: String): Fenetre? = fenetres.firstOrNull { it.type == t }
    fun zMax(): Int = fenetres.maxOfOrNull { it.z } ?: 0
    fun surLeDessus(f: Fenetre) { f.z = zMax() + 1 }

    /** La fenêtre la plus haute sous ce point et la zone touchée : titre, fermer, plein, aide, redim, corps. */
    fun toucher(px: Double, py: Double): Pair<Fenetre, String>? {
        for (f in fenetres.sortedByDescending { it.z }) {
            if (px < f.x || px > f.x + f.w || py < f.y || py > f.y + f.h) continue
            return Pair(f, MurBureau.zone(f, px, py))
        }
        return null
    }

    fun versJson(): JSONObject {
        val a = JSONArray(); for (f in fenetres) a.put(f.versJson())
        return JSONObject().put("fond", fond).put("graine", graine).put("t0", t0).put("sv", suivant).put("fen", a)
    }

    companion object {
        fun depuisJson(o: JSONObject): Bureau {
            val b = Bureau()
            b.fond = o.optBoolean("fond", true); b.graine = o.optLong("graine", 7L); b.t0 = o.optLong("t0"); b.suivant = o.optInt("sv", 1)
            val a = o.optJSONArray("fen")
            if (a != null) for (i in 0 until a.length()) try { b.fenetres.add(Fenetre.depuisJson(a.getJSONObject(i))) } catch (e: Exception) { }
            return b
        }
    }
}

object MurBureau {
    const val BARRE = 11.0
    const val POIGNEE = 14.0
    const val RANGEE = 12.0
    const val ENTETE = 12.0
    val TUILES = listOf("Vidéos", "Photos", "Musique", "Écosystème", "Horloge", "Ma Maison complète", "Séparer", "Identifier", "Aide", "Applis")

    fun zone(f: Fenetre, px: Double, py: Double): String {
        if (py < f.y + BARRE) {
            val d = f.x + f.w - px
            return when {
                d < BARRE -> "fermer"
                d < 2 * BARRE && f.redimensionnable -> "plein"
                d < 3 * BARRE && f.type == "accueil" -> "aide"
                else -> "titre"
            }
        }
        if (f.redimensionnable && px > f.x + f.w - POIGNEE && py > f.y + f.h - POIGNEE) return "redim"
        return "corps"
    }

    /** Rectangle de la tuile n de la fenêtre d'accueil (3 colonnes, 3 rangées). */
    fun rectTuile(f: Fenetre, n: Int): DoubleArray {
        val c = f.corps(); val marge = 6.0
        val rangs = (TUILES.size + 2) / 3
        val tw = (c[2] - c[0] - marge * 4) / 3; val th = (c[3] - c[1] - marge * (rangs + 1)) / rangs
        val col = n % 3; val ran = n / 3
        val x = c[0] + marge + col * (tw + marge); val y = c[1] + marge + ran * (th + marge)
        return doubleArrayOf(x, y, x + tw, y + th)
    }

    fun tuile(f: Fenetre, px: Double, py: Double): Int {
        for (i in TUILES.indices) { val r = rectTuile(f, i); if (px >= r[0] && px <= r[2] && py >= r[1] && py <= r[3]) return i }
        return -1
    }

    fun lignesParPage(f: Fenetre): Int = Math.max(1, Math.floor((f.h - BARRE - ENTETE - RANGEE) / RANGEE).toInt())

    /** Ce que désigne un toucher dans une fenêtre « navigateur » : retour, prec, suiv, ligne:N (indice dans la liste). */
    fun cibleNav(f: Fenetre, px: Double, py: Double): String? {
        val c = f.corps()
        if (py < c[1] + ENTETE) return if (px < c[0] + 46) "retour" else null
        if (py > c[3] - RANGEE) return if (px < (c[0] + c[2]) / 2) "prec" else "suiv"
        val k = Math.floor((py - c[1] - ENTETE) / RANGEE).toInt()
        val idx = f.page * lignesParPage(f) + k
        return if (k >= 0 && k < lignesParPage(f) && idx < f.entrees.size) "ligne:$idx" else null
    }

    /** Taille et place de départ d'une fenêtre selon son type, dans la boîte du mur. */
    fun gabarit(type: String, b: DoubleArray): DoubleArray {
        val bw = b[2] - b[0]; val bh = b[3] - b[1]
        return when (type) {
            "accueil" -> doubleArrayOf(b[0] + bw * 0.04, b[1] + bh * 0.08, Math.max(150.0, bw * 0.42), Math.max(100.0, bh * 0.62))
            "nav", "applis" -> doubleArrayOf(b[0] + bw * 0.08, b[1] + bh * 0.06, Math.max(150.0, bw * 0.5), Math.max(110.0, bh * 0.86))
            "video", "photos", "flux" -> doubleArrayOf(b[0], b[1], bw, bh)
            "musique" -> doubleArrayOf(b[0], b[1] + bh * 0.5, bw, bh * 0.5)
            "horloge" -> doubleArrayOf(b[0] + bw - Math.max(90.0, bw * 0.2) - 6, b[1] + 6, Math.max(90.0, bw * 0.2), 50.0)
            else -> doubleArrayOf(b[0] + bw * 0.25, b[1] + bh * 0.15, Math.max(140.0, bw * 0.5), Math.max(90.0, bh * 0.6))
        }
    }

    fun limiter(f: Fenetre, b: DoubleArray) {
        f.w = Math.max(60.0, f.w); f.h = Math.max(45.0, f.h)
        f.x = f.x.coerceIn(b[0] - f.w + 3 * BARRE, b[2] - 3 * BARRE)
        f.y = f.y.coerceIn(b[1], b[3] - BARRE)
    }
}

/**
 * Zoom partagé du mur (tenu par le chef) : échelle s de 1 (taille réelle) jusqu'à smin (tout le mur tient sur la plus petite tablette).
 * Un point p du mur s'affiche en q = c + (p - b) × s, où b est le centre du mur et c glisse du centre du mur (s = 1) vers le centre
 * (ax, ay) de la tablette pincée (s = smin) : à s = 1 rien ne bouge, à smin tout le mur est sur cette tablette. Dehors : noir.
 */
object VueMur {
    fun smin(plan: List<EcranMur>): Double {
        val b = MurGeo.boite(plan)
        val bw = Math.max(1.0, b[2] - b[0]); val bh = Math.max(1.0, b[3] - b[1])
        var m = 1.0
        for (e in plan) {
            if (e.detache || !e.connecte) continue
            val a = e.actif()
            m = Math.min(m, 0.96 * Math.min((a[2] - a[0]) / bw, (a[3] - a[1]) / bh))
        }
        // même un mur d'une seule tablette peut se rétrécir (au moins de moitié) : le pincement doit toujours se voir
        return Math.min(m, 0.5).coerceIn(0.03, 1.0)
    }

    /** Centre d'affichage c (mm) pour l'échelle s, l'ancre (ax, ay) et la boîte b du mur. */
    fun centre(b: DoubleArray, s: Double, smin: Double, ax: Double, ay: Double): DoubleArray {
        val t = if (smin >= 1.0) 0.0 else ((1.0 - s) / (1.0 - smin)).coerceIn(0.0, 1.0)
        val bx = (b[0] + b[2]) / 2; val by = (b[1] + b[3]) / 2
        return doubleArrayOf(bx + (ax - bx) * t, by + (ay - by) * t)
    }

    fun versPhysique(b: DoubleArray, s: Double, c: DoubleArray, x: Double, y: Double): DoubleArray =
        doubleArrayOf(c[0] + (x - (b[0] + b[2]) / 2) * s, c[1] + (y - (b[1] + b[3]) / 2) * s)

    fun versMur(b: DoubleArray, s: Double, c: DoubleArray, qx: Double, qy: Double): DoubleArray =
        doubleArrayOf((b[0] + b[2]) / 2 + (qx - c[0]) / s, (b[1] + b[3]) / 2 + (qy - c[1]) / s)

    /** Presque à l'échelle 1 : on revient exactement à 1 (le mur est alors identique partout). */
    fun aimanter(s: Double): Double = if (s >= 0.93) 1.0 else s

    fun dansLeMur(b: DoubleArray, x: Double, y: Double) = x >= b[0] && x <= b[2] && y >= b[1] && y <= b[3]
}
