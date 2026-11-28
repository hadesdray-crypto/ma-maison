package fr.hadesdray.mamaison

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Vérification des mises à jour en arrière-plan, appli fermée (toutes les 6 heures environ, quand il y a du réseau).
 * Quand une nouvelle version existe, une notification propose de la voir ; elle reste aussi affichée sur l'accueil.
 * Marche sur téléphone, tablettes et télé : si les notifications ne s'affichent pas, le bandeau de l'accueil suffit.
 */
class MajJob : JobService() {

    companion object {
        private const val ID_JOB = 4711
        private const val CANAL = "mises_a_jour"

        fun programmer(c: Context) {
            try {
                val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
                if (js.allPendingJobs.any { it.id == ID_JOB }) return
                val b = JobInfo.Builder(ID_JOB, ComponentName(c, MajJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(6L * 3600 * 1000)
                    .setPersisted(true)
                js.schedule(b.build())
            } catch (e: Throwable) { }
        }

        fun notifier(c: Context, nom: String, code: Int) {
            try {
                val prefs = c.getSharedPreferences("maison", Context.MODE_PRIVATE)
                if (prefs.getInt("maj_notifiee", 0) >= code) return
                val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CANAL, "Mises à jour de Ma Maison", NotificationManager.IMPORTANCE_DEFAULT))
                val i = Intent(c, MainActivity::class.java).putExtra("maj", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                val pi = PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, CANAL) else @Suppress("DEPRECATION") Notification.Builder(c)
                b.setSmallIcon(android.graphics.drawable.Icon.createWithResource(c, R.mipmap.ic_launcher))
                    .setContentTitle("Ma Maison $nom est disponible")
                    .setContentText("Touche ici pour voir ce qui change et mettre à jour.")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                nm.notify(ID_JOB, b.build())
                prefs.edit().putInt("maj_notifiee", code).apply()
            } catch (e: Throwable) { }
        }
    }

    override fun onStartJob(p: JobParameters): Boolean {
        Thread {
            try {
                val r = MiseAJour.controlerEnFond(applicationContext)
                if (r != null) notifier(applicationContext, r.optString("nom"), r.optInt("code"))
            } catch (e: Throwable) { }
            jobFinished(p, false)
        }.start()
        return true
    }

    override fun onStopJob(p: JobParameters): Boolean = true
}
