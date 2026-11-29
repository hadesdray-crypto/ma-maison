package fr.hadesdray.entiti

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Entiti 1.7.0 : « le chef calcule, les tablettes affichent ».
 *
 * Le chef dessine tout le mur HORS ÉCRAN : pour chaque tablette (terminal) il crée un écran virtuel de la taille réelle de cette tablette,
 * y affiche la vue complète du mur telle que cette tablette la verrait (plan en mm, zoom, scènes, vidéos, photos, applis…), et un encodeur
 * H.264 matériel (MediaCodec, surface d'entrée) lit cet écran virtuel. Le flux part en direct par le Wi-Fi local (port 47960) :
 *  - images clés toutes les secondes et à la demande (nouvelle tablette, image perdue) ;
 *  - débit réduit si le réseau ne suit pas, images en retard abandonnées (jamais d'accumulation) ;
 *  - les touchers faits sur la tablette reviennent ici en coordonnées de la tablette et sont rejoués sur l'écran virtuel : c'est le chef qui interprète les gestes.
 * Le chef n'a pas besoin que son propre écran soit allumé (service de premier plan + verrou de réveil partiel).
 */
object RenduChef {
    const val PORT = 47960
    private const val ETIQ = "EntitiFlux"
    private val sessions = ConcurrentHashMap<String, Session>()
    @Volatile private var serveur: ServerSocket? = null
    @Volatile private var actif = false
    private val ui = Handler(Looper.getMainLooper())
    private var verrou: PowerManager.WakeLock? = null

    /** Moteur « miroir » d'une tablette : reçoit tout ce que le chef lui envoie (messages de la liaison) pour que la vue hors écran dessine pour elle. */
    fun miroir(id: String): MurMoteur? = sessions[id]?.miroir

    fun nombre(): Int = sessions.size

    /** État de la tablette vu du chef : « connectée », « en retard » (rien d'affiché ou latence élevée), ou vide si absente. */
    private val etats = ConcurrentHashMap<String, String>()
    fun etat(id: String): String = etats[id] ?: ""

    @Synchronized fun demarrer(ctx: Context) {
        if (actif) return
        actif = true
        val app = ctx.applicationContext
        try {
            val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
            verrou = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "entiti:rendu-chef").apply { setReferenceCounted(false); acquire() }
        } catch (e: Throwable) { Log.i(ETIQ, "verrou de réveil : $e") }
        try {
            val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
            Log.i(ETIQ, "chef : exclu de l'économie de batterie : " + (if (Build.VERSION.SDK_INT >= 23) pm.isIgnoringBatteryOptimizations(app.packageName).toString() else "sans objet") + " ; service de premier plan : " + LiaisonService.vivant)
        } catch (e: Throwable) { }
        capacites()
        Thread({
            while (actif) {
                try {
                    val s = ServerSocket(PORT).also { it.reuseAddress = true }
                    serveur = s
                    Log.i(ETIQ, "chef : prêt à envoyer le flux des tablettes (port $PORT, verrou de réveil " + (verrou?.isHeld == true) + ")")
                    while (actif) {
                        val c = s.accept()
                        Thread({ accueillir(app, c) }, "flux-accueil").apply { isDaemon = true }.start()
                    }
                } catch (e: Exception) { if (actif) try { Thread.sleep(500) } catch (x: InterruptedException) { } }
            }
        }, "flux-serveur").apply { isDaemon = true }.start()
    }

    @Synchronized fun arreter() {
        actif = false
        try { serveur?.close() } catch (e: Exception) { }
        serveur = null
        for (s in sessions.values) s.fermer("chef arrêté")
        sessions.clear()
        try { verrou?.let { if (it.isHeld) it.release() } } catch (e: Throwable) { }
        verrou = null
    }

    /** Ce que l'encodeur H.264 de cet appareil sait faire (nombre de flux simultanés, matériel ou non) : consigné pour les mesures. */
    private fun capacites() {
        try {
            for (i in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
                if (!i.isEncoder || !i.supportedTypes.any { it.equals("video/avc", true) }) continue
                val c = i.getCapabilitiesForType("video/avc")
                val mat = if (Build.VERSION.SDK_INT >= 29) i.isHardwareAccelerated.toString() else "?"
                Log.i(ETIQ, "encodeur H.264 " + i.name + " : matériel " + mat + ", flux simultanés au plus " + c.maxSupportedInstances)
            }
        } catch (e: Throwable) { Log.i(ETIQ, "capacités de l'encodeur : $e") }
    }

    private fun accueillir(app: Context, s: Socket) {
        try {
            s.tcpNoDelay = true
            s.soTimeout = 15000   // la tablette parle au moins toutes les 2 s : 15 s de silence = liaison morte (elle se reconnecte toute seule)
            val lecteur = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val hello = JSONObject(lecteur.readLine() ?: return)
            if (hello.optString("t") != "hello") { s.close(); return }
            val id = hello.optString("id")
            val ch = Mur.chef
            if (id.isEmpty() || ch == null) { Log.i(ETIQ, "chef : demande de flux refusée (pas chef ou sans identifiant)"); s.close(); return }
            val ses = Session(app, s, id, hello.optInt("w", 1280), hello.optInt("h", 800), hello.optInt("dpi", 160), hello.optDouble("zone", 0.0).toFloat().coerceIn(0f, 0.8f))
            sessions.put(id, ses)?.fermer("remplacée par une nouvelle connexion")
            ui.post { ses.demarrer() }
            // la suite : les touchers et les mesures de la tablette
            while (ses.vivant) {
                val ligne = lecteur.readLine() ?: break
                val o = try { JSONObject(ligne) } catch (e: Exception) { continue }
                when (o.optString("t")) {
                    "touch" -> ses.toucher(o)
                    "ping" -> { ses.rapport(o); ses.enfiler(Trame(4, System.currentTimeMillis(), 0, JSONObject().put("c", o.optLong("c")).toString().toByteArray())) }
                    "cle" -> ses.demanderCle()
                    "bye" -> break
                }
            }
            ses.fermer("tablette partie")
        } catch (e: Exception) {
            try { s.close() } catch (x: Exception) { }
        }
    }

    class Trame(val type: Int, val ms: Long, val seq: Int, val data: ByteArray)

    private class Session(val ctx: Context, val s: Socket, val id: String, w0: Int, h0: Int, val dpi: Int, val zone: Float) {
        val w = (w0 / 2) * 2
        val h = (h0 / 2) * 2
        @Volatile var vivant = true
        val miroir = MurMoteur(ctx, id, false)
        private var enc: MediaCodec? = null
        private var vd: VirtualDisplay? = null
        private var pres: Presentation? = null
        private var vue: MurVue? = null
        private val file = LinkedBlockingQueue<Trame>(20)
        private var config: Trame? = null
        @Volatile private var attendreCle = false
        @Volatile private var seqPret = 0
        private var downTime = 0L
        private val sortie = DataOutputStream(s.getOutputStream().buffered(65536))
        private val ui = Handler(Looper.getMainLooper())
        private var debitNominal = 0
        private var debit = 0
        private var imagesEnvoyees = 0; private var cles = 0; private var abandons = 0; private var octets = 0L
        private var abandonsRecents = 0
        private var touchers = 0
        @Volatile private var affTerminal = 0       // images affichées par la tablette (rapportées toutes les 2 s)
        private var affPrec = -1
        private var rienAffiche = 0
        @Volatile private var latMoy = -1L; @Volatile private var latNb = 0
        val nom: String get() = Mur.chef?.plan?.firstOrNull { it.id == id }?.nom ?: id.take(6)

        fun rapport(o: JSONObject) { affTerminal = o.optInt("n"); if (o.has("lm")) { latMoy = o.optLong("lm"); latNb = o.optInt("ln") } }

        /** La tablette ne montre rien alors que des images partent : on la relance à distance (décodeur d'abord, puis toute l'activité). */
        private fun relancer(niveau: Int) {
            Log.i(ETIQ, "chef : la tablette " + nom + " (" + id + ") n'affiche rien, relance niveau " + niveau)
            Journal.ajouter("Tablette " + nom + " : n'affiche rien, relancée à distance (niveau " + niveau + ")")
            enfiler(Trame(5, System.currentTimeMillis(), 0, JSONObject().put("niveau", niveau).toString().toByteArray()))
            demanderCle()
        }

        /** Sur le fil de l'écran : état complet du mur pour ce miroir, écran virtuel, vue, encodeur. */
        fun demarrer() {
            try {
                val ch = Mur.chef ?: run { fermer("plus chef"); return }
                miroir.lie = true
                ch.etatPour(id) { miroir.recevoir(it) }
                val e = MediaCodec.createEncoderByType("video/avc")
                enc = e
                val f = MediaFormat.createVideoFormat("video/avc", w, h)
                debitNominal = (4_000_000L * w * h / (1280L * 800)).coerceIn(1_500_000L, 6_000_000L).toInt(); debit = debitNominal
                f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                f.setInteger(MediaFormat.KEY_BIT_RATE, debit)
                f.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                try { f.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) } catch (x: Throwable) { }
                try { f.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline) } catch (x: Throwable) { }
                if (Build.VERSION.SDK_INT >= 21) f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)   // image répétée si rien ne change : le flux ne s'arrête jamais
                if (Build.VERSION.SDK_INT >= 23) f.setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                e.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = e.createInputSurface()
                e.start()
                val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
                val v = dm.createVirtualDisplay("entiti-" + id.take(6), w, h, dpi, surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)
                vd = v
                val p = Presentation(ctx, v.display)
                val mv = MurVue(ContexteMiroir(p.context, zone), miroir)
                val cadre = FrameLayout(p.context)
                cadre.setBackgroundColor(0xFF000000.toInt())
                cadre.addView(mv, FrameLayout.LayoutParams(-1, -1))
                p.setContentView(cadre)
                p.show()
                pres = p; vue = mv
                Journal.ajouter("Tablette " + nom + " : flux vidéo démarré (" + w + "x" + h + ")")
                Log.i(ETIQ, "chef : flux démarré pour $id [" + nom + "] " + w + "x" + h + " (" + dpi + " dpi), encodeur " + e.name + ", débit " + (debit / 1000) + " kbit/s, écran virtuel " + v.display.displayId)
                info = JSONObject().put("w", w).put("h", h).put("enc", e.name).toString().toByteArray()
                Thread({ boucleEncodeur(e) }, "flux-encodeur").apply { isDaemon = true }.start()
                Thread({ boucleEnvoi() }, "flux-envoi").apply { isDaemon = true }.start()
                ui.postDelayed(statistiques, 5000)
            } catch (e: Throwable) {
                Log.i(ETIQ, "chef : flux impossible pour $id : $e")
                fermer("erreur au démarrage : $e")
            }
        }

        private val statistiques = object : Runnable {
            override fun run() {
                if (!vivant) return
                // vérification continue : la tablette affiche-t-elle et répond-elle ?
                if (imagesEnvoyees > 20 && affTerminal == affPrec) rienAffiche++ else rienAffiche = 0
                affPrec = affTerminal
                etats[id] = if (rienAffiche > 0 || (latMoy > 800 && latNb >= 3)) "en retard" else "connectée"
                if (rienAffiche == 2) relancer(1) else if (rienAffiche == 5) relancer(2)
                Log.i(ETIQ, "chef : tablette " + nom + " (" + id + ") : relié, affiche " + affTerminal + " images, " + imagesEnvoyees + " images envoyées (" + cles + " clés), " + abandons + " abandonnées, " + (octets / 1024) + " Ko, débit " + (debit / 1000) + " kbit/s, touchers rejoués " + touchers + ", latence toucher->image " + (if (latMoy >= 0) latMoy.toString() + " ms (" + latNb + " mesures)" else "pas encore mesurée") + (if (rienAffiche > 0) ", ATTENTION : rien d'affiché depuis " + rienAffiche * 5 + " s" else ", état : bon"))
                if (abandonsRecents > 0) { debit = Math.max(300_000, debit * 3 / 4); regler(); Log.i(ETIQ, "chef : réseau lent pour " + nom + ", qualité baissée (jamais abandonnée), débit réduit à " + (debit / 1000) + " kbit/s") }
                else if (debit < debitNominal) { debit = Math.min(debitNominal, debit * 11 / 10); regler() }
                abandonsRecents = 0
                ui.postDelayed(this, 5000)
            }
        }

        private fun regler() { try { enc?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, debit) }) } catch (e: Throwable) { } }

        @Volatile private var derniereDemandeCle = 0L
        /** Image clé demandée au plus toutes les 1,5 s : sur un réseau lent, des clés à la chaîne saturent la liaison (une clé pèse 10 à 30 images). */
        private fun demanderCleSiLibre() { val t = System.currentTimeMillis(); if (t - derniereDemandeCle >= 1500) { derniereDemandeCle = t; demanderCle() } }

        fun demanderCle() { try { enc?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) } catch (e: Throwable) { } }

        private fun boucleEncodeur(e: MediaCodec) {
            val info = MediaCodec.BufferInfo()
            try {
                while (vivant) {
                    val i = e.dequeueOutputBuffer(info, 20000)
                    if (i < 0) continue
                    val b = e.getOutputBuffer(i)
                    if (b != null && info.size > 0) {
                        val d = ByteArray(info.size)
                        b.position(info.offset); b.limit(info.offset + info.size); b.get(d)
                        val t = if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) 1 else if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) 2 else 3
                        enfiler(Trame(t, System.currentTimeMillis(), seqPret, d))
                    }
                    e.releaseOutputBuffer(i, false)
                }
            } catch (x: Throwable) { if (vivant) Log.i(ETIQ, "chef : encodeur de $id : $x") }
        }

        /** File d'envoi courte : si la tablette ne suit pas, les images en retard sont abandonnées et une image clé est redemandée. */
        fun enfiler(t: Trame) {
            when (t.type) {
                1 -> { config = t; file.offer(t) }
                2 -> { attendreCle = false; file.clear(); config?.let { file.offer(it) }; file.offer(t) }
                3 -> {
                    if (attendreCle) return
                    if (!file.offer(t)) { abandons++; abandonsRecents++; attendreCle = true; demanderCleSiLibre() }
                }
                else -> file.offer(t)
            }
        }

        @Volatile private var info: ByteArray? = null

        private fun boucleEnvoi() {
            try {
                val i0 = info ?: return
                sortie.writeByte(0); sortie.writeInt(0); sortie.writeLong(System.currentTimeMillis()); sortie.writeInt(i0.size); sortie.write(i0); sortie.flush()
                while (vivant) {
                    val t = file.poll(300, TimeUnit.MILLISECONDS) ?: continue
                    sortie.writeByte(t.type); sortie.writeInt(t.seq); sortie.writeLong(t.ms); sortie.writeInt(t.data.size); sortie.write(t.data)
                    if (file.isEmpty()) sortie.flush()
                    if (t.type >= 2 && t.type <= 3) { imagesEnvoyees++; if (t.type == 2) cles++; octets += t.data.size }
                }
            } catch (x: Throwable) { if (vivant) fermer("envoi : $x") }
        }

        /** Un toucher de la tablette est rejoué sur l'écran virtuel : la vue du chef l'interprète comme si le doigt était dessus. */
        fun toucher(o: JSONObject) {
            ui.post {
                val p = pres ?: return@post
                val a = o.optJSONArray("p") ?: return@post
                val n = a.length(); if (n == 0) return@post
                val masque = o.optInt("a"); val idx = o.optInt("i")
                val maintenant = SystemClock.uptimeMillis()
                if (masque == MotionEvent.ACTION_DOWN) downTime = maintenant
                val pp = Array(n) { MotionEvent.PointerProperties().apply { id = a.getJSONArray(it).getInt(0); toolType = MotionEvent.TOOL_TYPE_FINGER } }
                val pc = Array(n) { MotionEvent.PointerCoords().apply { x = a.getJSONArray(it).getDouble(1).toFloat(); y = a.getJSONArray(it).getDouble(2).toFloat(); pressure = 1f; size = 1f } }
                val action = if (masque == MotionEvent.ACTION_POINTER_DOWN || masque == MotionEvent.ACTION_POINTER_UP) masque or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else masque
                val ev = MotionEvent.obtain(if (downTime == 0L) maintenant else downTime, maintenant, action, n, pp, pc, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                try { p.window?.decorView?.dispatchTouchEvent(ev) } catch (x: Throwable) { Log.i(ETIQ, "chef : toucher rejoué : $x") }
                ev.recycle()
                touchers++
                if (masque == MotionEvent.ACTION_DOWN) Log.i(ETIQ, "chef : toucher de $id rejoué sur son écran virtuel (" + n + " doigt(s), n° " + o.optInt("n") + ")")
                // le numéro n'est attaché aux images qu'une fois le dessin suivant fait : la latence mesurée par la tablette inclut le dessin et l'encodage
                val seq = o.optInt("n")
                Choreographer.getInstance().postFrameCallback { Choreographer.getInstance().postFrameCallback { seqPret = seq } }
            }
        }

        fun fermer(raison: String) {
            if (!vivant) return
            vivant = false
            Log.i(ETIQ, "chef : flux de $id arrêté ($raison)")
            if (sessions[id] === this) { sessions.remove(id); etats.remove(id) }
            try { s.close() } catch (e: Exception) { }
            ui.post {
                try { pres?.dismiss() } catch (e: Throwable) { }
                try { vd?.release() } catch (e: Throwable) { }
                try { enc?.stop() } catch (e: Throwable) { }
                try { enc?.release() } catch (e: Throwable) { }
                enc = null; pres = null; vue = null; vd = null
            }
        }
    }
}
