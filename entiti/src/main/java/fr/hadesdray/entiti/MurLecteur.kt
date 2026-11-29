package fr.hadesdray.entiti

import android.content.Context
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.TextureView
import com.google.android.exoplayer2.DefaultLoadControl
import com.google.android.exoplayer2.DefaultRenderersFactory
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.PlaybackParameters
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.mediacodec.MediaCodecSelector
import com.google.android.exoplayer2.video.VideoSize

/**
 * Lecteur synchronisé du mur : la même source sur chaque tablette, position pilotée par l'horloge commune.
 * Dérive corrigée par de petits changements de vitesse ; un saut seulement si l'écart dépasse 0,7 s.
 */
class MurLecteur(private val ctx: Context, private val texture: TextureView?, private val surTaille: (Int, Int) -> Unit) {
    private var p: ExoPlayer? = null
    private var url = ""
    var largeur = 0
        private set
    var hauteur = 0
        private set
    var duree = 0L
        private set
    var termine = false
        private set
    private var visualiseur: Visualizer? = null
    @Volatile var bandes: FloatArray? = null
        private set
    @Volatile var spectreReel = false
        private set

    val position: Long get() = p?.currentPosition ?: 0L
    val pret: Boolean get() = p?.playbackState == Player.STATE_READY

    private var forcerTcp = false
    private var logiciel = false
    private var imageVue = false
    private var controles = 0
    private var reprises = 0
    private val ui = Handler(Looper.getMainLooper())

    fun ouvrir(adresse: String, avecSon: Boolean) {
        if (adresse == url && p != null) { volume(avecSon); return }
        liberer()
        url = adresse
        val charge = DefaultLoadControl.Builder().setBufferDurationsMs(2500, 9000, 900, 1500).build()
        // décodage par le processeur vidéo de la tablette ; si un décodeur matériel refuse ou plante, ExoPlayer essaie le suivant (logiciel compris)
        val rendus = DefaultRenderersFactory(ctx).setEnableDecoderFallback(true)
        // repli : si le décodeur matériel ne montre rien (appareils virtuels sans accélération, pilotes défaillants), les décodeurs logiciels passent en premier
        if (logiciel) rendus.setMediaCodecSelector { mime, securise, tunnel ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(mime, securise, tunnel).sortedBy { if (it.softwareOnly) 0 else 1 }
        }
        val lecteur = ExoPlayer.Builder(ctx, rendus).setLoadControl(charge).build()
        // 720p au plus : fluide sur 1 Go de mémoire
        lecteur.trackSelectionParameters = lecteur.trackSelectionParameters.buildUpon().setMaxVideoSize(1280, 720).build()
        if (texture != null) lecteur.setVideoTextureView(texture)
        lecteur.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() { Log.i("MaisonMur", "video : première image affichée") }
            override fun onVideoSizeChanged(v: VideoSize) {
                if (v.width > 0 && v.height > 0) {
                    largeur = (v.width * v.pixelWidthHeightRatio).toInt(); hauteur = v.height
                    Log.i("MaisonMur", "video taille " + largeur + "x" + hauteur)
                    surTaille(largeur, hauteur)
                }
            }
            override fun onPlayerError(e: com.google.android.exoplayer2.PlaybackException) {
                Log.i("MaisonMur", "lecteur erreur " + e.errorCodeName + " (essai " + (reprises + 1) + ")")
                if (adresse.startsWith("rtsp://", true) && !forcerTcp) { forcerTcp = true; url = ""; ouvrir(adresse, avecSon); return }
                // coupure réseau ou fichier qui n'arrive pas : on relance la lecture au même endroit (5 essais, de plus en plus espacés)
                if (reprises < 5 && p === lecteur) {
                    reprises++
                    val delai = 800L * reprises
                    ui.postDelayed({ if (p === lecteur) try { lecteur.prepare() } catch (x: Throwable) { } }, delai)
                }
            }
            override fun onPlaybackStateChanged(etat: Int) {
                if (etat == Player.STATE_READY) { val d = lecteur.duration; if (d > 0) duree = d; reprises = 0 }
                termine = etat == Player.STATE_ENDED
            }
        })
        if (adresse.startsWith("rtsp://", true)) {
            // caméra ou flux RTSP : protocole dédié, par UDP puis, si le réseau le bloque, par TCP (lecteur relancé par la veille)
            lecteur.setMediaSource(com.google.android.exoplayer2.source.rtsp.RtspMediaSource.Factory().setForceUseRtpTcp(forcerTcp).createMediaSource(MediaItem.fromUri(adresse)))
        } else lecteur.setMediaItem(MediaItem.fromUri(adresse))
        lecteur.playWhenReady = false
        lecteur.prepare()
        p = lecteur
        volume(avecSon)
        termine = false
        imageVue = false; controles = 0
        if (texture != null) ui.postDelayed(verifier(lecteur), 2500)
    }

    /**
     * Vérifie que de vraies images arrivent sur la vue : on lit quelques pixels de la vue vidéo (capture réduite) ; si rien d'autre que du noir
     * après une dizaine de secondes de lecture, le décodage logiciel prend le relais.
     */
    private fun verifier(lecteur: ExoPlayer): Runnable = object : Runnable {
        override fun run() {
            if (p !== lecteur || texture == null) return
            controles++
            val pixels = try { pixelsNonNoirs() } catch (e: Throwable) { -1 }
            if (pixels > 0) {
                if (!imageVue) { imageVue = true; Log.i("MaisonMur", "video : image visible, pixels non noirs " + pixels + (if (logiciel) " (décodage logiciel)" else "")) }
                return
            }
            if (lecteur.playbackState == Player.STATE_ENDED) return
            if (controles == 5 && !logiciel && lecteur.playbackState != Player.STATE_IDLE) {
                Log.i("MaisonMur", "video : aucune image après " + controles + " contrôles, décodage logiciel en repli")
                logiciel = true
                val a = url; url = ""
                ouvrir(a, (lecteur.volume > 0f))
                return
            }
            if (controles == 9) { Log.i("MaisonMur", "video : image toujours noire (pixels " + pixels + ")"); return }
            ui.postDelayed(this, 1500)
        }
    }

    private fun pixelsNonNoirs(): Int {
        val t = texture ?: return -1
        if (!t.isAvailable) return 0
        val b = t.getBitmap(48, 27) ?: return 0
        var n = 0
        for (y in 0 until b.height) for (x in 0 until b.width) {
            val c = b.getPixel(x, y)
            if (Math.max(Math.max(android.graphics.Color.red(c), android.graphics.Color.green(c)), android.graphics.Color.blue(c)) > 24) n++
        }
        b.recycle()
        return n
    }

    fun volume(son: Boolean) { p?.volume = if (son) 1f else 0f }

    /** Appelé toutes les 400 ms : met le lecteur à la position que dicte l'horloge commune. */
    private var compteur = 0

    fun suivre(attendue: Long, lecture: Boolean, dejaTemps: Boolean) {
        val l = p ?: return
        if (++compteur % 12 == 0) Log.i("MaisonMur", "lecteur pos=" + l.currentPosition + " attendue=" + attendue + " ecart=" + (l.currentPosition - attendue) + " vitesse=" + l.playbackParameters.speed + " etat=" + l.playbackState + " lecture=" + l.playWhenReady)
        val fin = if (duree > 0) duree - 200 else Long.MAX_VALUE
        if (!lecture || !dejaTemps || attendue >= fin) {
            if (l.playWhenReady) l.playWhenReady = false
            if (l.playbackParameters.speed != 1f) l.playbackParameters = PlaybackParameters(1f)
            val cible = if (attendue >= fin) fin else maxOf(0L, if (dejaTemps) attendue else 0L)
            if (Math.abs(l.currentPosition - cible) > 150) l.seekTo(cible)
            return
        }
        if (!l.playWhenReady) {
            l.seekTo(maxOf(0L, attendue + 250))
            l.playWhenReady = true
            return
        }
        if (l.playbackState != Player.STATE_READY) return
        val c = MurSynchro.corriger(l.currentPosition - attendue)
        if (c.saut) {
            l.seekTo(maxOf(0L, attendue + 300))
            l.playbackParameters = PlaybackParameters(1f)
        } else if (Math.abs(l.playbackParameters.speed - c.vitesse) > 0.004f) {
            l.playbackParameters = PlaybackParameters(c.vitesse)
        }
    }

    /** Analyse du son (chef seulement) pour la visualisation de la musique ; sans autorisation, le spectre est simulé. */
    fun ecouterSpectre(n: Int) {
        val l = p ?: return
        if (visualiseur != null) return
        try {
            val v = Visualizer(l.audioSessionId)
            v.captureSize = Visualizer.getCaptureSizeRange()[0]
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(vz: Visualizer?, w: ByteArray?, r: Int) {}
                override fun onFftDataCapture(vz: Visualizer?, f: ByteArray?, r: Int) {
                    if (f == null) return
                    val m = f.size / 2
                    val sortie = FloatArray(n)
                    for (b in 0 until n) {
                        val a = 1 + b * (m - 1) / n
                        val z = 1 + (b + 1) * (m - 1) / n
                        var mx = 0f
                        for (k in a until maxOf(a + 1, z)) {
                            val re = f[2 * k].toInt(); val im = f[2 * k + 1].toInt()
                            mx = maxOf(mx, Math.sqrt((re * re + im * im).toDouble()).toFloat() / 90f)
                        }
                        sortie[b] = mx.coerceIn(0f, 1f)
                    }
                    bandes = sortie
                    spectreReel = true
                }
            }, Visualizer.getMaxCaptureRate() / 2, false, true)
            v.enabled = true
            visualiseur = v
        } catch (e: Throwable) { spectreReel = false }
    }

    fun liberer() {
        try { visualiseur?.release() } catch (e: Throwable) { }
        visualiseur = null
        bandes = null
        spectreReel = false
        try { p?.release() } catch (e: Throwable) { }
        p = null
        url = ""
        reprises = 0
        ui.removeCallbacksAndMessages(null)
        largeur = 0; hauteur = 0; duree = 0; termine = false
    }
}
