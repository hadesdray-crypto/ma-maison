package fr.hadesdray.entiti

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Random
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.concurrent.thread

/**
 * Dessin du mode Hublot (OpenGL ES 2). Chaque tablette calcule sa propre projection décentrée d'après les coins de son écran
 * (en mm) et la position de l'œil du spectateur ; le décor est en couches derrière l'écran, ce qui donne la profondeur.
 * Tout est déterministe d'après l'horloge commune du mur : les tablettes voisines montrent un seul décor continu.
 */
class HublotRendu(private val ctx: Context, private val moteur: MurMoteur) : GLSurfaceView.Renderer {
    private var prog = 0
    private var aPos = 0; private var aUv = 0; private var aCol = 0
    private var uMvp = 0; private var uOff = 0; private var uTex = 0
    private val tex = HashMap<String, Int>()
    private val dims = HashMap<String, IntArray>()
    private val buf: FloatBuffer = ByteBuffer.allocateDirect(4 * 9 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var l = 1; private var h = 1
    private var dernier = 0L
    private val v = FloatArray(36)
    private var panorama: Bitmap? = null
    @Volatile private var panoChargement = false
    private var panoTex = 0
    private var cielLog = false
    private var offX = 0f; private var offY = 0f
    private val legendes = HashMap<String, String>()   // légende affichée par clé de texture

    private val vs = "uniform mat4 uMvp; uniform vec3 uOff; attribute vec3 aPos; attribute vec2 aUv; attribute vec4 aCol; varying vec2 vUv; varying vec4 vCol;\n" +
        "void main(){ vUv = aUv; vCol = aCol; gl_Position = uMvp * vec4(aPos + uOff, 1.0); }"
    private val fs = "precision mediump float; uniform sampler2D uTex; varying vec2 vUv; varying vec4 vCol;\n" +
        "void main(){ gl_FragColor = texture2D(uTex, vUv) * vCol; }"

    private fun shader(t: Int, src: String): Int { val s = GLES20.glCreateShader(t); GLES20.glShaderSource(s, src); GLES20.glCompileShader(s); return s }

    override fun onSurfaceCreated(g: GL10?, c: EGLConfig?) {
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs)); GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        prog = p
        aPos = GLES20.glGetAttribLocation(p, "aPos"); aUv = GLES20.glGetAttribLocation(p, "aUv"); aCol = GLES20.glGetAttribLocation(p, "aCol")
        uMvp = GLES20.glGetUniformLocation(p, "uMvp"); uOff = GLES20.glGetUniformLocation(p, "uOff"); uTex = GLES20.glGetUniformLocation(p, "uTex")
        tex.clear(); dims.clear(); panoTex = 0
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        Log.i("EntitiScene", "hublot : OpenGL prêt")
    }

    override fun onSurfaceChanged(g: GL10?, w: Int, hh: Int) { l = w; h = hh; GLES20.glViewport(0, 0, w, hh) }

    private fun texture(nom: String, fabrique: () -> Bitmap, repeter: Boolean = false): Int {
        tex[nom]?.let { return it }
        val b = fabrique()
        val id = IntArray(1); GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR); GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        val m = if (repeter) GLES20.GL_REPEAT else GLES20.GL_CLAMP_TO_EDGE
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, m); GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, m)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
        dims[nom] = intArrayOf(b.width, b.height)
        b.recycle()
        tex[nom] = id[0]
        return id[0]
    }

    private fun lier(nom: String): Boolean {
        val id = tex[nom] ?: return false
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id); return true
    }

    /** Un rectangle texturé : centre (x, y, z), taille, rotation (rad) autour du pivot (relatif au centre), couleur, miroir. */
    private fun quad(nom: String, x: Double, y: Double, z: Double, w: Double, hh: Double, rot: Double = 0.0, r: Float = 1f, g: Float = 1f, b: Float = 1f, a: Float = 1f,
                     miroir: Boolean = false, pivotY: Double = 0.0, u1: Float = 1f, v1: Float = 1f) {
        if (a <= 0.003f || !lier(nom)) return
        val c = Math.cos(rot); val s = Math.sin(rot)
        val hw = w / 2; val hh2 = hh / 2
        val xs = doubleArrayOf(-hw, hw, -hw, hw); val ys = doubleArrayOf(-hh2, -hh2, hh2, hh2)   // bas-gauche, bas-droite, haut-gauche, haut-droite
        val us = if (miroir) floatArrayOf(u1, 0f, u1, 0f) else floatArrayOf(0f, u1, 0f, u1)
        val vs2 = floatArrayOf(v1, v1, 0f, 0f)
        for (i in 0..3) {
            val px = xs[i]; val py = ys[i] - pivotY
            val rx = px * c - py * s; val ry = px * s + py * c
            val o = i * 9
            v[o] = (x + rx).toFloat(); v[o + 1] = (y + ry + pivotY).toFloat(); v[o + 2] = z.toFloat()
            v[o + 3] = us[i]; v[o + 4] = vs2[i]; v[o + 5] = r; v[o + 6] = g; v[o + 7] = b; v[o + 8] = a
        }
        envoyer()
    }

    /** Rectangle en dégradé vertical (haut/bas) sur la texture blanche. */
    private fun degrade(x0: Double, x1: Double, yBas: Double, yHaut: Double, z: Double, cb: FloatArray, ch: FloatArray) {
        if (!lier("blanc")) return
        val xs = doubleArrayOf(x0, x1, x0, x1); val ys = doubleArrayOf(yBas, yBas, yHaut, yHaut)
        for (i in 0..3) {
            val o = i * 9; val c = if (i < 2) cb else ch
            v[o] = xs[i].toFloat(); v[o + 1] = ys[i].toFloat(); v[o + 2] = z.toFloat(); v[o + 3] = 0.5f; v[o + 4] = 0.5f
            v[o + 5] = c[0]; v[o + 6] = c[1]; v[o + 7] = c[2]; v[o + 8] = c[3]
        }
        envoyer()
    }

    private fun envoyer() {
        buf.clear(); buf.put(v); buf.position(0)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 36, buf)
        GLES20.glEnableVertexAttribArray(aPos)
        buf.position(3); GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 36, buf); GLES20.glEnableVertexAttribArray(aUv)
        buf.position(5); GLES20.glVertexAttribPointer(aCol, 4, GLES20.GL_FLOAT, false, 36, buf); GLES20.glEnableVertexAttribArray(aCol)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun melange(additif: Boolean) {
        if (additif) GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE) else GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
    }

    private fun preparer() {
        texture("blanc", { HublotSprites.blanc() })
        for (i in 0 until HublotSprites.COULEURS_POISSON.size) texture("poisson$i", { HublotSprites.poisson(HublotSprites.COULEURS_POISSON[i]) })
        texture("bulle", { HublotSprites.bulle() }); texture("algue", { HublotSprites.algue() }); texture("rayon", { HublotSprites.rayon() })
        texture("point", { HublotSprites.point() }); texture("nuage", { HublotSprites.nuage() }); texture("soleil", { HublotSprites.soleil() }); texture("vague", { HublotSprites.vague() })
        texture("herbe", { HublotSprites.herbe() }, true)
        for (i in 0..4) texture("bete$i", { HublotSprites.bete(i) })
        for ((i, c) in intArrayOf(0xFFF06090.toInt(), 0xFFFFFFFF.toInt(), 0xFF9A7BFF.toInt(), 0xFFFFA040.toInt()).withIndex()) texture("fleur$i", { HublotSprites.fleur(c) })
        texture("flotteur", { HublotSprites.flotteur() }); texture("anneau", { HublotSprites.anneau() }); texture("botte", { HublotSprites.botte() }); texture("coffre", { HublotSprites.coffre() })
    }

    private fun legende(cle: String, texte: String, taille: Float, largeur: Int): Boolean {
        if (legendes[cle] != texte) {
            legendes[cle] = texte
            tex.remove(cle)?.let { GLES20.glDeleteTextures(1, intArrayOf(it), 0) }
        }
        texture(cle, { HublotSprites.texte(texte, taille, largeur) })
        return true
    }

    private fun chargerPanorama() {
        if (panorama != null || panoChargement) return
        panoChargement = true
        val dossier = ctx.filesDir
        thread {
            try {
                val f = java.io.File(dossier, "eso0932a.jpg")
                if (!f.exists() || f.length() < 100000) {
                    val o = Reseau.octets("https://cdn.eso.org/images/large/eso0932a.jpg", 60000)
                    if (o != null && o.size > 100000) f.writeBytes(o)
                }
                if (f.exists()) {
                    val b0 = BitmapFactory.Options(); b0.inJustDecodeBounds = true
                    BitmapFactory.decodeFile(f.path, b0)
                    var ech = 1
                    while (Math.max(b0.outWidth, b0.outHeight) / (ech * 2) >= 2048) ech *= 2
                    val b1 = BitmapFactory.Options(); b1.inSampleSize = ech; b1.inPreferredConfig = Bitmap.Config.RGB_565
                    panorama = BitmapFactory.decodeFile(f.path, b1)
                    Log.i("EntitiScene", "hublot : panorama ESO chargé " + panorama?.width + "x" + panorama?.height)
                } else Log.i("EntitiScene", "hublot : panorama ESO indisponible (hors ligne), étoiles seules")
            } catch (e: Throwable) { Log.i("EntitiScene", "hublot : panorama ESO : " + e) }
        }
    }

    override fun onDrawFrame(g: GL10?) {
        val debut = android.os.SystemClock.uptimeMillis()
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val moi = moteur.moi() ?: return
        try { dessiner(moi) } catch (e: Throwable) { Log.i("EntitiScene", "hublot : dessin : " + e) }
        // 30 images par seconde au plus : la tablette de 1 Go garde de la marge pour le réseau et le toucher
        val reste = 33 - (android.os.SystemClock.uptimeMillis() - debut)
        if (reste > 2) try { Thread.sleep(reste) } catch (e: InterruptedException) { }
    }

    private fun dessiner(moi: EcranMur) {
        GLES20.glUseProgram(prog)
        preparer()
        GLES20.glUniform1i(uTex, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        val hu = moteur.hub
        val t = moteur.maintenant() / 1000.0
        val bx = moteur.boite()
        val W = Math.max(100.0, bx[2] - bx[0]); val H = Math.max(80.0, bx[3] - bx[1])
        val cx = (bx[0] + bx[2]) / 2; val cy3 = -(bx[1] + bx[3]) / 2
        val k = HublotGeo.coins(moi)
        val plat = Posture.courante == "plat"
        val mode = if (plat) (if (hu.theme == "sous-marin" && hu.profondeur < 0.0) "peche" else "herbe") else "fenetre"
        melange(false)
        if (mode == "fenetre") {
            val oeil = if (hu.suiviActif()) doubleArrayOf(hu.teteX, hu.teteY, hu.teteZ.coerceIn(150.0, 3000.0)) else doubleArrayOf(cx, cy3, hu.distance)
            val n = Math.max(8.0, oeil[2] * 0.05)
            GLES20.glUniformMatrix4fv(uMvp, 1, false, HublotGeo.kooima(k[0], k[1], k[2], oeil, n, 30000.0), 0)
            if (hu.theme == "espace") espace(t, W, H, cx, cy3, oeil[2], k, moi) else sousMarin(t, W, H, cx, cy3, oeil[2], hu.profondeur)
        } else {
            GLES20.glUniformMatrix4fv(uMvp, 1, false, HublotGeo.ortho(k[0], k[1], k[2]), 0)
            GLES20.glUniform3f(uOff, 0f, 0f, 0f)
            if (mode == "herbe") herbe(t, bx, hu) else peche(t, bx, hu)
        }
    }

    // ---------------- sous-marin ----------------

    private fun aleatoire(graine: Long) = Random(graine)

    private fun sousMarin(t: Double, W: Double, H: Double, cx: Double, cy3: Double, d: Double, p: Double) {
        val camY = if (p >= 0) -p * 1850.0 else -p * 1100.0
        // le décor est centré sur le mur : x = 0 au centre ; y = 0 à la surface de l'eau
        GLES20.glUniform3f(uOff, cx.toFloat(), (cy3 - camY).toFloat(), 0f)
        val L = Math.max(W * 4, 6000.0)
        // ciel (au-dessus de la surface) et eau (en dessous), très loin
        val zf = -2000.0
        melange(false)
        degrade(-L * 3, L * 3, 0.0, 3000.0, zf, floatArrayOf(0.80f, 0.92f, 1f, 1f), floatArrayOf(0.33f, 0.60f, 0.96f, 1f))
        degrade(-L * 3, L * 3, -300.0, 0.0, zf, floatArrayOf(0.12f, 0.62f, 0.78f, 1f), floatArrayOf(0.25f, 0.78f, 0.88f, 1f))
        degrade(-L * 3, L * 3, -1100.0, -300.0, zf, floatArrayOf(0.04f, 0.36f, 0.58f, 1f), floatArrayOf(0.12f, 0.62f, 0.78f, 1f))
        degrade(-L * 3, L * 3, -2100.0, -1100.0, zf, floatArrayOf(0.0f, 0.10f, 0.28f, 1f), floatArrayOf(0.04f, 0.36f, 0.58f, 1f))
        degrade(-L * 3, L * 3, -4000.0, -2100.0, zf, floatArrayOf(0.0f, 0.05f, 0.16f, 1f), floatArrayOf(0.0f, 0.10f, 0.28f, 1f))
        // soleil et nuages
        quad("soleil", L * 0.18, 1500.0, -2800.0, 1500.0, 1500.0, 0.0, 1f, 1f, 1f, 1f)
        val rn = aleatoire(11)
        for (i in 0 until 6) {
            val z = -1600.0 - rn.nextInt(800); val y = 500.0 + rn.nextInt(1400); val sz = 500.0 + rn.nextInt(500)
            val x = ((rn.nextDouble() * 2 - 1) * L * 0.8 + t * (14.0 + i * 3.0)) % (L * 1.6)
            quad("nuage", x - L * 0.8, y, z, sz * 2.2, sz * 0.8, 0.0, 1f, 1f, 1f, 0.9f)
        }
        // rayons de lumière sous la surface
        melange(true)
        val rr = aleatoire(23)
        for (i in 0 until 7) {
            val x = (rr.nextDouble() * 2 - 1) * W * 1.2; val z = -500.0 - rr.nextInt(1100); val wd = 120.0 + rr.nextInt(200)
            val a = (0.16 + 0.12 * Math.sin(t * 0.5 + i * 1.7)).toFloat()
            quad("rayon", x + Math.sin(t * 0.2 + i) * 60.0, -1000.0, z, wd, 2000.0, -0.25 + 0.05 * Math.sin(t * 0.3 + i), 1f, 1f, 0.9f, a)
        }
        melange(false)
        // fond de sable et algues
        degrade(-L * 3, L * 3, -4000.0, -1900.0, zf + 200, floatArrayOf(0.30f, 0.24f, 0.18f, 1f), floatArrayOf(0.52f, 0.46f, 0.32f, 1f))
        val ra = aleatoire(31)
        for (i in 0 until 12) {
            val z = if (i % 3 == 0) -1200.0 else if (i % 3 == 1) -700.0 else -320.0
            val x = (ra.nextDouble() * 2 - 1) * W * 1.1; val hh = 260.0 + ra.nextInt(260)
            val s = 0.35 + 0.1 * (i % 3)
            quad("algue", x, -1900.0 + hh * 0.5, z, hh * 0.28, hh, Math.sin(t * 0.9 + i * 0.8) * 0.12, 0.55f + 0.15f * (i % 3), 0.9f, 0.55f, 1f, false, -hh * 0.5)
        }
        // poissons : loin (petits, ternes) puis proches (grands) ; vers la gauche ou la droite
        val rp = aleatoire(47)
        val ordre = ArrayList<DoubleArray>()
        for (i in 0 until 22) {
            val z = -150.0 - rp.nextDouble() * 1600.0
            ordre.add(doubleArrayOf(z, i.toDouble(), rp.nextDouble(), rp.nextDouble(), rp.nextDouble(), rp.nextDouble()))
        }
        ordre.sortBy { it[0] }
        for (f in ordre) {
            val z = f[0]; val i = f[1].toInt()
            val taille = 150.0 + f[2] * 170.0
            val vit = 18.0 + f[3] * 70.0
            val sens = if (f[4] < 0.5) 1.0 else -1.0
            val span = W * 3.0 + 1200.0 + (-z) * 1.4
            val x = (((f[5] * span + sens * vit * t) % span) + span) % span - span / 2
            val y = -80.0 - f[3] * 1750.0 + Math.sin(t * 1.1 + i) * 25.0
            val prof = (-z / 1750.0).coerceIn(0.0, 1.0).toFloat()
            val tint = 1f - 0.45f * prof
            quad("poisson" + (i % 5), x, y, z, taille, taille * 0.5, Math.sin(t * 2.0 + i) * 0.05, tint, tint, Math.min(1f, tint + 0.1f), 1f, sens < 0)
        }
        // bulles qui montent
        val rb = aleatoire(61)
        for (i in 0 until 38) {
            val z = -120.0 - rb.nextDouble() * 1500.0; val x0 = (rb.nextDouble() * 2 - 1) * W * 1.3; val vit = 40.0 + rb.nextDouble() * 80.0
            val periode = 2100.0; val ph = rb.nextDouble() * periode
            val y = -2000.0 + ((ph + vit * t) % periode)
            if (y > -3.0) continue
            val sz = 14.0 + rb.nextDouble() * 34.0
            quad("bulle", x0 + Math.sin(t * 1.3 + i) * 12.0, y, z, sz, sz, 0.0, 1f, 1f, 1f, 0.9f)
        }
        // surface : petites vagues qui glissent
        for (i in 0 until 14) {
            val x = (i - 7) * 420.0 + (t * 25.0) % 420.0
            quad("vague", x, Math.sin(t + i) * 6.0, -260.0, 420.0, 52.0, 0.0, 1f, 1f, 1f, 0.8f)
            quad("vague", x + 210.0, Math.sin(t * 1.2 + i) * 8.0, -900.0, 420.0, 52.0, 0.0, 1f, 1f, 1f, 0.45f)
        }
    }

    // ---------------- espace ----------------

    private fun espace(t: Double, W: Double, H: Double, cx: Double, cy3: Double, d: Double, k: Array<DoubleArray>, moi: EcranMur) {
        GLES20.glUniform3f(uOff, cx.toFloat(), cy3.toFloat(), 0f)
        chargerPanorama()
        val z0 = -9000.0
        val sc = d / (d - z0)
        val pw = (W * 2.0 + 600.0) / sc
        val ph = pw / 2
        panorama?.let { b ->
            if (panoTex == 0) {
                val id = IntArray(1); GLES20.glGenTextures(1, id, 0); panoTex = id[0]
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, panoTex)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR); GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE); GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
                tex["panorama"] = panoTex; dims["panorama"] = intArrayOf(b.width, b.height)
                b.recycle(); panorama = null
                Log.i("EntitiScene", "hublot : panorama ESO envoyé à la carte graphique")
            }
        }
        // panorama ESO s'il est là ; sinon (pas encore téléchargé, hors ligne) un ciel dessiné : Voie lactée, nébuleuses, étoiles
        if (panoTex != 0) quad("panorama", 0.0, 0.0, z0, pw, ph, 0.0, 1f, 1f, 1f, 1f)
        else { if (!cielLog) { cielLog = true; Log.i("EntitiScene", "hublot : ciel dessiné (panorama pas encore là)") }; texture("ciel", { HublotSprites.cielEspace() }); quad("ciel", 0.0, 0.0, z0, pw, ph, 0.0, 1f, 1f, 1f, 1f) }
        // nébuleuses à deux profondeurs (dérive lente), en mélange additif
        texture("nebuleuse", { HublotSprites.nebuleuse() })
        melange(true)
        for (i in 0 until 6) {
            val z = -2500.0 - i * 900.0
            val s2 = d / (d - z)
            val w = (W * 1.2 + 300.0) / s2
            val x = Math.sin(t * 0.02 + i * 1.7) * w * 0.35; val y = Math.cos(t * 0.017 + i * 2.3) * w * 0.15
            val col = if (i % 2 == 0) floatArrayOf(0.55f, 0.6f, 1f) else floatArrayOf(1f, 0.55f, 0.8f)
            quad("nebuleuse", x, y, z, w * 0.9, w * 0.9, t * 0.01 + i, col[0], col[1], col[2], 0.55f)
        }
        // étoiles proches, à différentes profondeurs (la parallaxe les sépare du fond)
        melange(true)
        val rs = aleatoire(71)
        for (i in 0 until 420) {
            val z = -400.0 - rs.nextDouble() * 5500.0
            val s = d / (d - z)
            val w = (W * 1.6 + 300.0) / s; val hh = (H * 1.6 + 300.0) / s
            val x = (rs.nextDouble() * 2 - 1) * w / 2; val y = (rs.nextDouble() * 2 - 1) * hh / 2
            val tw = (0.55 + 0.45 * Math.sin(t * (1.0 + rs.nextDouble() * 2.0) + i)).toFloat()
            val taille = (4.0 + rs.nextDouble() * 9.0) / s
            val c = rs.nextFloat()
            quad("point", x, y, z, taille, taille, 0.0, 0.8f + 0.2f * c, 0.85f, 1f - 0.2f * c, tw)
        }
        melange(false)
        // crédit : toujours visible, dans le coin de l'écran, au-dessus de la zone abîmée
        val ec = ecranVersMonde(k, 0.02, 0.97 - ZoneAbimee.fraction(ctx))
        val taille = 0.4
        legende("credit", "Voie lactée : ESO/S. Brunier, CC BY 4.0 (eso.org)", 26f, 760)
        val dm = dims["credit"]
        if (dm != null) {
            val largeurMm = Math.min(Math.hypot(k[1][0] - k[0][0], k[1][1] - k[0][1]) * 0.9, 130.0)
            val hm = largeurMm * dm[1] / dm[0]
            GLES20.glUniform3f(uOff, 0f, 0f, 0f)
            val cb = ecranVersMonde(k, 0.02, 0.97 - ZoneAbimee.fraction(ctx))
            val vr = doubleArrayOf((k[1][0] - k[0][0]), (k[1][1] - k[0][1])); val nr = Math.hypot(vr[0], vr[1])
            val vu = doubleArrayOf((k[2][0] - k[0][0]), (k[2][1] - k[0][1])); val nu = Math.hypot(vu[0], vu[1])
            quad("credit", cb[0] + vr[0] / nr * largeurMm / 2, cb[1] + vr[1] / nr * largeurMm / 2 + vu[1] / nu * hm / 2, 0.0, largeurMm, hm, Math.atan2(vr[1], vr[0]), 1f, 1f, 1f, 0.95f)
        }
    }

    /** Point de l'écran donné en fractions (0..1 du bord gauche, 0..1 du haut) -> monde (mm). */
    private fun ecranVersMonde(k: Array<DoubleArray>, fx: Double, fy: Double): DoubleArray = doubleArrayOf(
        k[0][0] + (k[1][0] - k[0][0]) * fx + (k[2][0] - k[0][0]) * (1 - fy), k[0][1] + (k[1][1] - k[0][1]) * fx + (k[2][1] - k[0][1]) * (1 - fy))

    // ---------------- à plat : herbe ----------------

    private fun herbe(t: Double, bx: DoubleArray, hu: HublotEtat) {
        val W = bx[2] - bx[0]; val H = bx[3] - bx[1]
        val cx = (bx[0] + bx[2]) / 2; val cy = -(bx[1] + bx[3]) / 2
        val marge = 400.0
        // l'herbe se répète tous les 120 mm
        quad("herbe", cx, cy, 0.0, W + 2 * marge, H + 2 * marge, 0.0, 1f, 1f, 1f, 1f, false, 0.0, ((W + 2 * marge) / 120.0).toFloat(), ((H + 2 * marge) / 120.0).toFloat())
        val rf = aleatoire(83)
        for (i in 0 until 40) {
            val x = bx[0] + rf.nextDouble() * W; val y = -(bx[1] + rf.nextDouble() * H)
            quad("fleur" + (i % 4), x, y, 0.0, 14.0, 14.0, rf.nextDouble() * 6.28)
        }
        val now = moteur.maintenant().toDouble()
        val taps = synchronized(hu.taps) { ArrayList(hu.taps) }
        val rc = aleatoire(97)
        for (i in 0 until 14) {
            val genre = i % 5
            val ax = W * (0.25 + rc.nextDouble() * 0.25); val ay = H * (0.2 + rc.nextDouble() * 0.25)
            val w1 = 0.10 + rc.nextDouble() * 0.12; val w2 = 0.09 + rc.nextDouble() * 0.12; val p1 = rc.nextDouble() * 6.28; val p2 = rc.nextDouble() * 6.28
            val vit = if (genre == 3) 0.35 else 1.0
            fun pos(tt: Double) = doubleArrayOf(bx[0] + W / 2 + ax * Math.sin(w1 * vit * tt + p1), bx[1] + H / 2 + ay * Math.sin(w2 * vit * tt + p2))
            val p0 = pos(t); val p1b = pos(t + 0.1)
            var x = p0[0]; var y = p0[1]
            val cap = Math.atan2(-(p1b[1] - p0[1]), p1b[0] - p0[0])
            var grossit = 1.0
            var frisson = 0.0
            for (tp in taps) {
                val dt = (now - tp[2]) / 1000.0
                if (dt < 0 || dt > 8.0) continue
                val dx = x - tp[0]; val dy = y - tp[1]; val dist = Math.hypot(dx, dy)
                if (dist < 90.0 && dt < 3.0) {
                    // la bête sursaute puis file à l'écart du toucher, avant de reprendre son chemin
                    val f = (1 - Math.exp(-dt / 0.2)) * Math.exp(-dt / 2.5)
                    val nx = if (dist < 1.0) 1.0 else dx / dist; val ny = if (dist < 1.0) 0.0 else dy / dist
                    x += nx * 110.0 * f; y += ny * 110.0 * f
                    if (dt < 0.35) grossit = 1.0 + 0.4 * Math.sin(dt / 0.35 * Math.PI)
                    frisson = Math.sin(dt * 40.0) * 0.25 * Math.exp(-dt)
                }
            }
            val taille = if (genre == 3) 38.0 else if (genre == 2) 46.0 else 30.0
            val battement = if (genre == 2) 0.7 + 0.3 * Math.sin(t * 14.0 + i) else 1.0
            quad("bete$genre", x, -y, 0.0, taille * grossit * battement, taille * grossit, cap + frisson, 1f, 1f, 1f, 1f)
        }
        legende("aideherbe", "Touche l'herbe : les petites bêtes réagissent", 24f, 640)
        coin("aideherbe", bx, 0.0)
    }

    /** Petite légende posée en bas à gauche du mur (hors de la zone abîmée). */
    private fun coin(nom: String, bx: DoubleArray, dummy: Double) {
        val dm = dims[nom] ?: return
        val w = 110.0; val hh = w * dm[1] / dm[0]
        quad(nom, bx[0] + w / 2 + 6, -(bx[3]) + hh / 2 + 6 + ((bx[3] - bx[1]) * ZoneAbimee.fraction(ctx)), 0.0, w, hh, 0.0, 1f, 1f, 1f, 0.8f)
    }

    // ---------------- à plat au-dessus de l'eau : pêche ----------------

    private fun peche(t: Double, bx: DoubleArray, hu: HublotEtat) {
        val W = bx[2] - bx[0]; val H = bx[3] - bx[1]
        val cx = (bx[0] + bx[2]) / 2; val cy = -(bx[1] + bx[3]) / 2
        degrade(bx[0] - 300, bx[2] + 300, cy - H / 2 - 300, cy + H / 2 + 300, 0.0, floatArrayOf(0.05f, 0.30f, 0.45f, 1f), floatArrayOf(0.10f, 0.50f, 0.62f, 1f))
        melange(true)
        for (i in 0 until 6) {
            val a = ((t * 0.12 + i / 6.0) % 1.0)
            quad("anneau", cx + Math.sin(i * 2.3) * W * 0.3, cy + Math.cos(i * 1.7) * H * 0.3, 0.0, 40.0 + a * 160.0, 40.0 + a * 160.0, 0.0, 0.6f, 0.9f, 1f, (0.25 * (1 - a)).toFloat())
        }
        melange(false)
        val now = moteur.maintenant()
        val e = hu.pecheEtat
        val dt = (now - hu.pecheT0) / 1000.0
        val fx = hu.pecheX1; val fy = -hu.pecheY1
        var aide = "Lance : glisse le doigt d'un coup (pêche)"
        if (e == "lance" || e == "prise" || e == "rate") {
            val tb = HublotEtat.delaiTouche(hu.pecheGraine) / 1000.0
            if (dt < 0.8) {
                val f = dt / 0.8
                val x = hu.pecheX0 + (hu.pecheX1 - hu.pecheX0) * f; val y = hu.pecheY0 + (hu.pecheY1 - hu.pecheY0) * f
                val s = 1.0 + 0.5 * Math.sin(f * Math.PI)
                quad("flotteur", x, -y, 0.0, 22.0 * s, 30.0 * s)
                aide = ""
            } else {
                val att = dt - 0.8
                val mord = dt >= tb && dt <= tb + HublotEtat.FENETRE_FERRAGE / 1000.0
                val fini = e == "lance" && dt > tb + HublotEtat.FENETRE_FERRAGE / 1000.0
                // cercles à l'arrivée du flotteur, puis petites ondes
                melange(true)
                val ond = (att % 1.6) / 1.6
                quad("anneau", hu.pecheX1, fy, 0.0, 30.0 + ond * 90.0, 30.0 + ond * 90.0, 0.0, 1f, 1f, 1f, (0.6 * (1 - ond)).toFloat())
                if (mord) quad("anneau", hu.pecheX1, fy, 0.0, 40.0 + ((att * 3) % 1.0) * 60.0, 40.0 + ((att * 3) % 1.0) * 60.0, 0.0, 1f, 0.5f, 0.4f, 0.9f)
                melange(false)
                val plonge = if (mord) 0.6 + 0.15 * Math.sin(t * 25.0) else 1.0 + 0.05 * Math.sin(t * 3.0)
                if (e != "prise") quad("flotteur", hu.pecheX1, fy + (if (mord) -4.0 else 0.0), 0.0, 22.0 * plonge, 30.0 * plonge)
                aide = if (e == "rate") "Raté... retente un lancer" else if (mord) "Ça mord ! Tapote vite pour ferrer" else if (fini) "Trop tard, le poisson est parti. Relance !" else "Attends que ça morde..."
                if (e == "prise") {
                    val sp = hu.pecheEspece
                    val monte = Math.min(1.0, ((now - hu.pecheT1) / 1000.0) / 0.8)
                    val nom = if (sp == 6) "botte" else if (sp == 7) "coffre" else "poisson" + (sp % 5)
                    val taille = 70.0 + 80.0 * monte
                    quad(nom, hu.pecheX1, fy + 20.0 * monte, 0.0, taille, if (sp >= 6) taille else taille * 0.5, Math.sin(t * 6.0) * 0.1, 1f, 1f, 1f, 1f)
                    val cm = HublotEtat.TAILLES[sp]
                    aide = if (sp == 6) "Oh... tu as pêché " + HublotEtat.ESPECES[sp] + " !" else if (sp == 7) "Un trésor ! Tu as pêché " + HublotEtat.ESPECES[sp] + " !" else "Bravo ! Tu as pêché " + HublotEtat.ESPECES[sp] + " de " + cm + " cm !"
                }
            }
        }
        if (aide.isNotEmpty()) {
            legende("aidepeche", aide, 28f, 780)
            coin("aidepeche", bx, 0.0)
        }
    }
}
