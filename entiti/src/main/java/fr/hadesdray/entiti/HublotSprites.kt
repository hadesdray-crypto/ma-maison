package fr.hadesdray.entiti

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.util.Random

/** Les images du mode Hublot, toutes dessinées en code (aucune image à télécharger sauf le panorama ESO). */
object HublotSprites {
    private fun bmp(w: Int, h: Int): Pair<Bitmap, Canvas> { val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); return Pair(b, Canvas(b)) }
    private fun p(c: Int = Color.WHITE, style: Paint.Style = Paint.Style.FILL) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c; this.style = style }

    val COULEURS_POISSON = intArrayOf(Color.rgb(255, 140, 40), Color.rgb(70, 160, 240), Color.rgb(250, 215, 60), Color.rgb(230, 70, 90), Color.rgb(120, 210, 150))

    /** Poisson tourné vers la droite, 128 x 64. */
    fun poisson(couleur: Int): Bitmap {
        val (b, c) = bmp(128, 64)
        val corps = RectF(18f, 12f, 112f, 52f)
        val sombre = Color.rgb((Color.red(couleur) * 0.6).toInt(), (Color.green(couleur) * 0.6).toInt(), (Color.blue(couleur) * 0.6).toInt())
        // queue
        val q = Path(); q.moveTo(26f, 32f); q.lineTo(2f, 8f); q.lineTo(8f, 32f); q.lineTo(2f, 56f); q.close()
        c.drawPath(q, p(sombre))
        // nageoire du dessus
        val n = Path(); n.moveTo(50f, 16f); n.lineTo(66f, 2f); n.lineTo(82f, 16f); n.close()
        c.drawPath(n, p(sombre))
        val pc = p(); pc.shader = LinearGradient(0f, 12f, 0f, 52f, intArrayOf(Color.WHITE, couleur, sombre), floatArrayOf(0f, 0.25f, 1f), Shader.TileMode.CLAMP)
        pc.shader = LinearGradient(0f, 12f, 0f, 52f, couleur, sombre, Shader.TileMode.CLAMP)
        c.drawOval(corps, pc)
        // ventre clair, raie, œil
        c.drawOval(RectF(30f, 34f, 100f, 50f), p(Color.argb(90, 255, 255, 255)))
        c.drawArc(RectF(34f, 14f, 60f, 50f), 100f, 160f, false, p(Color.argb(120, 0, 0, 0), Paint.Style.STROKE).apply { strokeWidth = 3f })
        c.drawCircle(98f, 28f, 6f, p(Color.WHITE)); c.drawCircle(99.5f, 28f, 3f, p(Color.BLACK))
        return b
    }

    fun bulle(): Bitmap {
        val (b, c) = bmp(48, 48)
        c.drawCircle(24f, 24f, 20f, p(Color.argb(40, 200, 240, 255)))
        c.drawCircle(24f, 24f, 20f, p(Color.argb(200, 220, 245, 255), Paint.Style.STROKE).apply { strokeWidth = 2.5f })
        c.drawCircle(17f, 16f, 5f, p(Color.argb(220, 255, 255, 255)))
        return b
    }

    /** Brin d'algue, 64 x 256, pivot en bas. */
    fun algue(): Bitmap {
        val (b, c) = bmp(64, 256)
        val pa = p(); pa.shader = LinearGradient(0f, 256f, 0f, 0f, Color.rgb(20, 110, 60), Color.rgb(110, 210, 100), Shader.TileMode.CLAMP)
        val path = Path(); path.moveTo(26f, 256f)
        var x = 32f
        for (i in 0..8) { val y = 256f - i * 28f; x = 32f + (if (i % 2 == 0) -14f else 14f) * (i / 8f + 0.3f); path.lineTo(x - 6f * (1f - i / 9f) - 2f, y) }
        for (i in 8 downTo 0) { val y = 256f - i * 28f; x = 32f + (if (i % 2 == 0) -14f else 14f) * (i / 8f + 0.3f); path.lineTo(x + 6f * (1f - i / 9f) + 2f, y) }
        path.lineTo(38f, 256f); path.close()
        c.drawPath(path, pa)
        return b
    }

    /** Rayon de lumière, 64 x 512 : doux sur les côtés, qui s'éteint vers le bas. */
    fun rayon(): Bitmap {
        val (b, c) = bmp(64, 512)
        val pr = p(); pr.shader = LinearGradient(0f, 0f, 0f, 512f, Color.argb(150, 255, 255, 230), Color.argb(0, 255, 255, 230), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, 64f, 512f, pr)
        val pm = Paint(); pm.shader = LinearGradient(0f, 0f, 64f, 0f, intArrayOf(Color.TRANSPARENT, Color.WHITE, Color.TRANSPARENT), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        pm.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        c.drawRect(0f, 0f, 64f, 512f, pm)
        return b
    }

    fun point(): Bitmap {
        val (b, c) = bmp(32, 32)
        val pr = p(); pr.shader = RadialGradient(16f, 16f, 16f, intArrayOf(Color.WHITE, Color.argb(120, 200, 220, 255), Color.TRANSPARENT), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(16f, 16f, 16f, pr)
        return b
    }

    /** Ciel dessiné (repli tant que le panorama ESO n'est pas là) : bande de Voie lactée en diagonale, nébuleuses colorées, poussière d'étoiles. 1024 x 512. */
    fun cielEspace(): Bitmap {
        val (b, c) = bmp(1024, 512)
        c.drawRect(0f, 0f, 1024f, 512f, p().apply { shader = LinearGradient(0f, 0f, 0f, 512f, Color.rgb(24, 30, 80), Color.rgb(42, 30, 86), Shader.TileMode.CLAMP) })
        val r = Random(5)
        val teintes = arrayOf(intArrayOf(90, 130, 255), intArrayOf(170, 100, 245), intArrayOf(255, 120, 180), intArrayOf(255, 205, 150), intArrayOf(110, 210, 255))
        for (i in 0 until 340) {
            val u = r.nextFloat()
            val x = u * 1024f; val y = 420f - u * 330f + (r.nextGaussian() * 42).toFloat()
            val rayon = 30f + r.nextFloat() * 90f
            val t = teintes[r.nextInt(teintes.size)]
            val pr = p(); pr.shader = RadialGradient(x, y, rayon, Color.argb(70 + r.nextInt(60), t[0], t[1], t[2]), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(x, y, rayon, pr)
        }
        // cœur lumineux de la bande
        for (i in 0 until 40) {
            val u = 0.15f + r.nextFloat() * 0.7f
            val x = u * 1024f; val y = 420f - u * 330f + (r.nextGaussian() * 15).toFloat()
            val pr = p(); pr.shader = RadialGradient(x, y, 70f, Color.argb(90, 255, 240, 220), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(x, y, 70f, pr)
        }
        for (i in 0 until 1400) {
            val x = r.nextFloat() * 1024f; val y = r.nextFloat() * 512f
            val a = 120 + r.nextInt(135); val g = 0.8f + r.nextFloat() * 1.8f
            c.drawCircle(x, y, g, p(Color.argb(a, 235 + r.nextInt(20), 235 + r.nextInt(20), 255)))
        }
        return b
    }

    /** Nébuleuse : plusieurs lobes colorés très doux, à poser en mélange additif. 256 x 256. */
    fun nebuleuse(): Bitmap {
        val (b, c) = bmp(256, 256)
        val r = Random(9)
        for (i in 0 until 7) {
            val x = 70f + r.nextFloat() * 116f; val y = 70f + r.nextFloat() * 116f; val rayon = 55f + r.nextFloat() * 50f
            val col = if (i % 2 == 0) intArrayOf(120, 110, 255) else intArrayOf(255, 110, 190)
            val pr = p(); pr.shader = RadialGradient(x, y, rayon, Color.argb(150, col[0], col[1], col[2]), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(x, y, rayon, pr)
        }
        return b
    }

    fun nuage(): Bitmap {
        val (b, c) = bmp(256, 96)
        val pr = p(Color.argb(235, 255, 255, 255))
        c.drawOval(RectF(10f, 40f, 130f, 90f), pr); c.drawOval(RectF(70f, 14f, 190f, 80f), pr); c.drawOval(RectF(130f, 38f, 250f, 90f), pr); c.drawOval(RectF(50f, 44f, 210f, 92f), pr)
        return b
    }

    fun soleil(): Bitmap {
        val (b, c) = bmp(256, 256)
        val pr = p(); pr.shader = RadialGradient(128f, 128f, 128f, intArrayOf(Color.WHITE, Color.argb(255, 255, 240, 170), Color.argb(80, 255, 220, 120), Color.TRANSPARENT), floatArrayOf(0f, 0.2f, 0.5f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(128f, 128f, 128f, pr)
        return b
    }

    fun vague(): Bitmap {
        val (b, c) = bmp(256, 32)
        val pr = p(Color.argb(200, 255, 255, 255), Paint.Style.STROKE).apply { strokeWidth = 4f }
        val path = Path(); path.moveTo(0f, 16f)
        for (i in 1..16) path.quadTo(i * 16f - 8f, if (i % 2 == 0) 6f else 26f, i * 16f, 16f)
        c.drawPath(path, pr)
        return b
    }

    fun blanc(): Bitmap { val (b, c) = bmp(4, 4); c.drawColor(Color.WHITE); return b }

    /** Texture d'herbe vue de dessus (256 x 256, se répète sans couture visible). */
    fun herbe(): Bitmap {
        val (b, c) = bmp(256, 256)
        c.drawColor(Color.rgb(70, 140, 52))
        val r = Random(5)
        val pr = p()
        for (i in 0 until 700) {
            val x = r.nextFloat() * 256f; val y = r.nextFloat() * 256f
            val v = 0.75f + r.nextFloat() * 0.5f
            pr.color = Color.rgb((55 * v).toInt().coerceAtMost(255), (140 * v).toInt().coerceAtMost(255), (45 * v).toInt().coerceAtMost(255))
            val l = 8f + r.nextFloat() * 10f; val a = r.nextFloat() * 6.28f
            pr.strokeWidth = 2f; pr.style = Paint.Style.STROKE
            for (dx in intArrayOf(-256, 0, 256)) for (dy in intArrayOf(-256, 0, 256)) c.drawLine(x + dx, y + dy, x + dx + Math.cos(a.toDouble()).toFloat() * l, y + dy + Math.sin(a.toDouble()).toFloat() * l, pr)
        }
        return b
    }

    fun fleur(couleur: Int): Bitmap {
        val (b, c) = bmp(48, 48)
        for (i in 0 until 6) { val a = i * 1.047f; c.drawCircle(24f + Math.cos(a.toDouble()).toFloat() * 11f, 24f + Math.sin(a.toDouble()).toFloat() * 11f, 8f, p(couleur)) }
        c.drawCircle(24f, 24f, 7f, p(Color.rgb(250, 220, 60)))
        return b
    }

    /** Petites bêtes vues de dessus, tournées vers la droite : 0 coccinelle, 1 fourmi, 2 papillon, 3 escargot, 4 abeille. */
    fun bete(k: Int): Bitmap {
        val (b, c) = bmp(64, 64)
        when (k) {
            0 -> { c.drawOval(RectF(14f, 14f, 52f, 50f), p(Color.rgb(210, 35, 35))); c.drawCircle(54f, 32f, 8f, p(Color.BLACK)); c.drawLine(32f, 14f, 32f, 50f, p(Color.BLACK, Paint.Style.STROKE).apply { strokeWidth = 2f })
                for (pt in listOf(floatArrayOf(24f, 24f), floatArrayOf(24f, 40f), floatArrayOf(40f, 22f), floatArrayOf(40f, 42f))) c.drawCircle(pt[0], pt[1], 4f, p(Color.BLACK)) }
            1 -> { val n = p(Color.rgb(40, 28, 20)); c.drawCircle(14f, 32f, 9f, n); c.drawCircle(32f, 32f, 6f, n); c.drawCircle(48f, 32f, 8f, n)
                val l = p(Color.rgb(40, 28, 20), Paint.Style.STROKE).apply { strokeWidth = 2f }; for (x in intArrayOf(26, 32, 38)) { c.drawLine(x.toFloat(), 32f, x - 6f, 12f, l); c.drawLine(x.toFloat(), 32f, x - 6f, 52f, l) }
                c.drawLine(52f, 28f, 62f, 20f, l); c.drawLine(52f, 36f, 62f, 44f, l) }
            2 -> { c.drawOval(RectF(8f, 6f, 38f, 34f), p(Color.rgb(250, 140, 200))); c.drawOval(RectF(8f, 30f, 38f, 58f), p(Color.rgb(250, 140, 200))); c.drawOval(RectF(26f, 12f, 52f, 34f), p(Color.rgb(255, 190, 90))); c.drawOval(RectF(26f, 30f, 52f, 52f), p(Color.rgb(255, 190, 90)))
                c.drawOval(RectF(20f, 28f, 60f, 36f), p(Color.rgb(60, 40, 30))) }
            3 -> { c.drawOval(RectF(4f, 34f, 46f, 52f), p(Color.rgb(180, 170, 130))); c.drawCircle(30f, 28f, 17f, p(Color.rgb(140, 90, 50))); c.drawCircle(30f, 28f, 10f, p(Color.rgb(170, 115, 70))); c.drawCircle(30f, 28f, 4f, p(Color.rgb(120, 75, 40)))
                c.drawLine(46f, 40f, 58f, 30f, p(Color.rgb(180, 170, 130), Paint.Style.STROKE).apply { strokeWidth = 3f }) }
            else -> { c.drawOval(RectF(12f, 16f, 50f, 48f), p(Color.rgb(250, 200, 30))); for (x in intArrayOf(22, 32, 42)) c.drawRect(x.toFloat(), 17f, x + 5f, 47f, p(Color.rgb(40, 30, 20)))
                c.drawCircle(52f, 32f, 7f, p(Color.rgb(40, 30, 20))); c.drawOval(RectF(18f, 2f, 38f, 20f), p(Color.argb(150, 220, 240, 255))); c.drawOval(RectF(18f, 44f, 38f, 62f), p(Color.argb(150, 220, 240, 255))) }
        }
        return b
    }

    fun flotteur(): Bitmap {
        val (b, c) = bmp(48, 64)
        c.drawOval(RectF(6f, 30f, 42f, 62f), p(Color.WHITE)); c.drawArc(RectF(6f, 30f, 42f, 62f), 180f, 180f, true, p(Color.rgb(220, 40, 40)))
        c.drawRect(21f, 2f, 27f, 34f, p(Color.rgb(240, 240, 240)))
        return b
    }

    fun anneau(): Bitmap {
        val (b, c) = bmp(128, 128)
        c.drawCircle(64f, 64f, 58f, p(Color.argb(210, 255, 255, 255), Paint.Style.STROKE).apply { strokeWidth = 4f })
        return b
    }

    fun botte(): Bitmap {
        val (b, c) = bmp(96, 96)
        val pr = p(Color.rgb(90, 70, 50))
        val pa = Path(); pa.moveTo(30f, 6f); pa.lineTo(58f, 6f); pa.lineTo(58f, 54f); pa.lineTo(88f, 70f); pa.lineTo(88f, 90f); pa.lineTo(24f, 90f); pa.lineTo(30f, 54f); pa.close()
        c.drawPath(pa, pr); c.drawRect(28f, 2f, 60f, 14f, p(Color.rgb(60, 45, 30)))
        c.drawCircle(40f, 40f, 4f, p(Color.rgb(60, 110, 60))); c.drawCircle(70f, 80f, 5f, p(Color.rgb(60, 110, 60)))
        return b
    }

    fun coffre(): Bitmap {
        val (b, c) = bmp(96, 96)
        c.drawRect(10f, 36f, 86f, 84f, p(Color.rgb(140, 90, 40))); c.drawArc(RectF(10f, 14f, 86f, 60f), 180f, 180f, true, p(Color.rgb(170, 110, 50)))
        c.drawRect(10f, 50f, 86f, 58f, p(Color.rgb(230, 190, 60))); c.drawRect(42f, 48f, 54f, 66f, p(Color.rgb(250, 215, 90)))
        return b
    }

    /** Texte sur fond translucide arrondi, pour les légendes (crédit, pêche). */
    fun texte(t: String, taille: Float, largeur: Int, fond: Int = Color.argb(150, 0, 0, 0)): Bitmap {
        val pt = p(Color.WHITE); pt.textSize = taille; pt.typeface = Typeface.DEFAULT_BOLD
        val lignes = t.split("\n")
        val h = ((taille * 1.3f) * lignes.size + taille).toInt()
        val (b, c) = bmp(largeur, h)
        c.drawRoundRect(RectF(0f, 0f, largeur.toFloat(), h.toFloat()), taille * 0.6f, taille * 0.6f, p(fond))
        for ((i, l) in lignes.withIndex()) c.drawText(l, taille * 0.5f, taille * 0.5f + taille * 1.1f + i * taille * 1.3f, pt)
        return b
    }
}
