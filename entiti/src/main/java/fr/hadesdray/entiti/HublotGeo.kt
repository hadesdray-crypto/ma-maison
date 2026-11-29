package fr.hadesdray.entiti

/**
 * Mathématiques du mode Hublot (sans Android, donc testables) : projection décentrée de Kooima.
 * Repère du monde : X vers la droite du mur, Y vers le haut, Z vers le spectateur ; l'écran de la tablette est dans le plan Z = 0,
 * le décor est derrière (Z < 0). Toutes les longueurs sont en millimètres. Matrices en colonnes (comme OpenGL).
 */
object HublotGeo {
    private fun sub(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun norme(a: DoubleArray): DoubleArray { val n = Math.sqrt(dot(a, a)); return if (n < 1e-9) a else doubleArrayOf(a[0] / n, a[1] / n, a[2] / n) }

    /** Les coins de l'écran d'une tablette en 3D : bas-gauche, bas-droite, haut-gauche (dans son propre repère de pixels, rotation comprise). */
    fun coins(e: EcranMur): Array<DoubleArray> {
        val bg = MurGeo.versMur(e, 0.0, e.hPx.toDouble()); val bd = MurGeo.versMur(e, e.wPx.toDouble(), e.hPx.toDouble()); val hg = MurGeo.versMur(e, 0.0, 0.0)
        return arrayOf(doubleArrayOf(bg[0], -bg[1], 0.0), doubleArrayOf(bd[0], -bd[1], 0.0), doubleArrayOf(hg[0], -hg[1], 0.0))
    }

    /** Matrice vue-projection (colonnes) pour un écran de coins pa, pb, pc, un œil pe, plans proche et lointain n, f. */
    fun kooima(pa: DoubleArray, pb: DoubleArray, pc: DoubleArray, pe: DoubleArray, n: Double, f: Double): FloatArray {
        val vr = norme(sub(pb, pa)); val vu = norme(sub(pc, pa)); val vn = norme(cross(vr, vu))
        val va = sub(pa, pe); val vb = sub(pb, pe); val vc = sub(pc, pe)
        val d = -dot(vn, va)
        val l = dot(vr, va) * n / d; val r = dot(vr, vb) * n / d
        val b = dot(vu, va) * n / d; val t = dot(vu, vc) * n / d
        val p = doubleArrayOf(
            2 * n / (r - l), 0.0, 0.0, 0.0,
            0.0, 2 * n / (t - b), 0.0, 0.0,
            (r + l) / (r - l), (t + b) / (t - b), -(f + n) / (f - n), -1.0,
            0.0, 0.0, -2 * f * n / (f - n), 0.0)
        // rotation vers le repère de l'écran (lignes vr, vu, vn) puis déplacement de l'œil à l'origine
        val m = doubleArrayOf(
            vr[0], vu[0], vn[0], 0.0,
            vr[1], vu[1], vn[1], 0.0,
            vr[2], vu[2], vn[2], 0.0,
            0.0, 0.0, 0.0, 1.0)
        val tr = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, -pe[0], -pe[1], -pe[2], 1.0)
        val r2 = mul(p, mul(m, tr))
        return FloatArray(16) { r2[it].toFloat() }
    }

    /** Projection orthogonale pour une tablette à plat : le plan Z = 0 est vu tel quel, de dessus. */
    fun ortho(pa: DoubleArray, pb: DoubleArray, pc: DoubleArray): FloatArray {
        val vr = sub(pb, pa); val vu = sub(pc, pa)
        val lr = Math.max(1e-6, dot(vr, vr)); val lu = Math.max(1e-6, dot(vu, vu))
        val ur = doubleArrayOf(vr[0] / lr * 2, vr[1] / lr * 2, vr[2] / lr * 2); val uu = doubleArrayOf(vu[0] / lu * 2, vu[1] / lu * 2, vu[2] / lu * 2)
        val m = FloatArray(16)
        m[0] = ur[0].toFloat(); m[4] = ur[1].toFloat(); m[12] = (-dot(ur, pa) - 1).toFloat()
        m[1] = uu[0].toFloat(); m[5] = uu[1].toFloat(); m[13] = (-dot(uu, pa) - 1).toFloat()
        m[10] = -0.0001f; m[15] = 1f
        return m
    }

    /** Applique une matrice (colonnes) à un point (x, y, z, 1) : renvoie (x', y', w'). */
    fun appliquer(m: FloatArray, x: Double, y: Double, z: Double): DoubleArray = doubleArrayOf(
        m[0] * x + m[4] * y + m[8] * z + m[12], m[1] * x + m[5] * y + m[9] * z + m[13], m[3] * x + m[7] * y + m[11] * z + m[15])

    private fun mul(a: DoubleArray, b: DoubleArray): DoubleArray {
        val r = DoubleArray(16)
        for (c in 0..3) for (l in 0..3) { var s = 0.0; for (k in 0..3) s += a[k * 4 + l] * b[c * 4 + k]; r[c * 4 + l] = s }
        return r
    }

    /**
     * Position de l'œil dans le repère du mur d'après la détection du visage par une caméra frontale :
     * (dx, dy) = décalage du visage par rapport au centre de l'image (-1 à 1, positif vers la droite et vers le haut du spectateur),
     * largeurRel = largeur du visage / largeur de l'image, champ = champ de vision horizontal (degrés).
     * Renvoie (x, y, z) en mm dans le repère du mur, la caméra étant en (camX, camY) sur le plan du mur.
     */
    fun oeilDepuisVisage(dx: Double, dy: Double, largeurRel: Double, champ: Double, camX: Double, camY: Double): DoubleArray {
        val visage = 150.0   // largeur moyenne d'un visage, en mm
        val demi = Math.tan(Math.toRadians(champ / 2))
        val z = visage / (Math.max(0.03, largeurRel) * 2 * demi)
        return doubleArrayOf(camX + dx * demi * z, camY + dy * demi * z * 0.75, z.coerceIn(150.0, 3000.0))
    }
}
