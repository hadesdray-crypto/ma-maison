package fr.hadesdray.entiti

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket

/** Décodeur H.264 sur une surface (processeur vidéo de la tablette). */
class DecodeurH264(val surface: Surface, w: Int, h: Int) {
    private val k: MediaCodec = MediaCodec.createDecoderByType("video/avc")
    private val info = MediaCodec.BufferInfo()
    @Volatile var images = 0

    init {
        try {
            val f = MediaFormat.createVideoFormat("video/avc", w, h)
            f.setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            k.configure(f, surface, null, 0)
            k.start()
        } catch (e: Throwable) { try { k.release() } catch (x: Throwable) { }; throw e }
    }

    /** Faux : le décodeur est saturé, l'image est jetée (on attend la prochaine image complète). */
    fun alimenter(p: PaquetVideo): Boolean {
        val i = k.dequeueInputBuffer(if (p.type == FluxAppli.CONFIG) 100000L else 15000L)
        if (i < 0) return false
        val b = k.getInputBuffer(i) ?: return false
        b.clear()
        if (p.donnees.size > b.capacity()) { k.queueInputBuffer(i, 0, 0, 0L, 0); return false }
        b.put(p.donnees)
        k.queueInputBuffer(i, 0, p.donnees.size, p.pts, if (p.type == FluxAppli.CONFIG) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0)
        var attente = 8000L
        while (true) {
            val o = k.dequeueOutputBuffer(info, attente)
            attente = 0L
            if (o >= 0) { k.releaseOutputBuffer(o, true); images++ }
            else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED || o == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) continue
            else break
        }
        return true
    }

    fun fermer() {
        try { k.stop() } catch (e: Throwable) { }
        try { k.release() } catch (e: Throwable) { }
    }
}

/**
 * Montre l'appli d'une autre tablette : lit le flux H.264 (sur la liaison réseau, ou directement en mémoire si l'appli tourne ici)
 * et le décode sur la surface de la fenêtre. Se reconnecte tout seul ; une tablette qui disparaît ne fait rien planter.
 */
class AppliLecteur(private val ctx: Context, private val hote: String, private val surImage: (Int, Int) -> Unit) : AbonneVideo {
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var actif = true
    @Volatile private var surface: Surface? = null
    private val moi = Mur.idAppareil(ctx)
    private val local = hote == moi
    private val file = FileVideo(120)
    @Volatile var largeur = 0
        private set
    @Volatile var hauteur = 0
        private set
    @Volatile var images = 0
        private set
    @Volatile var enLigne = false
        private set
    private var socket: Socket? = null

    init {
        if (local) AppliHote.ajouterAbonne(this)
        Thread({ boucle() }, "appli-lecteur").apply { isDaemon = true }.start()
    }

    fun surfaceDisponible(s: Surface?) { surface = s }

    override fun offrir(p: PaquetVideo) { if (actif && !file.offrir(p)) AppliHote.demanderCle() }

    override fun fermer() { liberer() }

    fun liberer() {
        actif = false
        if (local) AppliHote.retirer(this)
        try { socket?.close() } catch (e: Throwable) { }
    }

    private fun boucle() {
        while (actif) {
            try {
                if (local) lire { file.prendre(1000) ?: PaquetVideo(FluxAppli.BATTEMENT, 0L, ByteArray(0)) }
                else reseau()
            } catch (e: Throwable) { Log.i("MaisonMur", "appli : lecture interrompue $e") }
            enLigne = false
            if (actif) try { Thread.sleep(1200) } catch (e: InterruptedException) { }
        }
    }

    private fun reseau() {
        val v = Reunion.voisins[hote]
        if (v == null || v.adresse.isEmpty()) return
        val s = Socket()
        socket = s
        try {
            s.connect(InetSocketAddress(v.adresse, v.port), 3000)
            s.tcpNoDelay = true
            s.soTimeout = 6000   // l'hôte envoie un battement toutes les 2 s : 6 s de silence, on se reconnecte (image complète demandée à l'arrivée)
            s.getOutputStream().write((JSONObject().put("t", "flux").put("id", moi).toString() + "\n").toByteArray(Charsets.UTF_8))
            s.getOutputStream().flush()
            val i = DataInputStream(BufferedInputStream(s.getInputStream(), 1 shl 16))
            if (!FluxAppli.lireEntete(i)) return
            enLigne = true
            lire { FluxAppli.lirePaquet(i) }
        } finally { try { s.close() } catch (e: Throwable) { } }
    }

    private fun lire(suivant: () -> PaquetVideo?) {
        var dec: DecodeurH264? = null
        var config: PaquetVideo? = null
        var besoinCle = true
        try {
            while (actif) {
                val p = suivant() ?: break
                when (p.type) {
                    FluxAppli.BATTEMENT -> {}
                    FluxAppli.DIM -> {
                        val d = FluxAppli.lireDim(p) ?: continue
                        largeur = d[0]; hauteur = d[1]
                        dec?.fermer(); dec = null; besoinCle = true
                        ui.post { surImage(largeur, hauteur) }
                    }
                    FluxAppli.CONFIG -> { config = p; dec?.alimenter(p) }
                    else -> {
                        val s = surface
                        val actuel = dec
                        if (actuel != null && s !== actuel.surface) { actuel.fermer(); dec = null; besoinCle = true }
                        if (p.type == FluxAppli.DELTA && besoinCle) continue
                        if (dec == null) {
                            if (p.type != FluxAppli.CLE || s == null || largeur == 0) continue
                            val nouveau = try { DecodeurH264(s, largeur, hauteur) } catch (e: Throwable) { Log.i("MaisonMur", "appli : décodeur impossible $e"); null }
                            if (nouveau == null) continue
                            dec = nouveau
                            if (config != null) nouveau.alimenter(config)
                        }
                        val d2 = dec ?: continue
                        if (p.type == FluxAppli.CLE) besoinCle = false
                        val avant = d2.images
                        if (!d2.alimenter(p)) besoinCle = true
                        if (avant == 0 && d2.images > 0) {
                            images = d2.images
                            Log.i("MaisonMur", "appli : première image reçue " + largeur + "x" + hauteur + (if (local) " (locale)" else " (réseau)"))
                            ui.post { surImage(largeur, hauteur) }
                        }
                        images = d2.images
                    }
                }
            }
        } finally { dec?.fermer() }
    }
}
