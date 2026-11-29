package fr.hadesdray.entiti

import java.io.DataInputStream
import java.io.DataOutputStream

/*
 * Fenêtre d'appli du mur : calculs purs (sans Android) — format du flux vidéo, taille de capture, correspondance
 * fenêtre <-> image de l'appli, gestes rejoués, double tapotement, glisser lancé.
 */

/** Un paquet du flux H.264 envoyé par la tablette qui fait tourner l'appli. */
class PaquetVideo(val type: Int, val pts: Long, val donnees: ByteArray)

object FluxAppli {
    const val MAGIE = 0x454E5456          // « ENTV »
    const val CONFIG = 0                  // paramètres du codec (SPS/PPS)
    const val CLE = 1                     // image complète
    const val DELTA = 2                   // image différentielle
    const val DIM = 4                     // nouvelle taille d'image : largeur puis hauteur (2 entiers)
    const val BATTEMENT = 5               // « je suis là », sans contenu
    const val MAX = 4 * 1024 * 1024

    fun ecrireEntete(o: DataOutputStream) { o.writeInt(MAGIE); o.flush() }

    fun lireEntete(i: DataInputStream): Boolean = i.readInt() == MAGIE

    fun ecrirePaquet(o: DataOutputStream, p: PaquetVideo) {
        o.writeByte(p.type); o.writeLong(p.pts); o.writeInt(p.donnees.size); o.write(p.donnees); o.flush()
    }

    /** Lit un paquet ; renvoie null si le contenu est incohérent (la liaison doit alors être refaite). Fin du flux : EOFException. */
    fun lirePaquet(i: DataInputStream): PaquetVideo? {
        val t = i.readUnsignedByte()
        val pts = i.readLong()
        val n = i.readInt()
        if (t != CONFIG && t != CLE && t != DELTA && t != DIM && t != BATTEMENT) return null
        if (n < 0 || n > MAX) return null
        val b = ByteArray(n)
        i.readFully(b)
        return PaquetVideo(t, pts, b)
    }

    fun paquetDim(w: Int, h: Int): PaquetVideo {
        val b = java.nio.ByteBuffer.allocate(8); b.putInt(w); b.putInt(h)
        return PaquetVideo(DIM, 0L, b.array())
    }

    fun lireDim(p: PaquetVideo): IntArray? {
        if (p.type != DIM || p.donnees.size != 8) return null
        val b = java.nio.ByteBuffer.wrap(p.donnees)
        val w = b.getInt(); val h = b.getInt()
        return if (w in 16..4096 && h in 16..4096) intArrayOf(w, h) else null
    }
}

object CaptureCalc {
    private fun aligner(v: Double, borne: Int): Int {
        var r = (Math.round(v / 16.0) * 16).toInt()
        if (r > borne) r -= 16
        return Math.max(16, r)
    }

    /** Taille du flux : 720p au plus (1280 × 720), côtés multiples de 16, orientation de l'écran gardée. */
    fun taille(wPx: Int, hPx: Int, plafond: Int = 720): IntArray {
        val long = Math.max(wPx, hPx).toDouble(); val court = Math.max(1, Math.min(wPx, hPx)).toDouble()
        val maxLong = plafond * 16 / 9
        val k = Math.min(1.0, Math.min(maxLong / long, plafond / court))
        val l = aligner(long * k, maxLong); val c = aligner(court * k, plafond)
        return if (wPx >= hPx) intArrayOf(l, c) else intArrayOf(c, l)
    }

    /** Débit en bits par seconde : proportionnel à la surface, réduit quand le réseau ou la tablette peinent (niveau 0 à 3). */
    fun debit(w: Int, h: Int, niveau: Int): Int {
        val base = w.toDouble() * h * 30 * 0.075
        val k = when (niveau) { 0 -> 1.0; 1 -> 0.7; 2 -> 0.5; else -> 0.35 }
        return (base * k).toInt().coerceIn(450_000, 4_000_000)
    }
}

/** Point d'un geste : position dans l'image de l'appli (0 à 1) et temps écoulé depuis l'appui (ms). */
class PointGeste(val u: Double, val v: Double, val t: Long)

object GesteAppli {
    const val SEUIL_BOUGE = 0.012
    const val DUREE_MAX = 5000L

    /** Geste à rejouer : « tap » (un point), « appui » (un point, long), « glisse » (plusieurs points). */
    class Geste(val genre: String, val points: List<PointGeste>, val duree: Long)

    fun resumer(brut: List<PointGeste>, maxPoints: Int = 24): Geste? {
        if (brut.isEmpty()) return null
        val p0 = brut.first()
        var bouge = false
        for (p in brut) if (Math.abs(p.u - p0.u) > SEUIL_BOUGE || Math.abs(p.v - p0.v) > SEUIL_BOUGE) { bouge = true; break }
        val duree = (brut.last().t - p0.t).coerceIn(1L, DUREE_MAX)
        if (!bouge) {
            return if (duree >= 450) Geste("appui", listOf(PointGeste(p0.u, p0.v, 0L)), Math.min(duree, 3000L))
            else Geste("tap", listOf(PointGeste(p0.u, p0.v, 0L)), 50L)
        }
        // échantillonnage régulier, premier et dernier points toujours gardés
        val n = Math.min(maxPoints, brut.size)
        val l = ArrayList<PointGeste>()
        for (k in 0 until n) {
            val i = if (n == 1) 0 else Math.round(k * (brut.size - 1).toDouble() / (n - 1)).toInt()
            val p = brut[i]
            var t = (p.t - p0.t).coerceIn(0L, duree)
            if (l.isNotEmpty() && t <= l.last().t) t = l.last().t + 1
            l.add(PointGeste(p.u.coerceIn(0.0, 1.0), p.v.coerceIn(0.0, 1.0), t))
        }
        val d = Math.max(duree, l.last().t).coerceAtLeast(60L)
        return Geste("glisse", l, d)
    }
}

/** Double tapotement : deux appuis brefs dans la même fenêtre, tout près l'un de l'autre, en moins de `delai` ms. */
class DetecteurDoubleTap(private val delai: Long = 350L, private val rayon: Double = 15.0) {
    private var fen = -1
    private var x = 0.0
    private var y = 0.0
    private var t = 0L

    /** Renvoie vrai si c'est le deuxième tapotement ; sinon se souvient de celui-ci. */
    fun tapote(f: Int, px: Double, py: Double, maintenant: Long): Boolean {
        val double = fen == f && maintenant - t in 0..delai && Math.hypot(px - x, py - y) <= rayon
        if (double) { fen = -1; return true }
        fen = f; x = px; y = py; t = maintenant
        return false
    }

    fun oublier() { fen = -1 }
}

/** Glisser lancé : la fenêtre continue sur sa lancée et ralentit (frottement). Vitesses en mm/s. */
class Inertie(var vx: Double, var vy: Double) {
    val fini: Boolean get() = Math.hypot(vx, vy) < 20.0

    /** Avance de dt secondes ; renvoie le déplacement (dx, dy) en mm. */
    fun pas(dt: Double): DoubleArray {
        val dx = vx * dt; val dy = vy * dt
        val f = Math.exp(-3.0 * dt)
        vx *= f; vy *= f
        return doubleArrayOf(dx, dy)
    }
}

object MurAppli {
    const val PART = 0.8

    fun aspect(f: Fenetre): Double = if (f.vw > 0 && f.vh > 0) f.vw.toDouble() / f.vh else 1.6

    /** Rectangle de l'image de l'appli (mm, repère du mur) : tout le corps de la fenêtre, bandes noires comprises si besoin. */
    fun contenu(f: Fenetre): DoubleArray = MurGeo.contenu(f.corps(), aspect(f), false)

    /** Point du mur -> position dans l'image de l'appli (0 à 1) ; null si le point est hors de l'image. */
    fun versImage(f: Fenetre, x: Double, y: Double): DoubleArray? {
        val c = contenu(f)
        if (x < c[0] || x > c[2] || y < c[1] || y > c[3]) return null
        return doubleArrayOf((x - c[0]) / (c[2] - c[0]), (y - c[1]) / (c[3] - c[1]))
    }

    /** Comme versImage mais ramené dans l'image : un geste qui dépasse reste un geste. */
    fun versImageBorne(f: Fenetre, x: Double, y: Double): DoubleArray {
        val c = contenu(f)
        return doubleArrayOf(((x - c[0]) / (c[2] - c[0])).coerceIn(0.0, 1.0), ((y - c[1]) / (c[3] - c[1])).coerceIn(0.0, 1.0))
    }

    /** Taille et place d'une nouvelle fenêtre d'appli : image entière, centrée, aux quatre cinquièmes du mur au plus. */
    fun gabarit(box: DoubleArray, aspect: Double): DoubleArray {
        val bw = box[2] - box[0]; val bh = box[3] - box[1]
        val a = if (aspect > 0.2) aspect else 1.6
        val dispoW = bw * PART; val dispoH = Math.max(20.0, bh * PART - MurBureau.BARRE)
        var cw = Math.min(dispoW, dispoH * a)
        var ch = cw / a
        if (cw < 60.0) { cw = 60.0; ch = cw / a }
        val w = cw; val h = ch + MurBureau.BARRE
        return doubleArrayOf(box[0] + (bw - w) / 2, box[1] + (bh - h) / 2, w, h)
    }

    /** La tablette sur laquelle la fenêtre tient entièrement (barre comprise), ou null. */
    fun tabletteEntiere(f: Fenetre, plan: List<EcranMur>): String? {
        val tol = 1.0
        for (e in plan) {
            if (e.detache || !e.connecte) continue
            val a = e.actif()
            if (f.x >= a[0] - tol && f.y >= a[1] - tol && f.x + f.w <= a[2] + tol && f.y + f.h <= a[3] + tol) return e.id
        }
        return null
    }
}
