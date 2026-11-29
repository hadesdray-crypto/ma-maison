package fr.hadesdray.entiti

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder

/**
 * Garde la liaison du mur d'écrans vivante même quand Ma Maison (ou une autre appli) est au premier plan :
 * chef ou écran en plus, Entiti reste relié aux autres tablettes (service discret, notification silencieuse).
 */
class LiaisonService : Service() {
    companion object {
        private const val CANAL = "liaison"
        @Volatile var vivant = false

        /** Démarre le service si cette tablette a un rôle dans le mur, l'arrête sinon. */
        fun synchroniser(c: Context) {
            val app = c.applicationContext
            val i = Intent(app, LiaisonService::class.java)
            try {
                Mur.migrer(app)
                if (Mur.role(app).isEmpty()) app.stopService(i)
                else if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i) else app.startService(i)
            } catch (e: Throwable) { }
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onDestroy() { vivant = false; Verrous.rendre(this); Diagnostic.arreter(); AutoMaj.arreter(); Autotest.arreter(); super.onDestroy() }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        Mur.migrer(applicationContext)
        if (Mur.role(this).isEmpty()) { stopSelf(); return START_NOT_STICKY }
        Mur.demarrer(applicationContext)
        Verrous.prendre(applicationContext)
        Diagnostic.demarrer(applicationContext)
        AutoMaj.demarrer(applicationContext)
        Autotest.demarrer(applicationContext)
        vivant = true
        val role = if (Mur.chef != null) "chef du mur d'écrans" else "écran en plus"
        val n: Notification = if (Build.VERSION.SDK_INT >= 26) {
            val m = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            m.createNotificationChannel(NotificationChannel(CANAL, "Liaison du mur d'écrans", NotificationManager.IMPORTANCE_MIN))
            Notification.Builder(this, CANAL).setContentTitle("Entiti").setContentText("Relié aux tablettes : $role").setSmallIcon(R.mipmap.ic_launcher).build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setContentTitle("Entiti").setContentText("Relié aux tablettes : $role").setSmallIcon(R.mipmap.ic_launcher).setPriority(Notification.PRIORITY_MIN).build()
        }
        try { startForeground(7, n) } catch (e: Throwable) { }
        return START_STICKY
    }
}
