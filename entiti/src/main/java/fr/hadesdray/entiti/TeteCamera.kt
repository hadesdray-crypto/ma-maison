package fr.hadesdray.entiti

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import org.json.JSONObject

/**
 * Suivi de la tête par la caméra frontale d'une tablette : la détection de visage donne la position du spectateur ; elle est envoyée
 * au chef une dizaine de fois par seconde. Deux détecteurs, aucun n'est embarqué dans l'appli (APK léger) :
 *  1) ML Kit via les services Google Play (modèle fourni par Google Play) ;
 *  2) en repli, si les services Google Play manquent ou refusent : le détecteur intégré à Android (android.media.FaceDetector).
 * Sans caméra : pas de suivi, le décor reste dessiné pour un spectateur placé en face du centre du mur.
 */
class TeteCamera(private val ctx: Context, private val moteur: MurMoteur) {
    private var camera: Camera? = null
    private var texture: SurfaceTexture? = null
    private var detecteur: Any? = null
    @Volatile private var mode = "gms"   // "gms" puis "integre" si les services Google Play ne répondent pas
    private var integre: android.media.FaceDetector? = null
    private var integreL = 0; private var integreH = 0
    @Volatile private var occupe = false
    @Volatile private var actif = false
    private var dernier = 0L
    private var rotation = 0
    private var largeurPrev = 640
    private var hauteurPrev = 480

    companion object {
        fun droitCamera(a: Activity): Boolean {
            if (android.os.Build.VERSION.SDK_INT < 23) return true
            if (a.checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) return true
            a.requestPermissions(arrayOf(android.Manifest.permission.CAMERA), 21)
            return false
        }
    }

    @Suppress("DEPRECATION")
    fun demarrer(): Boolean {
        if (actif) return true
        try {
            val n = Camera.getNumberOfCameras()
            var id = -1
            val info = Camera.CameraInfo()
            for (i in 0 until n) { Camera.getCameraInfo(i, info); if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) { id = i; break } }
            if (id < 0) { Log.i("EntitiScene", "suivi de la tête : pas de caméra frontale"); return false }
            Camera.getCameraInfo(id, info)
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val deg = when (wm.defaultDisplay.rotation) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }
            rotation = (info.orientation + deg) % 360
            detecteur = creerDetecteur()
            if (detecteur == null) { mode = "integre"; Log.i("EntitiScene", "suivi de la tête : services Google Play absents, détecteur intégré d'Android") }
            val c = Camera.open(id)
            val p = c.parameters
            val tailles = p.supportedPreviewSizes
            val choix = tailles.filter { it.width <= 800 }.maxByOrNull { it.width * it.height } ?: tailles.first()
            p.setPreviewSize(choix.width, choix.height); p.previewFormat = ImageFormat.NV21
            c.parameters = p
            largeurPrev = choix.width; hauteurPrev = choix.height
            val st = SurfaceTexture(11); texture = st
            c.setPreviewTexture(st)
            val tampon = ByteArray(choix.width * choix.height * 3 / 2)
            c.addCallbackBuffer(tampon)
            c.setPreviewCallbackWithBuffer { data, cam -> try { image(data, cam) } finally { cam.addCallbackBuffer(data) } }
            c.startPreview()
            camera = c; actif = true
            Log.i("EntitiScene", "suivi de la tête : caméra frontale ouverte " + choix.width + "x" + choix.height + ", rotation " + rotation)
            return true
        } catch (e: Throwable) {
            Log.i("EntitiScene", "suivi de la tête impossible : " + e)
            arreter(); return false
        }
    }

    fun arreter() {
        actif = false
        try { camera?.setPreviewCallbackWithBuffer(null); camera?.stopPreview(); camera?.release() } catch (e: Throwable) { }
        camera = null
        try { texture?.release() } catch (e: Throwable) { }
        texture = null
        try { (detecteur as? com.google.mlkit.vision.face.FaceDetector)?.close() } catch (e: Throwable) { }
        detecteur = null; integre = null
    }

    /** Services Google Play présents, activés et à jour ? Sinon on ne les appelle jamais (sur certaines tablettes leurs applis sont désactivées et plantent). */
    private fun playServicesOk(): Boolean = try {
        val pm = ctx.packageManager
        val gms = pm.getApplicationInfo("com.google.android.gms", 0).enabled
        val code = Class.forName("com.google.android.gms.common.GoogleApiAvailability").getMethod("getInstance").invoke(null)
            .let { it.javaClass.getMethod("isGooglePlayServicesAvailable", Context::class.java).invoke(it, ctx) as Int }
        Log.i("EntitiScene", "services Google Play : applis activées " + gms + ", disponibilité " + code + " (0 = disponibles)")
        gms && code == 0
    } catch (e: Throwable) { Log.i("EntitiScene", "services Google Play absents ($e)"); false }

    private fun creerDetecteur(): Any? = if (!playServicesOk()) null else try {
        val o = com.google.mlkit.vision.face.FaceDetectorOptions.Builder()
            .setPerformanceMode(com.google.mlkit.vision.face.FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.1f).build()
        com.google.mlkit.vision.face.FaceDetection.getClient(o)
    } catch (e: Throwable) { null }

    /** Le visage trouvé (centre et largeur en fractions de l'image redressée) devient la position de l'œil, envoyée au chef. */
    private fun visage(cx: Double, cy: Double, largeur: Double) {
        val dxImage = (cx - 0.5) * 2; val dyHaut = -(cy - 0.5) * 2
        val moi = moteur.moi() ?: return
        val cam3 = MurGeo.versMur(moi, moi.wPx / 2.0, 0.0)
        val oeil = HublotGeo.oeilDepuisVisage(-dxImage, dyHaut, largeur, 62.0, cam3[0], -cam3[1])
        val m = JSONObject().put("t", "hub").put("a", "tete").put("x", oeil[0]).put("y", oeil[1]).put("z", oeil[2])
        val ch = Mur.chef
        if (ch != null) ch.hubClient(ch.monId, m) else Mur.client?.envoyer(m)
    }

    private fun image(data: ByteArray, cam: Camera) {
        val now = System.currentTimeMillis()
        if (!actif || occupe || now - dernier < 100) return
        dernier = now
        occupe = true
        try { analyser(data.clone(), largeurPrev, hauteurPrev, rotation, true) } catch (e: Throwable) { occupe = false }
    }

    /** Une image de caméra (NV21) : détecteur Google Play d'abord, détecteur Android intégré en repli. `rendre` : envoyer la position au chef. */
    private fun analyser(data: ByteArray, w: Int, h: Int, rot: Int, rendre: Boolean, fin: ((String, Int) -> Unit)? = null) {
        val d = detecteur as? com.google.mlkit.vision.face.FaceDetector
        if (mode == "gms" && d != null) {
            val img = com.google.mlkit.vision.common.InputImage.fromByteArray(data, w, h, rot, com.google.mlkit.vision.common.InputImage.IMAGE_FORMAT_NV21)
            d.process(img).addOnSuccessListener { faces ->
                occupe = false
                fin?.invoke("gms", faces.size)
                val f = faces.maxByOrNull { it.boundingBox.width() } ?: return@addOnSuccessListener
                val droit = rot == 90 || rot == 270
                val iw = (if (droit) h else w).toDouble(); val ih = (if (droit) w else h).toDouble()
                val b = f.boundingBox
                if (rendre) visage(b.exactCenterX() / iw, b.exactCenterY() / ih, b.width() / iw)
            }.addOnFailureListener { e ->
                // services Google Play absents, modèle pas encore téléchargé ou refus : repli définitif sur le détecteur d'Android
                mode = "integre"
                Log.i("EntitiScene", "suivi de la tête : détecteur Google Play indisponible (" + e.javaClass.simpleName + "), détecteur intégré d'Android")
                try { analyser(data, w, h, rot, rendre, fin) } catch (x: Throwable) { occupe = false }
            }
        } else {
            analyserIntegre(data, w, h, rot, rendre, fin)
            occupe = false
        }
    }

    /** Détecteur intégré d'Android : image réduite à 160 pixels de large, redressée, en niveaux de gris. */
    private fun analyserIntegre(data: ByteArray, w: Int, h: Int, rot: Int, rendre: Boolean, fin: ((String, Int) -> Unit)?) {
        val pas = Math.max(1, w / 160)
        val sw = (w / pas) and 1.inv(); val sh = (h / pas) and 1.inv()
        val droit = rot == 90 || rot == 270
        val ow = if (droit) sh else sw; val oh = if (droit) sw else sh
        val px = IntArray(ow * oh)
        for (y in 0 until sh) for (x in 0 until sw) {
            val g = data[(y * pas) * w + x * pas].toInt() and 0xFF
            val c = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
            val (ox, oy) = when (rot) { 90 -> Pair(sh - 1 - y, x); 180 -> Pair(sw - 1 - x, sh - 1 - y); 270 -> Pair(y, sw - 1 - x); else -> Pair(x, y) }
            px[oy * ow + ox] = c
        }
        val bm = Bitmap.createBitmap(ow, oh, Bitmap.Config.RGB_565)
        bm.setPixels(px, 0, ow, 0, 0, ow, oh)
        if (integre == null || integreL != ow || integreH != oh) { integre = android.media.FaceDetector(ow, oh, 3); integreL = ow; integreH = oh }
        val faces = arrayOfNulls<android.media.FaceDetector.Face>(3)
        val n = integre!!.findFaces(bm, faces)
        bm.recycle()
        fin?.invoke("integre", n)
        var meilleur: android.media.FaceDetector.Face? = null
        for (i in 0 until n) { val fa = faces[i] ?: continue; if (fa.confidence() > 0.3f && (meilleur == null || fa.eyesDistance() > meilleur.eyesDistance())) meilleur = fa }
        val fa = meilleur ?: return
        val mid = android.graphics.PointF(); fa.getMidPoint(mid)
        val dist = fa.eyesDistance().toDouble()
        if (rendre) visage(mid.x / ow.toDouble(), (mid.y + 0.3 * dist) / oh, 2.2 * dist / ow)
    }

    /** Essai (adb) : passe une image synthétique dans les détecteurs pour vérifier qu'ils répondent sans plantage (sans caméra sur l'appareil virtuel). */
    fun essai() {
        val w = 640; val h = 480
        val data = ByteArray(w * h * 3 / 2) { 100 }
        try { detecteur = detecteur ?: creerDetecteur() } catch (e: Throwable) { }
        fun un(m: String) {
            mode = m; occupe = true
            analyser(data, w, h, 90, false) { qui, n -> Log.i("EntitiScene", "essai détecteur de visage : réponse du détecteur " + qui + ", " + n + " visage(s)") }
        }
        try { un("gms") } catch (e: Throwable) { Log.i("EntitiScene", "essai détecteur de visage : gms : " + e) }
        try { mode = "integre"; analyserIntegre(data, w, h, 90, false) { qui, n -> Log.i("EntitiScene", "essai détecteur de visage : réponse du détecteur " + qui + ", " + n + " visage(s)") } } catch (e: Throwable) { Log.i("EntitiScene", "essai détecteur de visage : intégré : " + e) }
        occupe = false
    }
}
