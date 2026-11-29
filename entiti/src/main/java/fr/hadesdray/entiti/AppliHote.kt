package fr.hadesdray.entiti

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** Qui reçoit le flux vidéo de l'appli : un lecteur local, ou une autre tablette par le réseau. */
interface AbonneVideo {
    fun offrir(p: PaquetVideo)
    fun fermer()
}

/** File d'attente bornée : si le lecteur est en retard, on jette les images différentielles et on attend la prochaine image complète. */
class FileVideo(private val capacite: Int) {
    private val q = ArrayBlockingQueue<PaquetVideo>(capacite)

    /** De 0 (vide) à 1 (pleine) : au-delà de 0,4 le réseau ou la tablette ne suit plus tout à fait, on baisse le débit avant de perdre des images. */
    fun remplissage(): Double = q.size.toDouble() / capacite
    @Volatile var attendreCle = true

    /** Faux : la file a débordé (le lecteur ou le réseau est en retard). */
    fun offrir(p: PaquetVideo): Boolean {
        if (p.type == FluxAppli.DELTA && attendreCle) return true
        if (p.type == FluxAppli.CLE) attendreCle = false
        if (q.offer(p)) return true
        val garde = ArrayList<PaquetVideo>()
        q.drainTo(garde)
        for (g in garde) if (g.type == FluxAppli.CONFIG || g.type == FluxAppli.DIM) q.offer(g)
        if (p.type == FluxAppli.CLE) { q.offer(p); attendreCle = false }
        else { if (p.type == FluxAppli.CONFIG || p.type == FluxAppli.DIM) q.offer(p); attendreCle = true }
        return false
    }

    fun prendre(ms: Long): PaquetVideo? = try { q.poll(ms, TimeUnit.MILLISECONDS) } catch (e: InterruptedException) { null }
    fun vider() { q.clear() }
}

/** Une tablette qui regarde l'appli : le flux lui est envoyé sur sa propre liaison (écriture sur un fil à part, un retard ne gêne personne). */
class AbonneReseau(private val s: Socket) : AbonneVideo {
    private val file = FileVideo(90)
    @Volatile private var vivant = true

    fun demarrer() { Thread({ ecrire() }, "appli-abonne").apply { isDaemon = true }.start() }

    override fun offrir(p: PaquetVideo) {
        if (!vivant) return
        if (!file.offrir(p)) { AppliHote.debordement(); AppliHote.demanderCle() }
        else if (file.remplissage() > 0.4) AppliHote.ralentir()
    }

    private fun ecrire() {
        try {
            val o = DataOutputStream(BufferedOutputStream(s.getOutputStream(), 1 shl 16))
            FluxAppli.ecrireEntete(o)
            while (vivant) {
                val p = file.prendre(2000) ?: PaquetVideo(FluxAppli.BATTEMENT, 0L, ByteArray(0))
                FluxAppli.ecrirePaquet(o, p)
            }
        } catch (e: Exception) {
        } finally { fermer() }
    }

    override fun fermer() {
        if (!vivant) return
        vivant = false
        try { s.close() } catch (e: Exception) { }
        AppliHote.retirer(this)
    }
}

/** Quelle activité d'Entiti est au premier plan sur cette tablette (le flux est mis en pause quand Entiti s'affiche lui-même). */
object PremierPlan {
    @Volatile var compte = 0
    @Volatile var activite: Activity? = null

    fun reprise(a: Activity) { compte++; activite = a; AppliHote.surPremierPlan() }
    fun pause(a: Activity) { compte = Math.max(0, compte - 1); if (activite === a) activite = null; AppliHote.surPremierPlan() }
}

/**
 * Tablette qui fait tourner l'appli : capture l'écran (MediaProjection), l'encode en H.264 (720p au plus), l'envoie aux autres tablettes
 * et rejoue sur elle les touchers venus du mur (service d'accessibilité). Une seule capture à la fois ; elle s'endort quand personne ne regarde.
 */
object AppliHote {
    private const val ETIQ = "MaisonMur"
    private val ui = Handler(Looper.getMainLooper())

    @Volatile var app: Context? = null
    @Volatile private var projection: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    @Volatile private var enc: MediaCodec? = null
    private var surface: Surface? = null
    @Volatile var taille = intArrayOf(0, 0)
        private set
    @Volatile var config: PaquetVideo? = null
        private set
    private val abonnes = CopyOnWriteArrayList<AbonneVideo>()
    private var niveauDebit = 0
    private var derniereAlerte = 0L
    private var dernierAbonne = 0L
    @Volatile private var suspendu = false
    @Volatile var fenCourante = -1
    @Volatile var pkgCourant = ""
    private var nomCourant = ""
    private var dernierCode = 0
    private var dernierData: Intent? = null
    private var demandeEnCours = false
    private val attente = ArrayList<(Boolean) -> Unit>()
    private var ecouteAffichage: DisplayManager.DisplayListener? = null
    private var dialogue: AlertDialog? = null
    @Volatile var paquets = 0L

    fun captureActive(): Boolean = projection != null
    fun nombreAbonnes(): Int = abonnes.size

    // ----- liaison avec le chef -----

    fun versChef(o: JSONObject) {
        val c = app ?: return
        val ch = Mur.chef
        if (ch != null) ui.post { ch.appliMessage(Mur.idAppareil(c), o) } else Mur.client?.envoyer(o)
    }

    /** Ordres du chef (ou de cette tablette si elle est le chef) : lister, lancer, geste, natif, arreter, proposer. */
    fun ordre(c: Context, o: JSONObject) {
        app = c.applicationContext
        try {
            when (o.optString("a")) {
                "lister" -> lister(c)
                "lancer" -> lancer(c, o.optString("pkg"), o.optString("nom"), o.optInt("fen", -1))
                "geste" -> geste(c, o)
                "natif" -> natif(c, o.optString("pkg"))
                "arreter" -> arreter(c, o.optBoolean("retour", false))
                "proposer" -> proposer(c, o.optString("pkg"), o.optString("nom"), o.optInt("fen", -1), o.optBoolean("auto", false))
            }
        } catch (e: Throwable) { Log.i(ETIQ, "appli ordre : $e") }
    }

    // ----- liste des applis installées -----

    private fun lister(c: Context) {
        Thread({
            val a = JSONArray()
            try {
                val pm = c.packageManager
                val l = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    .filter { it.activityInfo.packageName != c.packageName }
                    .map { Pair(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
                    .distinctBy { it.second }.sortedBy { it.first.lowercase() }
                for (p in l.take(300)) a.put(JSONObject().put("n", p.first).put("p", p.second))
            } catch (e: Throwable) { }
            versChef(JSONObject().put("t", "appli").put("a", "liste").put("l", a))
        }, "appli-liste").apply { isDaemon = true }.start()
    }

    // ----- lancer une appli : accord de capture, encodeur, appli au premier plan -----

    private fun lancer(c: Context, pkg: String, nom: String, fen: Int) {
        pkgCourant = pkg; nomCourant = nom; fenCourante = fen
        Journal.ajouter("Appli « $nom » lancée ici pour le mur")
        if (!EntitiAccessibilite.activee(c)) AppliGuide.accessibilite(false)
        assurerCapture(c) { ok ->
            if (!ok) return@assurerCapture
            if (!demarrerEncodeur()) {
                versChef(JSONObject().put("t", "appli").put("a", "refus").put("fen", fen).put("raison", "encodeur"))
                AppliGuide.message("Partage impossible", "Cette tablette n'arrive pas à fabriquer la vidéo de l'appli (codeur H.264 indisponible). L'appli n'est pas partagée.")
                return@assurerCapture
            }
            ouvrirAppli(c, pkg)
        }
    }

    private fun ouvrirAppli(c: Context, pkg: String) {
        val i = c.packageManager.getLaunchIntentForPackage(pkg)
        if (i == null) { Toast.makeText(c, "Cette appli n'est pas installée sur cette tablette.", Toast.LENGTH_LONG).show(); return }
        try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Throwable) { Log.i(ETIQ, "appli : lancement impossible $e") }
    }

    /** « Retour au plein écran natif » : l'appli passe devant sur cette tablette, la fenêtre du mur est fermée par le chef. */
    private fun natif(c: Context, pkg: String) {
        val i = c.packageManager.getLaunchIntentForPackage(pkg.ifEmpty { pkgCourant }) ?: return
        Log.i(ETIQ, "appli : plein écran natif")
        Mur.ouvrirDepuisFond(c, i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** La fenêtre est fermée ou l'appli a été ouverte ailleurs : plus de flux ; avec « retour », Entiti reprend l'écran de cette tablette. */
    private fun arreter(c: Context, retour: Boolean) {
        Log.i(ETIQ, "appli : partage arrêté" + (if (retour) " (retour à Entiti)" else ""))
        fenCourante = -1
        if (retour) Mur.ouvrirDepuisFond(c, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    // ----- accord de capture (une fois, gardé tant que le système le permet) -----

    private fun assurerCapture(c: Context, fin: (Boolean) -> Unit) {
        if (projection != null) { fin(true); return }
        synchronized(attente) { attente.add(fin) }
        if (demandeEnCours) return
        demandeEnCours = true
        val data = dernierData
        if (Build.VERSION.SDK_INT < 34 && data != null) { CaptureService.demarrer(c, dernierCode, data, true); return }
        demanderAccord(c)
    }

    private fun demanderAccord(c: Context) {
        try { c.startActivity(Intent(c, CaptureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (e: Throwable) { captureRefusee("ouverture impossible") }
    }

    /** Le jeton gardé ne marche plus (ou Android 14 et plus) : on demande l'accord à l'utilisateur. */
    fun jetonInutilisable() { dernierData = null; demanderAccord(app ?: return) }

    fun projectionPrete(c: Context, mp: MediaProjection, code: Int, data: Intent) {
        app = c.applicationContext
        projection = mp; dernierCode = code; dernierData = data
        try {
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { ui.post { projectionArretee() } }
            }, ui)
        } catch (e: Throwable) { }
        try {
            val dm = c.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val l = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(id: Int) {}
                override fun onDisplayRemoved(id: Int) {}
                override fun onDisplayChanged(id: Int) { if (id == 0) ui.post { verifierTaille() } }
            }
            ecouteAffichage = l
            dm.registerDisplayListener(l, ui)
        } catch (e: Throwable) { }
        c.getSharedPreferences("entiti", Context.MODE_PRIVATE).edit().putBoolean("appli_accord", true).apply()
        Log.i(ETIQ, "appli : accord de capture reçu")
        demandeEnCours = false
        val l = synchronized(attente) { val x = ArrayList(attente); attente.clear(); x }
        for (f in l) try { f(true) } catch (e: Throwable) { }
        ui.postDelayed(veilleAbonnes, 5000)
    }

    fun captureRefusee(raison: String) {
        Log.i(ETIQ, "appli : accord de capture refusé ($raison)")
        demandeEnCours = false
        val l = synchronized(attente) { val x = ArrayList(attente); attente.clear(); x }
        for (f in l) try { f(false) } catch (e: Throwable) { }
        versChef(JSONObject().put("t", "appli").put("a", "refus").put("fen", fenCourante).put("raison", "accord"))
        AppliGuide.message("Partage refusé",
            "Android n'a pas reçu ton accord pour montrer l'écran de cette tablette aux autres. Rien n'est partagé.\n\nPour réessayer : touche de nouveau l'appli à lancer, puis « Commencer maintenant » dans la fenêtre d'Android.")
    }

    private fun projectionArretee() {
        Log.i(ETIQ, "appli : capture arrêtée par Android ou par l'utilisateur")
        arreterEncodeur()
        try { vd?.release() } catch (e: Throwable) { }
        vd = null
        projection = null; dernierData = null
        try { ecouteAffichage?.let { (app?.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(it) } } catch (e: Throwable) { }
        ecouteAffichage = null
        app?.let { CaptureService.arreter(it) }
        if (fenCourante >= 0) versChef(JSONObject().put("t", "appli").put("a", "refus").put("fen", fenCourante).put("raison", "arret"))
    }

    /** Arrêt volontaire du partage (Réglages) : la capture est rendue au système. */
    fun arreterCapture() { ui.post { try { projection?.stop() } catch (e: Throwable) { } ; projectionArretee() } }

    // ----- encodeur -----

    @Synchronized private fun demarrerEncodeur(): Boolean {
        val mp = projection ?: return false
        if (enc != null) return true
        val c = app ?: return false
        val t = Mur.tailleReelle(c, false)
        val d = CaptureCalc.taille(t.first, t.second)
        var codec: MediaCodec? = null
        var surf: Surface? = null
        for (variante in 0..2) {
            var k: MediaCodec? = null
            try {
                val f = MediaFormat.createVideoFormat("video/avc", d[0], d[1])
                f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                f.setInteger(MediaFormat.KEY_BIT_RATE, CaptureCalc.debit(d[0], d[1], niveauDebit))
                f.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                if (variante < 2) f.setInteger(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 500000)
                if (variante == 0) {
                    f.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                    f.setInteger(MediaFormat.KEY_PRIORITY, 0)
                    if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                k = MediaCodec.createEncoderByType("video/avc")
                k.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                surf = k.createInputSurface()
                k.start()
                codec = k
                Log.i(ETIQ, "appli : encodeur prêt " + d[0] + "x" + d[1] + " (variante " + variante + ")")
                break
            } catch (e: Throwable) {
                Log.i(ETIQ, "appli : encodeur variante $variante refusée : $e")
                try { k?.release() } catch (x: Throwable) { }
                surf = null
            }
        }
        if (codec == null || surf == null) return false
        try {
            val dpi = c.resources.displayMetrics.densityDpi
            val v = vd
            if (v == null) vd = mp.createVirtualDisplay("entiti-appli", d[0], d[1], dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surf, null, ui)
            else { v.resize(d[0], d[1], dpi); v.surface = surf }
        } catch (e: Throwable) {
            Log.i(ETIQ, "appli : écran virtuel impossible : $e")
            try { codec.release() } catch (x: Throwable) { }
            try { surf.release() } catch (x: Throwable) { }
            if (e is SecurityException || e is IllegalStateException) { try { vd?.release() } catch (x: Throwable) { }; vd = null; ui.post { projectionArretee() } }
            return false
        }
        surface = surf
        taille = d
        config = null
        enc = codec
        suspendu = PremierPlan.compte > 0
        if (suspendu) try { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_SUSPEND, 1) }) } catch (e: Throwable) { }
        dernierAbonne = System.currentTimeMillis()
        val k2 = codec
        Thread({ boucleEncodeur(k2) }, "appli-encodeur").apply { isDaemon = true }.start()
        diffuserForce(FluxAppli.paquetDim(d[0], d[1]))
        versChef(JSONObject().put("t", "appli").put("a", "dim").put("fen", fenCourante).put("w", d[0]).put("h", d[1]))
        return true
    }

    private fun boucleEncodeur(k: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (enc === k) {
            val i = try { k.dequeueOutputBuffer(info, 200000) } catch (e: Throwable) { break }
            if (i < 0) continue
            try {
                val b = k.getOutputBuffer(i)
                if (b != null && info.size > 0) {
                    val d = ByteArray(info.size)
                    b.position(info.offset); b.limit(info.offset + info.size); b.get(d)
                    val type = if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) FluxAppli.CONFIG
                        else if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) FluxAppli.CLE else FluxAppli.DELTA
                    diffuser(PaquetVideo(type, info.presentationTimeUs, d))
                }
            } catch (e: Throwable) {
            } finally { try { k.releaseOutputBuffer(i, false) } catch (e: Throwable) { } }
        }
        if (enc === k) ui.post { if (enc === k) { Log.i(ETIQ, "appli : encodeur interrompu, relance"); redemarrer() } }
    }

    private fun diffuser(p: PaquetVideo) {
        if (p.type == FluxAppli.CONFIG) config = p
        else if (suspendu) return
        paquets++
        for (a in abonnes) try { a.offrir(p) } catch (e: Throwable) { }
    }

    private fun diffuserForce(p: PaquetVideo) { for (a in abonnes) try { a.offrir(p) } catch (e: Throwable) { } }

    @Synchronized private fun arreterEncodeur() {
        val k = enc ?: return
        enc = null
        try { vd?.surface = null } catch (e: Throwable) { }
        try { k.stop() } catch (e: Throwable) { }
        try { k.release() } catch (e: Throwable) { }
        try { surface?.release() } catch (e: Throwable) { }
        surface = null
        config = null
        Log.i(ETIQ, "appli : encodeur arrêté (personne ne regarde)")
    }

    private fun redemarrer() { arreterEncodeur(); if (abonnes.isNotEmpty()) demarrerEncodeur() }

    private fun verifierTaille() {
        val c = app ?: return
        if (enc == null) return
        val t = Mur.tailleReelle(c, false)
        val d = CaptureCalc.taille(t.first, t.second)
        if (!d.contentEquals(taille)) { Log.i(ETIQ, "appli : écran tourné, nouvelle taille " + d[0] + "x" + d[1]); redemarrer() }
    }

    fun demanderCle() {
        try { enc?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) } catch (e: Throwable) { }
    }

    private var derniereBaisse = 0L

    /** Une file commence à se remplir : le débit baisse d'un cran (au plus un cran toutes les 2,5 s) avant que des images soient perdues. */
    fun ralentir() {
        val now = System.currentTimeMillis()
        if (now - derniereBaisse < 2500) return
        derniereBaisse = now
        if (niveauDebit < 3) Log.i(ETIQ, "appli : file qui se remplit, débit réduit (niveau " + (niveauDebit + 1) + ")")
        debordement()
    }

    fun debordement() { derniereAlerte = System.currentTimeMillis(); if (niveauDebit < 3) { niveauDebit++; appliquerDebit() } }

    private fun appliquerDebit() {
        val d = taille
        try { enc?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, CaptureCalc.debit(d[0], d[1], niveauDebit)) }) } catch (e: Throwable) { }
    }

    /** Toutes les 5 s : l'encodeur s'endort quand personne ne regarde, le débit remonte quand le réseau va mieux. */
    private val veilleAbonnes = object : Runnable {
        override fun run() {
            if (projection == null) return
            val now = System.currentTimeMillis()
            if (abonnes.isNotEmpty()) dernierAbonne = now
            else if (enc != null && now - dernierAbonne > 20000) arreterEncodeur()
            if (niveauDebit > 0 && now - derniereAlerte > 20000) { niveauDebit--; derniereAlerte = now; appliquerDebit() }
            ui.postDelayed(this, 5000)
        }
    }

    // ----- abonnés -----

    fun ajouterAbonne(a: AbonneVideo) {
        abonnes.add(a)
        dernierAbonne = System.currentTimeMillis()
        val d = taille
        if (enc != null && d[0] > 0) a.offrir(FluxAppli.paquetDim(d[0], d[1]))
        config?.let { a.offrir(it) }
        ui.post { if (projection != null && fenCourante >= 0) { demarrerEncodeur(); demanderCle() } }
    }

    fun retirer(a: AbonneVideo) { abonnes.remove(a) }

    /** Une autre tablette vient demander le flux sur la liaison d'Entiti (voir MurServeur). */
    fun prendre(s: Socket) {
        try {
            s.tcpNoDelay = true
            s.soTimeout = 0
            val a = AbonneReseau(s)
            a.demarrer()
            ajouterAbonne(a)
            Log.i(ETIQ, "appli : une tablette regarde (" + abonnes.size + " en tout)")
        } catch (e: Throwable) { try { s.close() } catch (x: Throwable) { } }
    }

    // ----- premier plan : pas de capture quand Entiti s'affiche lui-même (on se verrait dans un miroir) -----

    private val verifPlan = Runnable {
        val s = PremierPlan.compte > 0
        if (s != suspendu) {
            suspendu = s
            try { enc?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_SUSPEND, if (s) 1 else 0) }) } catch (e: Throwable) { }
            if (!s) demanderCle()
            Log.i(ETIQ, if (s) "appli : flux en pause (Entiti est devant)" else "appli : flux repris (l'appli est devant)")
        }
    }

    fun surPremierPlan() {
        ui.removeCallbacks(verifPlan)
        ui.postDelayed(verifPlan, if (PremierPlan.compte > 0) 0L else 350L)
    }

    // ----- toucher rejoué -----

    private fun geste(c: Context, o: JSONObject) {
        val arr = o.optJSONArray("p") ?: return
        val pts = ArrayList<PointGeste>()
        for (i in 0 until arr.length()) { val a = arr.getJSONArray(i); pts.add(PointGeste(a.getDouble(0), a.getDouble(1), a.getLong(2))) }
        val g = GesteAppli.resumer(pts) ?: return
        val ac = EntitiAccessibilite.instance
        if (ac == null) {
            Log.i(ETIQ, "appli : toucher ignoré, l'accessibilité d'Entiti n'est pas activée")
            AppliGuide.accessibilite(true)
            return
        }
        var delai = 0L
        // Entiti est devant : l'appli doit d'abord repasser devant, sinon le toucher tomberait sur le mur lui-même
        if (PremierPlan.compte > 0 && pkgCourant.isNotEmpty()) { natif(c, pkgCourant); delai = 900L }
        val t = Mur.tailleReelle(c, false)
        ui.postDelayed({ ac.rejouer(g, t.first, t.second) }, delai)
    }

    // ----- proposition « Ouvrir l'appli ici » -----

    private fun proposer(c: Context, pkg: String, nom: String, fen: Int, auto: Boolean = false) {
        val i0 = c.packageManager.getLaunchIntentForPackage(pkg)
        if (i0 == null) { Log.i(ETIQ, "appli : $pkg non installée ici, la fenêtre reste diffusée"); return }
        if (auto) {
            Log.i(ETIQ, "appli : double toucher, $nom ouverte en natif ici")
            try { c.startActivity(i0.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Throwable) { }
            versChef(JSONObject().put("t", "appli").put("a", "ici").put("fen", fen))
            return
        }
        val a = PremierPlan.activite
        if (a == null || a.isFinishing) return
        Log.i(ETIQ, "appli : proposition « Ouvrir l'appli ici » pour $nom")
        dialogue?.dismiss()
        dialogue = AlertDialog.Builder(a).setTitle("Ouvrir « $nom » ici ?")
            .setMessage("L'appli tournera directement sur cette tablette, en plein écran, sans passer par la fenêtre du mur.")
            .setPositiveButton("Ouvrir ici") { _, _ ->
                val i = c.packageManager.getLaunchIntentForPackage(pkg)
                if (i != null) try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Throwable) { }
                versChef(JSONObject().put("t", "appli").put("a", "ici").put("fen", fen))
            }
            .setNegativeButton("Non, la laisser dans le mur", null).create().also { it.show(); ZoneAbimee.cadrer(a, it) }
    }
}

/** Fenêtres d'explication en français : accord de capture refusé, activation de l'accessibilité. */
object AppliGuide {
    private val ui = Handler(Looper.getMainLooper())
    private var derniere = 0L

    fun message(titre: String, texte: String) {
        ui.post {
            val a = PremierPlan.activite
            if (a == null || a.isFinishing) { AppliHote.app?.let { Toast.makeText(it, titre + " : " + texte.substringBefore("\n"), Toast.LENGTH_LONG).show() }; return@post }
            AlertDialog.Builder(a).setTitle(titre).setMessage(texte).setPositiveButton("OK", null).create().also { it.show(); ZoneAbimee.cadrer(a, it) }
        }
    }

    /** Écran clair pour activer le service d'accessibilité (une seule fois) ; `urgent` : un toucher vient d'arriver et n'a pas pu être rejoué. */
    fun accessibilite(urgent: Boolean) {
        ui.post {
            val a = PremierPlan.activite ?: return@post
            if (a.isFinishing || EntitiAccessibilite.activee(a)) return@post
            val now = System.currentTimeMillis()
            if (now - derniere < 120000L) return@post
            derniere = now
            val restreint = if (Build.VERSION.SDK_INT >= 33) "\n\nSi l'interrupteur est grisé (Android 13 ou plus) : ouvre « Infos sur l'appli » d'Entiti, touche les trois points en haut à droite, puis « Autoriser les paramètres restreints »." else ""
            AlertDialog.Builder(a).setTitle("Pour toucher l'appli depuis les autres tablettes")
                .setMessage("Entiti a besoin d'une autorisation pour rejouer sur cette tablette les touchers faits sur les autres tablettes.\n\n1. Touche « Ouvrir les réglages ».\n2. Touche « Entiti » dans la liste (parfois sous « Applications installées » ou « Services téléchargés »).\n3. Mets l'interrupteur sur « Activé », puis touche « OK ».\n4. Reviens dans Entiti avec la flèche de retour.\n\nTu ne fais cela qu'une seule fois." + restreint)
                .setPositiveButton("Ouvrir les réglages") { _, _ ->
                    try { a.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Throwable) { Toast.makeText(a, "Réglage indisponible sur cette tablette.", Toast.LENGTH_LONG).show() }
                }
                .setNegativeButton("Plus tard", null).create().also { it.show(); ZoneAbimee.cadrer(a, it) }
        }
    }
}
