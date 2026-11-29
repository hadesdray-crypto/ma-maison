package fr.hadesdray.entiti

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log

/** Page invisible : montre la fenêtre d'accord d'Android (« Commencer maintenant ») une seule fois. */
class CaptureActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        try {
            val m = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val i = if (Build.VERSION.SDK_INT >= 34) m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) else m.createScreenCaptureIntent()
            @Suppress("DEPRECATION")
            startActivityForResult(i, 77)
        } catch (e: Throwable) { AppliHote.captureRefusee("fenêtre d'accord indisponible : $e"); finish() }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (res == RESULT_OK && data != null) CaptureService.demarrer(this, res, data, false)
        else AppliHote.captureRefusee("refusé")
        finish()
    }
}

/** Service au premier plan qui garde l'accord de capture tant que le partage d'appli est possible. */
class CaptureService : Service() {
    companion object {
        fun demarrer(c: Context, code: Int, data: Intent, reutilisation: Boolean) {
            val i = Intent(c, CaptureService::class.java).putExtra("code", code).putExtra("data", data).putExtra("reuse", reutilisation)
            try { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i) } catch (e: Throwable) { AppliHote.captureRefusee("service : $e") }
        }
        fun arreter(c: Context) { try { c.stopService(Intent(c, CaptureService::class.java)) } catch (e: Throwable) { } }
    }

    override fun onBind(i: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val n: Notification = if (Build.VERSION.SDK_INT >= 26) {
            val m = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            m.createNotificationChannel(NotificationChannel("partage", "Partage d'une appli sur le mur", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "partage").setContentTitle("Entiti").setContentText("Une appli de cette tablette est montrée sur le mur").setSmallIcon(R.mipmap.ic_launcher).build()
        } else Notification.Builder(this).setContentTitle("Entiti").setContentText("Une appli de cette tablette est montrée sur le mur").setSmallIcon(R.mipmap.ic_launcher).build()
        try { if (Build.VERSION.SDK_INT >= 29) startForeground(9, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(9, n) }
        catch (e: Throwable) { Log.i("MaisonMur", "appli : service au premier plan refusé $e"); AppliHote.captureRefusee("service"); stopSelf(); return START_NOT_STICKY }
        val code = i?.getIntExtra("code", 0) ?: 0
        val data = i?.getParcelableExtra<Intent>("data")
        val reuse = i?.getBooleanExtra("reuse", false) ?: false
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        try {
            val m = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = m.getMediaProjection(code, data)
            if (mp == null) throw IllegalStateException("projection nulle")
            AppliHote.projectionPrete(this, mp, code, data)
        } catch (e: Throwable) {
            Log.i("MaisonMur", "appli : projection impossible $e")
            stopSelf()
            if (reuse) AppliHote.jetonInutilisable() else AppliHote.captureRefusee("projection")
        }
        return START_NOT_STICKY
    }
}
