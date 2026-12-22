package fr.hadesdray.mamaison

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata as MetaAndroid
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.IBinder
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.audio.AudioAttributes
import java.io.File

/**
 * Lecture de « Mes chansons » : continue écran éteint ou dans une autre appli,
 * avec les commandes dans la notification, sur l'écran verrouillé et sur les écouteurs.
 */
class MusiqueService : Service() {

    companion object {
        private const val CANAL = "musique"
        private const val NOTIF = 31
        const val PRECEDENT = "precedent"
        const val PAUSE = "pause"
        const val SUIVANT = "suivant"
        const val ARRET = "arret"

        /** Liste demandée par l'écran (trop longue pour passer par l'intention). */
        @Volatile private var demande: Triple<List<File>, Int, Boolean>? = null
        @Volatile var titre: String? = null; private set
        @Volatile var fichier: String? = null; private set
        @Volatile var joue = false; private set
        /** L'écran « Mes chansons » s'y abonne pour rester à jour. */
        var surChangement: (() -> Unit)? = null

        fun lancer(c: Context, liste: List<File>, index: Int, hasard: Boolean) {
            if (liste.isEmpty()) return
            demande = Triple(liste, index, hasard)
            val i = Intent(c, MusiqueService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        fun commander(c: Context, action: String) {
            if (titre == null) return
            try { c.startService(Intent(c, MusiqueService::class.java).setAction(action)) } catch (e: Exception) { }
        }
    }

    private var lecteur: ExoPlayer? = null
    private var session: MediaSession? = null
    private var echecs = 0

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val d = demande
        demande = null
        if (d != null) {
            val p = preparer()
            echecs = 0
            p.setMediaItems(d.first.map { MediaItem.Builder().setUri(Uri.fromFile(it)).setMediaId(it.absolutePath).build() }, d.second, 0)
            p.shuffleModeEnabled = d.third
            p.prepare()
            p.play()
            publier()
            return START_NOT_STICKY
        }
        val p = lecteur
        if (p == null) { finir(); return START_NOT_STICKY }
        when (i?.action) {
            PRECEDENT -> p.seekToPrevious()
            SUIVANT -> p.seekToNext()
            PAUSE -> basculer()
            ARRET -> finir()
        }
        return START_NOT_STICKY
    }

    private fun basculer() {
        val p = lecteur ?: return
        if (p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING)) p.pause()
        else {
            if (p.playbackState == Player.STATE_ENDED) p.seekTo(0, 0)
            p.play()
        }
    }

    private fun preparer(): ExoPlayer {
        lecteur?.let { return it }
        val p = ExoPlayer.Builder(this)
            // Se met en pause pour un appel, et quand on débranche les écouteurs
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        lecteur = p
        val s = MediaSession(this, "MesChansons")
        s.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { if (!p.isPlaying) basculer() }
            override fun onPause() { p.pause() }
            override fun onSkipToNext() { p.seekToNext() }
            override fun onSkipToPrevious() { p.seekToPrevious() }
            override fun onSeekTo(pos: Long) { p.seekTo(pos); publier() }
            override fun onStop() { finir() }
        })
        s.isActive = true
        session = s
        p.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (lecteur != null && events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAYBACK_STATE_CHANGED)) publier()
                if (player.isPlaying) echecs = 0
            }
            override fun onPlayerError(error: PlaybackException) {
                // Chanson illisible : on passe à la suivante, sans tourner en rond
                echecs++
                if (p.hasNextMediaItem() && echecs < 5) { p.seekToNextMediaItem(); p.prepare(); p.play() } else finir()
            }
        })
        return p
    }

    private fun action(nom: String, code: Int, icone: Int, texte: String): Notification.Action {
        val pi = PendingIntent.getService(this, code, Intent(this, MusiqueService::class.java).setAction(nom), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(Icon.createWithResource(this, icone), texte, pi).build()
    }

    /** Met à jour la notification, l'écran verrouillé et l'écran de l'appli. */
    private fun publier() {
        val p = lecteur ?: return
        val s = session ?: return
        val f = File(p.currentMediaItem?.mediaId ?: "")
        titre = MesChansons.titreChanson(f)
        fichier = f.absolutePath
        joue = p.playWhenReady && p.playbackState != Player.STATE_ENDED && p.playbackState != Player.STATE_IDLE
        val groupe = MesChansons.titre(f.parentFile?.name ?: "")
        s.setMetadata(MetaAndroid.Builder()
            .putString(MetaAndroid.METADATA_KEY_TITLE, titre)
            .putString(MetaAndroid.METADATA_KEY_ARTIST, groupe)
            .putLong(MetaAndroid.METADATA_KEY_DURATION, if (p.duration == C.TIME_UNSET) -1L else p.duration).build())
        s.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP)
            .setState(if (joue) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, p.currentPosition, 1f).build())
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CANAL, "Mes chansons", NotificationManager.IMPORTANCE_LOW))
        val ouvrir = PendingIntent.getActivity(this, 30, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CANAL) else Notification.Builder(this)
        val n = b.setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(titre)
            .setContentText(groupe)
            .setContentIntent(ouvrir)
            .setOngoing(joue)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action(PRECEDENT, 32, android.R.drawable.ic_media_previous, "Précédente"))
            .addAction(action(PAUSE, 33, if (joue) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play, if (joue) "Pause" else "Lecture"))
            .addAction(action(SUIVANT, 34, android.R.drawable.ic_media_next, "Suivante"))
            .addAction(action(ARRET, 35, android.R.drawable.ic_menu_close_clear_cancel, "Arrêter"))
            .setStyle(Notification.MediaStyle().setMediaSession(s.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
        // Le service reste au premier plan jusqu'à « Arrêter » : la reprise marche aussi écran verrouillé
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(NOTIF, n)
        surChangement?.invoke()
    }

    private fun liberer() {
        val p = lecteur
        lecteur = null
        p?.release()
        session?.release()
        session = null
        titre = null; fichier = null; joue = false
        surChangement?.invoke()
    }

    private fun finir() {
        liberer()
        @Suppress("DEPRECATION")
        stopForeground(true)
        stopSelf()
    }

    /** Appli balayée des applis récentes : on arrête si rien ne joue. */
    override fun onTaskRemoved(i: Intent?) { if (!joue) finir() }

    override fun onDestroy() { liberer(); super.onDestroy() }
}
