package fr.hadesdray.mamaison

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.SystemClock
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Une liaison TCP légère (une ligne de JSON par message). */
class LiaisonMur(val socket: Socket) {
    private val ecrit = OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8)
    @Volatile var id: String = ""
    @Volatile var vivant = true
    // écriture sur un fil à part (le fil de l'écran n'a pas le droit d'écrire sur le réseau) ; l'ordre des messages est gardé
    private val fil = Executors.newSingleThreadExecutor { r -> Thread(r, "mur-ecrit").apply { isDaemon = true } }

    fun envoyer(o: JSONObject): Boolean {
        if (!vivant) return false
        val texte = o.toString()
        try {
            fil.execute {
                try { ecrit.write(texte); ecrit.write("\n"); ecrit.flush() } catch (e: Exception) { fermer() }
            }
        } catch (e: Exception) { return false }
        return true
    }

    fun fermer() {
        vivant = false
        try { socket.close() } catch (e: Exception) { }
        try { fil.shutdown() } catch (e: Exception) { }
    }
}

object MurProto {
    const val PORT_TCP = 47912
    const val PORT_UDP = 47913
    const val SERVICE = "_mamaison-mur._tcp."
    fun maintenant(): Long = SystemClock.elapsedRealtime()

    fun verrouMulticast(c: Context): WifiManager.MulticastLock? = try {
        val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wm.createMulticastLock("maison-mur").apply { setReferenceCounted(false); acquire() }
    } catch (e: Throwable) { null }

    /** Adresses de diffusion du Wi-Fi (255.255.255.255 et celle du réseau local). */
    fun diffusions(c: Context): List<InetAddress> {
        val l = ArrayList<InetAddress>()
        try { l.add(InetAddress.getByName("255.255.255.255")) } catch (e: Exception) { }
        try {
            val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val d = wm.dhcpInfo
            if (d != null && d.ipAddress != 0) {
                val b = (d.ipAddress and d.netmask) or d.netmask.inv()
                val oct = byteArrayOf((b and 0xff).toByte(), (b shr 8 and 0xff).toByte(), (b shr 16 and 0xff).toByte(), (b shr 24 and 0xff).toByte())
                l.add(InetAddress.getByAddress(oct))
            }
        } catch (e: Throwable) { }
        return l
    }
}

/**
 * Côté chef : accepte les écrans en plus (TCP), répond à leurs appels de découverte (UDP) et s'annonce (NSD/mDNS).
 */
class MurServeur(private val ctx: Context, private val nom: String,
                 private val surMessage: (LiaisonMur, JSONObject) -> Unit,
                 private val surArrivee: (LiaisonMur, JSONObject) -> Unit,
                 private val surDepart: (LiaisonMur) -> Unit) {
    private val liaisons = ConcurrentHashMap<String, LiaisonMur>()
    @Volatile private var actif = false
    @Volatile var port = MurProto.PORT_TCP
        private set
    private var serveur: ServerSocket? = null
    private var udp: DatagramSocket? = null
    private var verrou: WifiManager.MulticastLock? = null
    private var nsd: NsdManager? = null
    private var nsdEcouteur: NsdManager.RegistrationListener? = null

    fun connectes(): Set<String> = liaisons.filterValues { it.vivant }.keys

    fun demarrer() {
        if (actif) return
        actif = true
        verrou = MurProto.verrouMulticast(ctx)
        try {
            val s = try { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(MurProto.PORT_TCP)) } }
            catch (e: Exception) { ServerSocket(0) }
            serveur = s
            port = s.localPort
        } catch (e: Exception) { actif = false; return }
        Thread({ accepter() }, "mur-accept").apply { isDaemon = true }.start()
        Thread({ repondreUdp() }, "mur-udp").apply { isDaemon = true }.start()
        annoncer()
    }

    fun arreter() {
        actif = false
        try { serveur?.close() } catch (e: Exception) { }
        try { udp?.close() } catch (e: Exception) { }
        for (l in liaisons.values) l.fermer()
        liaisons.clear()
        try { nsdEcouteur?.let { nsd?.unregisterService(it) } } catch (e: Exception) { }
        try { verrou?.release() } catch (e: Exception) { }
    }

    fun envoyerA(id: String, o: JSONObject) { liaisons[id]?.envoyer(o) }
    fun diffuser(o: JSONObject) { for (l in liaisons.values) l.envoyer(o) }
    fun couper(id: String) { liaisons[id]?.fermer() }

    private fun accepter() {
        while (actif) {
            val s = try { serveur?.accept() } catch (e: Exception) { null } ?: if (actif) { Thread.sleep(300); continue } else return
            Thread({ servir(s) }, "mur-liaison").apply { isDaemon = true }.start()
        }
    }

    private fun servir(s: Socket) {
        val l = LiaisonMur(s)
        try {
            s.tcpNoDelay = true
            s.soTimeout = 20000
            val lecteur = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            while (l.vivant) {
                val ligne = lecteur.readLine() ?: break
                val o = try { JSONObject(ligne) } catch (e: Exception) { continue }
                when (o.optString("t")) {
                    "salut" -> {
                        val id = o.optString("id")
                        if (id.isEmpty()) continue
                        l.id = id
                        liaisons.put(id, l)?.let { if (it !== l) it.fermer() }
                        surArrivee(l, o)
                    }
                    "p" -> l.envoyer(JSONObject().put("t", "r").put("t0", o.optLong("t0")).put("tc", MurProto.maintenant()))
                    else -> if (l.id.isNotEmpty()) surMessage(l, o)
                }
            }
        } catch (e: Exception) {
        } finally {
            l.fermer()
            if (l.id.isNotEmpty() && liaisons.remove(l.id, l)) surDepart(l)
        }
    }

    private fun repondreUdp() {
        try {
            val d = DatagramSocket(null)
            d.reuseAddress = true
            d.bind(InetSocketAddress(MurProto.PORT_UDP))
            d.broadcast = true
            udp = d
            val buf = ByteArray(256)
            while (actif) {
                val p = DatagramPacket(buf, buf.size)
                d.receive(p)
                val t = String(p.data, 0, p.length, Charsets.UTF_8)
                if (t.startsWith("MM-MUR?")) {
                    val r = ("MM-MUR!|$port|$nom").toByteArray(Charsets.UTF_8)
                    d.send(DatagramPacket(r, r.size, p.address, p.port))
                }
            }
        } catch (e: Exception) { }
    }

    private fun annoncer() {
        try {
            val m = ctx.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
            nsd = m
            val info = NsdServiceInfo()
            info.serviceName = "MaMaisonMur"
            info.serviceType = MurProto.SERVICE
            info.port = port
            val ec = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(i: NsdServiceInfo) {}
                override fun onRegistrationFailed(i: NsdServiceInfo, c: Int) {}
                override fun onServiceUnregistered(i: NsdServiceInfo) {}
                override fun onUnregistrationFailed(i: NsdServiceInfo, c: Int) {}
            }
            nsdEcouteur = ec
            m.registerService(info, NsdManager.PROTOCOL_DNS_SD, ec)
        } catch (e: Throwable) { }
    }
}

/**
 * Côté écran en plus : cherche le chef tout seul (adresse retenue, UDP, NSD), se connecte, se reconnecte après chaque coupure.
 */
class MurClient(private val ctx: Context, private val salut: () -> JSONObject,
                private val surMessage: (JSONObject) -> Unit,
                private val surEtat: (Boolean) -> Unit,
                private val horloge: EstimHorloge) {
    @Volatile private var actif = false
    @Volatile private var liaison: LiaisonMur? = null
    @Volatile private var nsdTrouve: Pair<String, Int>? = null
    private var verrou: WifiManager.MulticastLock? = null
    private var nsd: NsdManager? = null
    private var nsdEcoute: NsdManager.DiscoveryListener? = null
    private val prefs = ctx.getSharedPreferences("maison", Context.MODE_PRIVATE)

    val connecte: Boolean get() = liaison?.vivant == true

    fun envoyer(o: JSONObject) { liaison?.envoyer(o) }

    fun demarrer() {
        if (actif) return
        actif = true
        verrou = MurProto.verrouMulticast(ctx)
        chercherNsd()
        Thread({ boucle() }, "mur-client").apply { isDaemon = true }.start()
    }

    fun arreter() {
        actif = false
        liaison?.fermer()
        try { nsdEcoute?.let { nsd?.stopServiceDiscovery(it) } } catch (e: Exception) { }
        try { verrou?.release() } catch (e: Exception) { }
    }

    private fun boucle() {
        while (actif) {
            val adr = trouver()
            if (adr == null) { dormir(1200); continue }
            var s: Socket? = null
            try {
                s = Socket()
                s.connect(InetSocketAddress(adr.first, adr.second), 4000)
                s.tcpNoDelay = true
                s.soTimeout = 12000
                val l = LiaisonMur(s)
                liaison = l
                horloge.reinitialiser()
                l.envoyer(salut())
                prefs.edit().putString("mur_chef_derniere", adr.first + ":" + adr.second).apply()
                surEtat(true)
                val pingeur = Thread({
                    while (actif && l.vivant) {
                        l.envoyer(JSONObject().put("t", "p").put("t0", MurProto.maintenant()))
                        dormir(if (horloge.pret) 4000 else 400)
                    }
                }, "mur-ping").apply { isDaemon = true }
                pingeur.start()
                val lecteur = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                while (actif && l.vivant) {
                    val ligne = lecteur.readLine() ?: break
                    val o = try { JSONObject(ligne) } catch (e: Exception) { continue }
                    if (o.optString("t") == "r") horloge.ajouter(o.optLong("t0"), o.optLong("tc"), MurProto.maintenant())
                    else try { surMessage(o) } catch (e: Throwable) { }
                }
            } catch (e: Exception) {
            } finally {
                liaison?.fermer()
                liaison = null
                try { s?.close() } catch (e: Exception) { }
                surEtat(false)
            }
            dormir(1000)
        }
    }

    private fun dormir(ms: Long) { try { Thread.sleep(ms) } catch (e: InterruptedException) { } }

    private fun lireAdresse(t: String?): Pair<String, Int>? {
        if (t.isNullOrBlank()) return null
        val p = t.trim().removePrefix("http://").split(":")
        val port = p.getOrNull(1)?.toIntOrNull() ?: MurProto.PORT_TCP
        return Pair(p[0], port)
    }

    private fun joignable(a: Pair<String, Int>, ms: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(a.first, a.second), ms) }
        true
    } catch (e: Exception) { false }

    /** Adresse du chef : réglage manuel, adresse déjà connue, NSD, puis appel en diffusion UDP. */
    private fun trouver(): Pair<String, Int>? {
        lireAdresse(prefs.getString("mur_chef_adresse", null))?.let { if (joignable(it, 1500)) return it }
        nsdTrouve?.let { if (joignable(it, 1500)) return it }
        lireAdresse(prefs.getString("mur_chef_derniere", null))?.let { if (joignable(it, 1000)) return it }
        try {
            val d = DatagramSocket()
            d.broadcast = true
            d.soTimeout = 1500
            val q = "MM-MUR?".toByteArray(Charsets.UTF_8)
            for (a in MurProto.diffusions(ctx)) try { d.send(DatagramPacket(q, q.size, a, MurProto.PORT_UDP)) } catch (e: Exception) { }
            val buf = ByteArray(256)
            val fin = SystemClock.elapsedRealtime() + 1500
            while (SystemClock.elapsedRealtime() < fin) {
                val p = DatagramPacket(buf, buf.size)
                try { d.receive(p) } catch (e: Exception) { break }
                val t = String(p.data, 0, p.length, Charsets.UTF_8).split("|")
                if (t.size >= 2 && t[0] == "MM-MUR!") { d.close(); return Pair(p.address.hostAddress ?: continue, t[1].toIntOrNull() ?: MurProto.PORT_TCP) }
            }
            d.close()
        } catch (e: Exception) { }
        return null
    }

    private fun chercherNsd() {
        try {
            val m = ctx.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
            nsd = m
            val ec = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(t: String, c: Int) {}
                override fun onStopDiscoveryFailed(t: String, c: Int) {}
                override fun onDiscoveryStarted(t: String) {}
                override fun onDiscoveryStopped(t: String) {}
                override fun onServiceLost(i: NsdServiceInfo) { nsdTrouve = null }
                override fun onServiceFound(i: NsdServiceInfo) {
                    try {
                        m.resolveService(i, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(x: NsdServiceInfo, c: Int) {}
                            override fun onServiceResolved(x: NsdServiceInfo) {
                                val h = x.host?.hostAddress ?: return
                                nsdTrouve = Pair(h, x.port)
                            }
                        })
                    } catch (e: Throwable) { }
                }
            }
            nsdEcoute = ec
            m.discoverServices(MurProto.SERVICE, NsdManager.PROTOCOL_DNS_SD, ec)
        } catch (e: Throwable) { }
    }
}
