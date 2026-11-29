package fr.hadesdray.entiti

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import org.json.JSONObject

/**
 * Suivi de la tête par la caméra frontale d'une tablette : la détection de visage (ML Kit, modèle intégré à l'appli, sans réseau)
 * donne la position du spectateur ; elle est envoyée au chef une dizaine de fois par seconde. Sans caméra ou sans ML Kit : pas de suivi,
 * le décor reste dessiné pour un spectateur placé en face du centre du mur.
 */
class TeteCamera(private val ctx: Context, private val moteur: MurMoteur) {
    private var camera: Camera? = null
    private var texture: SurfaceTexture? = null
    private var detecteur: Any? = null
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
            detecteur = creerDetecteur() ?: run { Log.i("EntitiScene", "suivi de la tête : détection de visage indisponible"); return false }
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
        detecteur = null
    }

    private fun creerDetecteur(): Any? = try {
        val o = com.google.mlkit.vision.face.FaceDetectorOptions.Builder()
            .setPerformanceMode(com.google.mlkit.vision.face.FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.1f).build()
        com.google.mlkit.vision.face.FaceDetection.getClient(o)
    } catch (e: Throwable) { null }

    private fun image(data: ByteArray, cam: Camera) {
        val now = System.currentTimeMillis()
        if (!actif || occupe || now - dernier < 100) return
        dernier = now
        val d = detecteur as? com.google.mlkit.vision.face.FaceDetector ?: return
        occupe = true
        try {
            val img = com.google.mlkit.vision.common.InputImage.fromByteArray(data.clone(), largeurPrev, hauteurPrev, rotation, com.google.mlkit.vision.common.InputImage.IMAGE_FORMAT_NV21)
            d.process(img).addOnSuccessListener { faces ->
                occupe = false
                val f = faces.maxByOrNull { it.boundingBox.width() } ?: return@addOnSuccessListener
                val droit = rotation == 90 || rotation == 270
                val iw = (if (droit) hauteurPrev else largeurPrev).toDouble(); val ih = (if (droit) largeurPrev else hauteurPrev).toDouble()
                val b = f.boundingBox
                // image redressée, non retournée : la droite du spectateur est à gauche dans l'image ; le haut est en haut
                val dxImage = ((b.exactCenterX() / iw) - 0.5) * 2; val dyHaut = -((b.exactCenterY() / ih) - 0.5) * 2
                val moi = moteur.moi() ?: return@addOnSuccessListener
                val cam3 = MurGeo.versMur(moi, moi.wPx / 2.0, 0.0)
                val oeil = HublotGeo.oeilDepuisVisage(-dxImage, dyHaut, b.width() / iw, 62.0, cam3[0], -cam3[1])
                val m = JSONObject().put("t", "hub").put("a", "tete").put("x", oeil[0]).put("y", oeil[1]).put("z", oeil[2])
                val ch = Mur.chef
                if (ch != null) ch.hubClient(ch.monId, m) else Mur.client?.envoyer(m)
            }.addOnFailureListener { occupe = false }
        } catch (e: Throwable) { occupe = false }
    }
}
