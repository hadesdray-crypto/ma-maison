package fr.hadesdray.entiti

import android.content.Context
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Entiti 1.7.0 : la tablette est un terminal léger. Elle reçoit en direct le flux H.264 que le chef a dessiné pour elle (port 47960),
 * le décode avec MediaCodec sur une SurfaceView (décodeur matériel, repli logiciel) et l'affiche en plein écran ; tous les touchers
 * (plusieurs doigts, pincement, double toucher) repartent vers le chef en coordonnées de la tablette. Aucune scène n'est dessinée ici.
 * Chef absent ou liaison coupée : « En attente du cerveau… », reconnexion automatique ; le chef envoie tout de suite une image complète.
 */
class TerminalVue(ctx: Context) : FrameLayout(ctx), SurfaceHolder.Callback {
    private val ETIQ = "EntitiFlux"
    private val ui = Handler(Looper.getMainLooper())
    private val sv = SurfaceView(ctx)
    private val attente = TextView(ctx)
    @Volatile private var surface: Surface? = null
    @Volatile private var actif = false
    @Volatile private var fil: Thread? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var sortie: java.io.OutputStream? = null
    @Volatile private var derniereImage = 0L
    private var seq = 0
    private val envois = HashMap<Int, Long>()
    private var latSomme = 0L; private var latN = 0; private var latDerniere = 0L; private var latMax = 0L
    private var pingRtt = 0L

    /** Retour visuel immédiat : un rond qui s'élargit sous chaque doigt, dessiné ici sans attendre le chef (l'image du chef arrive ensuite). */
    private inner class Retour(c: Context) : View(c) {
        private val pts = ArrayList<FloatArray>()
        private val pnt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 6f }
        private var dernier = 0L
        fun ajouter(x: Float, y: Float, force: Boolean) {
            val n = SystemClock.uptimeMillis()
            if (!force && n - dernier < 70) return
            dernier = n
            synchronized(pts) { pts.add(floatArrayOf(x, y, n.toFloat())); while (pts.size > 12) pts.removeAt(0) }
            postInvalidateOnAnimation()
        }
        override fun onDraw(cv: android.graphics.Canvas) {
            val n = SystemClock.uptimeMillis(); val d = resources.displayMetrics.density
            var vivant = false
            synchronized(pts) {
                val it = pts.iterator()
                while (it.hasNext()) {
                    val p = it.next(); val a = (n - p[2]) / 450f
                    if (a >= 1f) { it.remove(); continue }
                    vivant = true
                    pnt.color = Color.argb((200 * (1 - a)).toInt(), 255, 255, 255)
                    cv.drawCircle(p[0], p[1], (14 + 70 * a) * d, pnt)
                    pnt.color = Color.argb((90 * (1 - a)).toInt(), 120, 200, 255)
                    cv.drawCircle(p[0], p[1], (8 + 36 * a) * d, pnt)
                }
            }
            if (vivant) postInvalidateOnAnimation()
        }
    }
    private val retour = Retour(ctx)
    private val envoi = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "terminal-envoi").apply { isDaemon = true } }

    init {
        setBackgroundColor(Color.BLACK)
        addView(sv, LayoutParams(-1, -1))
        addView(retour, LayoutParams(-1, -1))
        attente.text = "En attente du cerveau…"
        attente.setTextColor(Color.argb(200, 255, 255, 255)); attente.textSize = 26f; attente.gravity = Gravity.CENTER
        attente.setBackgroundColor(Color.BLACK)
        addView(attente, LayoutParams(-1, -1))
        // bouton « Accueil » toujours visible, grand et lisible : l'accueil de Ma Maison vient sur cette tablette
        val d = ctx.resources.displayMetrics.density
        val accueil = android.widget.Button(ctx)
        accueil.text = "Accueil"; accueil.isAllCaps = false; accueil.textSize = 22f; accueil.setTextColor(Color.WHITE)
        accueil.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 18 * d; setColor(Color.argb(210, 30, 60, 110)); setStroke((2 * d).toInt(), Color.argb(230, 255, 255, 255)) }
        accueil.setOnClickListener {
            Log.i(ETIQ, "terminal : bouton Accueil touché")
            retour.ajouter(accueil.x + accueil.width / 2f, accueil.y + accueil.height / 2f, true)
            Mur.client?.envoyer(JSONObject().put("t", "menu"))
        }
        val lp = LayoutParams((150 * d).toInt(), (64 * d).toInt(), Gravity.BOTTOM or Gravity.START)
        lp.setMargins((16 * d).toInt(), 0, 0, (16 * d).toInt())
        addView(accueil, lp)
        sv.holder.addCallback(this)
        sv.setOnTouchListener { _, e -> envoyerToucher(e); true }
    }

    private fun montrerAttente(oui: Boolean) { ui.post { attente.visibility = if (oui) View.VISIBLE else View.GONE } }

    override fun surfaceCreated(h: SurfaceHolder) { surface = h.surface; demarrer() }
    override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) { surface = h.surface }
    override fun surfaceDestroyed(h: SurfaceHolder) { surface = null; arreter() }

    private fun demarrer() {
        if (actif) return
        actif = true
        val t = Thread({ boucle() }, "terminal-flux")
        t.isDaemon = true; fil = t; t.start()
    }

    fun arreter() {
        actif = false
        try { socket?.close() } catch (e: Exception) { }
        fil?.interrupt()
        fil = null
    }

    override fun onDetachedFromWindow() { arreter(); super.onDetachedFromWindow() }

    private fun boucle() {
        while (actif) {
            val adr0 = Mur.client?.adresseCourante?.first
            if (adr0 == null) { montrerAttente(true); dormir(500); continue }
            // essais : adresse du flux imposée (appareils virtuels reliés par redirection de ports) ; sinon le chef, port 47960
            val imposee = context.getSharedPreferences("entiti", Context.MODE_PRIVATE).getString("flux_adresse", "") ?: ""
            val adr = if (imposee.contains(":")) imposee.substringBefore(":") else adr0
            val port = if (imposee.contains(":")) imposee.substringAfter(":").toIntOrNull() ?: RenduChef.PORT else RenduChef.PORT
            try {
                val s = Socket()
                s.connect(InetSocketAddress(adr, port), 3000)
                s.tcpNoDelay = true
                s.soTimeout = 6000   // le chef répète l'image au moins 10 fois par seconde : 6 s de silence = liaison morte
                socket = s
                val flux = BufferedOutputStream(s.getOutputStream())
                sortie = flux
                val d = resources.displayMetrics
                val t = Mur.tailleReelle(context, true)
                ecrire(JSONObject().put("t", "hello").put("id", Mur.idAppareil(context)).put("w", t.first).put("h", t.second).put("dpi", d.densityDpi).put("zone", 0.0)   // plein écran complet : aucune bande réservée sur une tablette.toString())
                Log.i(ETIQ, "terminal : relié au flux du chef $adr (" + t.first + "x" + t.second + ")")
                lire(DataInputStream(s.getInputStream().buffered(65536)))
            } catch (e: Exception) {
                if (actif) Log.i(ETIQ, "terminal : flux interrompu (" + e.javaClass.simpleName + "), nouvelle tentative")
            } finally {
                sortie = null
                try { socket?.close() } catch (e: Exception) { }
                socket = null
                montrerAttente(true)
            }
            dormir(400)
        }
    }

    private fun dormir(ms: Long) { try { Thread.sleep(ms) } catch (e: InterruptedException) { } }

    @Synchronized private fun ecrire(ligne: String) {
        val o = sortie ?: return
        try { o.write(ligne.toByteArray(Charsets.UTF_8)); o.write(10); o.flush() } catch (e: Exception) { try { socket?.close() } catch (x: Exception) { } }
    }

    private var dec: MediaCodec? = null
    private var logiciel = false
    private var entrees = 0; private var sorties = 0; private var recues = 0
    private var premiere = false
    private var pts = 0L
    private var dernierPing = 0L
    private var dernierBilan = 0L

    private fun creerDecodeur(w: Int, h: Int, forcerLogiciel: Boolean) {
        try { dec?.stop() } catch (e: Throwable) { }
        try { dec?.release() } catch (e: Throwable) { }
        dec = null
        val f = MediaFormat.createVideoFormat("video/avc", w, h)
        try { f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1) } catch (e: Throwable) { }
        try { f.setInteger(MediaFormat.KEY_PRIORITY, 0) } catch (e: Throwable) { }
        val sf = surface ?: throw IllegalStateException("pas de surface")
        var d: MediaCodec? = null
        if (!forcerLogiciel) {
            try { d = MediaCodec.createDecoderByType("video/avc"); d.configure(f, sf, null, 0); d.start(); logiciel = false }
            catch (e: Throwable) { Log.i(ETIQ, "terminal : décodeur matériel refusé ($e), repli logiciel"); try { d?.release() } catch (x: Throwable) { }; d = null }
        }
        if (d == null) {
            var nom = ""
            for (i in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
                if (i.isEncoder || !i.supportedTypes.any { it.equals("video/avc", true) }) continue
                if (i.name.startsWith("OMX.google") || i.name.startsWith("c2.android")) { nom = i.name; break }
            }
            d = if (nom.isNotEmpty()) MediaCodec.createByCodecName(nom) else MediaCodec.createDecoderByType("video/avc")
            d.configure(f, sf, null, 0); d.start(); logiciel = true
        }
        dec = d
        entrees = 0; sorties = 0; premiere = false; pts = 0
        Log.i(ETIQ, "terminal : décodeur " + d!!.name + (if (logiciel) " (logiciel)" else " (matériel)") + " " + w + "x" + h)
    }

    private fun lire(e: DataInputStream) {
        val info = MediaCodec.BufferInfo()
        var larg = 0; var haut = 0
        while (actif) {
            val type = e.readUnsignedByte()
            val sq = e.readInt(); val ms = e.readLong(); val n = e.readInt()
            val d = ByteArray(n); e.readFully(d)
            val maintenant = SystemClock.uptimeMillis()
            if (type != 4) { derniereImage = maintenant; recues++ }
            if (maintenant - dernierPing > 2000) { dernierPing = maintenant; ecrire(JSONObject().put("t", "ping").put("c", maintenant).put("n", sorties).apply { if (latN > 0) put("lm", latSomme / latN).put("ln", latN) }.toString()) }
            when (type) {
                0 -> { val o = JSONObject(String(d)); larg = o.optInt("w"); haut = o.optInt("h"); Log.i(ETIQ, "terminal : le chef dessine " + larg + "x" + haut + " pour cette tablette (encodeur " + o.optString("enc") + ")"); creerDecodeur(larg, haut, false) }
                5 -> {
                    val niv = JSONObject(String(d)).optInt("niveau", 1)
                    Log.i(ETIQ, "terminal : relance demandée par le chef (niveau " + niv + ")")
                    if (niv >= 2) ui.post { (context as? android.app.Activity)?.recreate() }
                    else { try { creerDecodeur(larg, haut, logiciel) } catch (x: Throwable) { Log.i(ETIQ, "terminal : relance du décodeur : $x") }; ecrire(JSONObject().put("t", "cle").toString()) }
                }
                4 -> { pingRtt = SystemClock.uptimeMillis() - JSONObject(String(d)).optLong("c"); Log.i(ETIQ, "terminal : aller-retour avec le chef " + pingRtt + " ms") }
                1, 2, 3 -> {
                    val dc = dec ?: continue
                    try {
                        val i = dc.dequeueInputBuffer(30000)
                        if (i >= 0) {
                            val b = dc.getInputBuffer(i)!!
                            b.clear(); b.put(d)
                            val flags = if (type == 1) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else if (type == 2) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                            dc.queueInputBuffer(i, 0, d.size, pts, flags)
                            if (type != 1) { pts += 33333; entrees++ }
                        }
                        while (true) {
                            val o = dc.dequeueOutputBuffer(info, 0)
                            if (o >= 0) {
                                dc.releaseOutputBuffer(o, true)
                                sorties++
                                if (!premiere) { premiere = true; derniereImage = SystemClock.uptimeMillis(); montrerAttente(false); Log.i(ETIQ, "terminal : première image décodée et affichée (" + (if (logiciel) "logiciel" else "matériel") + ")") }
                            } else break
                        }
                        // décodeur matériel muet : repli logiciel
                        if (!logiciel && entrees >= 60 && sorties == 0) { Log.i(ETIQ, "terminal : le décodeur matériel ne sort rien, repli logiciel"); creerDecodeur(larg, haut, true) }
                    } catch (x: Throwable) {
                        Log.i(ETIQ, "terminal : décodage : $x")
                        if (!logiciel) creerDecodeur(larg, haut, true) else throw x
                    }
                    // latence toucher -> image : première image portant un numéro de toucher envoyé
                    if (type != 1 && sq > 0) synchronized(envois) {
                        val it = envois.entries.iterator()
                        while (it.hasNext()) { val en = it.next(); if (en.key <= sq) { val l = maintenant - en.value; it.remove(); latDerniere = l; latSomme += l; latN++; if (l > latMax) latMax = l
                            Log.i(ETIQ, "terminal : latence toucher n° " + en.key + " -> image reçue : " + l + " ms (moyenne " + (latSomme / latN) + " ms, max " + latMax + " ms, " + latN + " mesures)") } }
                    }
                    if (maintenant - dernierBilan > 5000) { dernierBilan = maintenant; Log.i(ETIQ, "terminal : " + recues + " paquets reçus, " + sorties + " images affichées" + (if (logiciel) " (décodage logiciel)" else "")) }
                }
            }
        }
    }

    private fun envoyerToucher(e: MotionEvent) {
        if (e.actionMasked != MotionEvent.ACTION_UP && e.actionMasked != MotionEvent.ACTION_CANCEL) for (i in 0 until e.pointerCount) retour.ajouter(e.getX(i), e.getY(i), e.actionMasked != MotionEvent.ACTION_MOVE)
        val a = JSONArray()
        for (i in 0 until e.pointerCount) a.put(JSONArray().put(e.getPointerId(i)).put(e.getX(i).toDouble()).put(e.getY(i).toDouble()))
        val masque = e.actionMasked
        val num = if (masque == MotionEvent.ACTION_MOVE) 0 else ++seq
        if (num > 0) synchronized(envois) { envois[num] = SystemClock.uptimeMillis(); if (envois.size > 40) envois.remove(envois.keys.minOrNull()) }
        val o = JSONObject().put("t", "touch").put("a", masque).put("i", e.actionIndex).put("n", if (masque == MotionEvent.ACTION_MOVE) seq else num).put("p", a)
        envoi.execute { ecrire(o.toString()) }   // un seul fil, dans l'ordre : aucun toucher perdu ni déséquilibré
    }

    /** Essai (adb) : un doigt posé puis levé au même endroit. */
    fun essaiToucher() {
        val t = SystemClock.uptimeMillis()
        val d = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 300f, 300f, 0)
        envoyerToucher(d); d.recycle()
        val u = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, 300f, 300f, 0)
        envoyerToucher(u); u.recycle()
    }

    fun secondesSansImage(): Long = if (derniereImage == 0L) -1 else (SystemClock.uptimeMillis() - derniereImage) / 1000
}
