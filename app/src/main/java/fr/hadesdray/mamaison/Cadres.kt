package fr.hadesdray.mamaison

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** Petits cadres de l'écran d'accueil du téléphone, aux couleurs et aux images du style choisi. */
object Cadres {
    const val A_ALLUMER = "fr.hadesdray.mamaison.CADRE_ALLUMER"
    const val A_AMBIANCE = "fr.hadesdray.mamaison.CADRE_AMBIANCE"
    const val A_ACTUALISER = "fr.hadesdray.mamaison.CADRE_ACTUALISER"

    private fun prefs(c: Context) = c.getSharedPreferences("maison", Context.MODE_PRIVATE)

    private fun rendre(d: Drawable, w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, w, h)
        d.draw(Canvas(b))
        return b
    }

    /** Fond du cadre : tuile du style, sinon rectangle arrondi aux couleurs du style. */
    private fun fond(c: Context, th: Theme, w: Int, h: Int): Bitmap {
        val im = th.images
        val bm = if (im == null) null else Visuels.image(c, th, "e_tuile_moyenne")
        if (bm != null && im != null) return rendre(Etire(bm, im.margeTuile, 34f / im.margeTuile), w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = th.carte
        cv.drawRoundRect(RectF(2f, 2f, w - 2f, h - 2f), 36f, 36f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 4f
        p.color = th.accent
        cv.drawRoundRect(RectF(2f, 2f, w - 2f, h - 2f), 36f, 36f, p)
        return b
    }

    private fun bouton(c: Context, th: Theme, w: Int, h: Int): Bitmap {
        val im = th.images
        val bm = if (im == null) null else Visuels.image(c, th, im.boutonPrincipal)
        if (bm != null) {
            val m = (bm.height * 0.42f).toInt()
            return rendre(Etire(bm, m, 0, m, 0, h.toFloat() / bm.height), w, h)
        }
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = th.accent
        Canvas(b).drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), h / 2f, h / 2f, p)
        return b
    }

    private fun voyant(c: Context, th: Theme, etat: Int): Bitmap {
        val nom = "e_voyant_" + when (etat) { 1 -> "vert"; 0 -> "rouge"; else -> "gris" }
        val bm = if (th.images == null) null else Visuels.image(c, th, nom)
        if (bm != null) return Bitmap.createScaledBitmap(bm, 56, 56, true)
        val b = Bitmap.createBitmap(56, 56, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = when (etat) { 1 -> Color.parseColor("#6FCF97"); 0 -> Color.parseColor("#EB5757"); else -> Color.parseColor("#9AA4B5") }
        Canvas(b).drawCircle(28f, 28f, 24f, p)
        return b
    }

    private fun ouvrirAppli(c: Context): PendingIntent =
        PendingIntent.getActivity(c, 10, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun action(c: Context, a: String, code: Int): PendingIntent =
        PendingIntent.getBroadcast(c, code, Intent(c, CadreActions::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Cadre des PC : voyants du PC fixe et du PC portable, bouton « Allumer le PC fixe ». */
    fun vuePc(c: Context, pcs: List<Passerelle.Pc>): RemoteViews {
        val th = Habillage.theme(c)
        val v = RemoteViews(c.packageName, R.layout.cadre_pc)
        v.setImageViewBitmap(R.id.fond, fond(c, th, 560, 300))
        v.setTextColor(R.id.titre, th.accent)
        v.setTextColor(R.id.maj, th.gris)
        v.setTextViewText(R.id.maj, SimpleDateFormat("HH:mm", Locale.FRANCE).format(Date()))
        val reveilJusqua = prefs(c).getLong("reveil_fixe_jusqua", 0)
        var fixeAllume = false
        val lignes = listOf("fixe" to Triple(R.id.voyant1, R.id.nom1, R.id.etat1), "rog" to Triple(R.id.voyant2, R.id.nom2, R.id.etat2))
        for ((slot, ids) in lignes) {
            val pc = pcs.firstOrNull { Autos.slotPc(it.nom) == slot }
            val etat = if (pc == null) -1 else if (pc.connecte) 1 else 0
            if (slot == "fixe" && etat == 1) fixeAllume = true
            val reveil = slot == "fixe" && etat != 1 && System.currentTimeMillis() < reveilJusqua
            v.setImageViewBitmap(ids.first, voyant(c, th, if (reveil) -1 else etat))
            v.setTextViewText(ids.second, Autos.nomSlot(slot))
            v.setTextColor(ids.second, th.texte)
            v.setTextViewText(ids.third, if (reveil) "réveil…" else when (etat) { 1 -> "allumé"; 0 -> "éteint"; else -> "pas encore vu" })
            v.setTextColor(ids.third, th.gris)
        }
        v.setImageViewBitmap(R.id.bouton_fond, bouton(c, th, 480, 96))
        v.setTextViewText(R.id.bouton_texte, if (fixeAllume) "PC fixe allumé" else "Allumer le PC fixe")
        v.setTextColor(R.id.bouton_texte, if (th.images != null) Color.parseColor(th.images.texteBoutonPrincipal) else th.texteBouton)
        v.setOnClickPendingIntent(R.id.bouton, action(c, if (fixeAllume) A_ACTUALISER else A_ALLUMER, 1))
        v.setOnClickPendingIntent(R.id.titre, ouvrirAppli(c))
        v.setOnClickPendingIntent(R.id.maj, action(c, A_ACTUALISER, 2))
        return v
    }

    /** Cadre ambiance : un toucher lance l'ambiance choisie. */
    fun vueAmbiance(c: Context): RemoteViews {
        val th = Habillage.theme(c)
        val p = prefs(c)
        val nom = p.getString("cadre_ambiance_nom", "") ?: ""
        val v = RemoteViews(c.packageName, R.layout.cadre_ambiance)
        v.setImageViewBitmap(R.id.fond, fond(c, th, 560, 200))
        Visuels.icone(c, th, "ambiances")?.let { v.setImageViewBitmap(R.id.icone, Bitmap.createScaledBitmap(it, 120, 120, true)) }
        v.setTextColor(R.id.titre, th.accent)
        v.setTextColor(R.id.nom, th.texte)
        v.setTextViewText(R.id.nom, if (nom.isEmpty()) "Choisis l'ambiance dans Ma Maison" else "Toucher pour lancer : $nom")
        v.setOnClickPendingIntent(R.id.racine, if (nom.isEmpty()) ouvrirAppli(c) else action(c, A_AMBIANCE, 3))
        return v
    }

    /** Met à jour tous les cadres posés. Hors du fil de l'écran. */
    fun majTous(c: Context, pcsConnus: List<Passerelle.Pc>? = null) {
        try {
            val am = AppWidgetManager.getInstance(c)
            val idsPc = am.getAppWidgetIds(ComponentName(c, CadrePc::class.java))
            val idsAmb = am.getAppWidgetIds(ComponentName(c, CadreAmbiance::class.java))
            if (idsPc.isNotEmpty()) {
                val pcs = pcsConnus ?: Passerelle(c).rapide()
                val v = vuePc(c, pcs)
                for (id in idsPc) am.updateAppWidget(id, v)
            }
            if (idsAmb.isNotEmpty()) {
                val v = vueAmbiance(c)
                for (id in idsAmb) am.updateAppWidget(id, v)
            }
        } catch (e: Throwable) { }
    }

    /** Remet à jour les cadres dans une minute puis dans deux minutes et demie (le temps que le PC démarre). */
    fun programmerSuivi(c: Context) {
        try {
            val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            js.schedule(JobInfo.Builder(4712, ComponentName(c, CadreJob::class.java)).setMinimumLatency(60_000).setOverrideDeadline(90_000).build())
            js.schedule(JobInfo.Builder(4713, ComponentName(c, CadreJob::class.java)).setMinimumLatency(150_000).setOverrideDeadline(180_000).build())
        } catch (e: Throwable) { }
    }
}

class CadrePc : AppWidgetProvider() {
    override fun onUpdate(c: Context, am: AppWidgetManager, ids: IntArray) {
        val pr = goAsync()
        thread { try { Cadres.majTous(c) } finally { pr.finish() } }
    }
}

class CadreAmbiance : AppWidgetProvider() {
    override fun onUpdate(c: Context, am: AppWidgetManager, ids: IntArray) {
        val pr = goAsync()
        thread { try { Cadres.majTous(c) } finally { pr.finish() } }
    }
}

class CadreJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        thread { try { Cadres.majTous(applicationContext) } finally { jobFinished(p, false) } }
        return true
    }
    override fun onStopJob(p: JobParameters): Boolean = false
}

/** Touchers sur les boutons des cadres. */
class CadreActions : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val pr = goAsync()
        val ui = Handler(Looper.getMainLooper())
        fun dire(t: String) { ui.post { Toast.makeText(c, t, Toast.LENGTH_LONG).show() } }
        thread {
            try {
                val p = c.getSharedPreferences("maison", Context.MODE_PRIVATE)
                when (i.action) {
                    Cadres.A_ALLUMER -> {
                        val ok = Actions.reveiller(c, Passerelle(c), "fixe")
                        if (ok) {
                            p.edit().putLong("reveil_fixe_jusqua", System.currentTimeMillis() + 150_000).apply()
                            Cadres.programmerSuivi(c)
                            dire("Signal de réveil envoyé au PC fixe : attends environ une minute.")
                        } else dire("Réveil impossible : ouvre Ma Maison une fois avec le PC allumé, pour qu'elle retienne son adresse.")
                    }
                    Cadres.A_AMBIANCE -> {
                        val id = p.getString("cadre_ambiance_id", "") ?: ""
                        val pilote = PiloteMaison(c)
                        val a = pilote.appareils()?.firstOrNull { it.id == id }
                        dire(if (a != null && pilote.agir(a, null)) "Ambiance lancée : " + a.nom else "L'ambiance n'a pas répondu.")
                    }
                }
                Cadres.majTous(c)
            } finally { pr.finish() }
        }
    }
}
