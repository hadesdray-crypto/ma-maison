package fr.hadesdray.entiti

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Une tablette (ou un téléphone) vue sur le réseau : qui elle est, sa puissance, ce qu'elle pense du chef. */
class Voisin(
    val id: String, var nom: String, var score: Int, var adresse: String, var port: Int, var vuLe: Long,
    var eligible: Boolean = true, var cg: Int = 0, var cid: String = "", var chefVu: String = "", var role: String = "",
    var version: Int = 0, var qualite: Int = 100
)

/** Puissance d'une tablette : cœurs × fréquence, mémoire, version d'Android. Plus c'est grand, plus elle est faite pour être chef. */
object Puissance {
    fun score(coeurs: Int, ghz: Double, ramMo: Long, sdk: Int): Int =
        Math.round(Math.max(1, coeurs) * Math.max(0.5, ghz) * 100.0 + ramMo / 1024.0 * 40.0 + sdk * 8.0).toInt()

    fun mesurer(c: Context): Int {
        val forcee = c.getSharedPreferences("entiti", Context.MODE_PRIVATE).getInt("mur_score_force", 0)
        if (forcee > 0) return forcee
        val coeurs = Runtime.getRuntime().availableProcessors()
        var khz = 0L
        for (i in 0 until coeurs) try {
            val t = java.io.File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
            khz = Math.max(khz, t)
        } catch (e: Throwable) { }
        val ghz = if (khz > 0) khz / 1_000_000.0 else 1.5
        var ram = 1024L
        try {
            val mi = ActivityManager.MemoryInfo()
            (c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
            ram = mi.totalMem / (1024 * 1024)
        } catch (e: Throwable) { }
        // branché au secteur : un bonus (un appareil toujours alimenté est un meilleur cerveau)
        val secteur = try {
            val i = c.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            (i?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        } catch (e: Throwable) { false }
        return score(coeurs, ghz, ram, Build.VERSION.SDK_INT) + (if (secteur) 150 else 0)
    }
}

/** Choix du chef : calcul pur (identique sur toutes les tablettes, donc elles tombent d'accord sans se parler). */
object Election {
    const val ABSENCE_MS = 7000L
    const val MARGE = 1.15

    fun presents(l: Collection<Voisin>, maintenant: Long, absence: Long = ABSENCE_MS): List<Voisin> = l.filter { maintenant - it.vuLe <= absence }

    /**
     * cid : chef imposé d'un geste (« Devenir le chef »), vide = automatique. actuel : le chef en place (il garde sa place
     * tant qu'un autre n'est pas nettement plus puissant, pour éviter les va-et-vient). Renvoie l'identifiant du chef, ou "".
     */
    fun choisir(moi: Voisin, autres: Collection<Voisin>, maintenant: Long, cid: String, actuel: String): String {
        val tous = ArrayList<Voisin>()
        tous.add(moi)
        for (v in presents(autres, maintenant)) if (v.id != moi.id) tous.add(v)
        val ok = tous.filter { it.eligible }
        if (ok.isEmpty()) return ""
        if (cid.isNotEmpty()) ok.firstOrNull { it.id == cid }?.let { return it.id }
        // deux tablettes qui se croient chefs en même temps (démarrées ensemble, scores proches) : on tranche sans marge, pareil partout
        val reclame = ok.filter { it.chefVu == it.id }
        if (reclame.size >= 2) return reclame.sortedWith(compareByDescending<Voisin> { it.score }.thenBy { it.id }).first().id
        val meilleur = ok.sortedWith(compareByDescending<Voisin> { it.score }.thenBy { it.id }).first()
        val en = ok.firstOrNull { it.id == actuel }
        if (en != null && meilleur.score <= en.score * MARGE) return en.id
        return meilleur.id
    }

    /** Le choix (g2, c2) l'emporte-t-il sur (g1, c1) ? Génération la plus haute ; à égalité, l'identifiant le plus petit. */
    fun emporte(g1: Int, c1: String, g2: Int, c2: String): Boolean = g2 > g1 || (g2 == g1 && c2 != c1 && c2 < c1)
}

/**
 * Découverte et choix du chef, sans aucune adresse à saisir : chaque tablette annonce sa présence (diffusion UDP + NSD/mDNS),
 * se laisse interroger (TCP « qui »), et au besoin balaie son sous-réseau. D'après ce qu'elle voit, chacune calcule le même chef :
 * si c'est elle, elle devient chef ; sinon écran en plus de celui-là. Si le chef disparaît, une autre reprend toute seule.
 */
object Reunion {
    const val ETIQUETTE = "MaisonMur"
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var actif = false
    private var app: Context? = null
    val voisins = ConcurrentHashMap<String, Voisin>()
    private val connues = ConcurrentHashMap<String, Long>()   // adresses « hôte:port » repérées (NSD, balayage, saisie)
    @Volatile var serveur: MurServeur? = null
    @Volatile var chefId = ""
    @Volatile var cg = 0
    @Volatile var cid = ""
    @Volatile var score = 0
    @Volatile var dernierBalayage = 0L
    @Volatile var nbBalayages = 0
    @Volatile private var udp: DatagramSocket? = null
    private var verrou: WifiManager.MulticastLock? = null
    private var nsd: NsdManager? = null
    private var nsdReg: NsdManager.RegistrationListener? = null
    private var nsdDec: NsdManager.DiscoveryListener? = null
    private val resolutions = ArrayDeque<NsdServiceInfo>()
    private var resolutionEnCours = false
    private var pool = Executors.newFixedThreadPool(24) { r -> Thread(r, "reunion").apply { isDaemon = true } }
    private var debut = 0L

    private fun prefs() = app!!.getSharedPreferences("entiti", Context.MODE_PRIVATE)
    fun idMoi(): String = Mur.idAppareil(app!!)
    fun maintenant(): Long = SystemClock.elapsedRealtime()

    private fun eligible(): Boolean = Mur.role(app!!) != "ecran"

    fun moi(): Voisin = Voisin(idMoi(), Mur.nomAppareil(app!!), score, "", serveur?.port ?: MurProto.PORT_TCP, maintenant(), eligible(), cg, cid, chefId, Mur.role(app!!))

    fun presents(): List<Voisin> = Election.presents(voisins.values, maintenant()).sortedByDescending { it.score }

    fun chef(): Voisin? = if (chefId.isEmpty()) null else if (chefId == idMoi()) moi() else voisins[chefId]

    // ---------------------------------------------------------------- démarrage / arrêt

    @Synchronized fun demarrer(c: Context) {
        if (actif) return
        actif = true
        val a = c.applicationContext
        app = a
        debut = maintenant()
        if (pool.isShutdown) pool = Executors.newFixedThreadPool(24) { r -> Thread(r, "reunion").apply { isDaemon = true } }
        val p = prefs()
        cg = p.getInt("mur_cg", 0); cid = p.getString("mur_cid", "") ?: ""
        score = Puissance.mesurer(a)
        Log.i(ETIQUETTE, "reunion : puissance $score")
        if (Mur.moteur == null) Mur.moteur = MurMoteur(a, Mur.idAppareil(a), false)
        val s = MurServeur(a)
        s.infoMoi = { infoQui() }
        serveur = s
        s.demarrer()
        verrou = MurProto.verrouMulticast(a)
        Thread({ boucleEcoute() }, "reunion-udp").apply { isDaemon = true }.start()
        Thread({ boucleBalise() }, "reunion-balise").apply { isDaemon = true }.start()
        Thread({ boucleSondes() }, "reunion-sondes").apply { isDaemon = true }.start()
        Thread({ boucleChoix() }, "reunion-choix").apply { isDaemon = true }.start()
        Thread({ boucleSoin() }, "reunion-soin").apply { isDaemon = true }.start()
        annoncerNsd()
        chercherNsd()
        Proximite.demarrer(a)
    }

    /** Proximité d'une tablette par rapport à ce chef, de 0 à 100 : Bluetooth si on l'entend, sinon qualité de son Wi-Fi. */
    fun proximite(id: String): Int = Proximite.reel(id) ?: voisins[id]?.qualite ?: 100

    @Synchronized fun arreter() {
        if (!actif) return
        actif = false
        try { udp?.close() } catch (e: Exception) { }
        Proximite.arreter()
        Dormance.liberer()
        try { nsdReg?.let { nsd?.unregisterService(it) } } catch (e: Exception) { }
        try { nsdDec?.let { nsd?.stopServiceDiscovery(it) } } catch (e: Exception) { }
        nsdReg = null; nsdDec = null
        try { verrou?.release() } catch (e: Exception) { }
        try { pool.shutdownNow() } catch (e: Exception) { }
        try { Mur.client?.arreter() } catch (e: Throwable) { }
        try { Mur.chef?.arreter() } catch (e: Throwable) { }
        try { serveur?.arreter() } catch (e: Throwable) { }
        Mur.chef = null; Mur.client = null
        serveur = null
        voisins.clear(); connues.clear(); chefId = ""
    }

    val enMarche: Boolean get() = actif
    val udpActif: Boolean get() = udp != null

    /** Redémarre le serveur de liaison (auto-réparation) : les écrans se reconnectent tout seuls. */
    fun relancerServeur() {
        val s = serveur ?: return
        s.arreter()
        Thread.sleep(300)
        s.demarrer()
    }

    private fun econome(): Boolean = app?.let { !Dormance.ecranAllume(it) } ?: false

    private fun boucleSoin() {
        dormir(8000)
        while (actif) {
            try { app?.let { AutoSoin.cycle(it) } } catch (e: Throwable) { Log.i(ETIQUETTE, "soin : $e") }
            dormir(10000)
        }
    }

    // ---------------------------------------------------------------- ce que je dis de moi

    private fun infoQui(): JSONObject {
        val a = app ?: return JSONObject()
        return JSONObject().put("i", idMoi()).put("n", Mur.nomAppareil(a)).put("s", score).put("p", serveur?.port ?: MurProto.PORT_TCP)
            .put("e", eligible()).put("g", cg).put("c", cid).put("k", chefId).put("r", Mur.role(a)).put("v", MiseAJour.installee(a))
            .put("q", Sante.qualiteReseau(a))
    }

    private fun balise(): ByteArray = ("MM-PAIR|" + infoQui().toString()).toByteArray(Charsets.UTF_8)

    /** Imposer le chef d'un geste (id vide = retour au choix automatique) : tout le monde l'apprend par les annonces. */
    fun imposerChef(id: String) {
        cg = Math.max(cg, voisins.values.maxOfOrNull { it.cg } ?: 0) + 1
        cid = id
        prefs().edit().putInt("mur_cg", cg).putString("mur_cid", cid).apply()
        Log.i(ETIQUETTE, "chef impose : " + (if (id.isEmpty()) "automatique" else id) + " (generation $cg)")
        Thread({ try { choisirEtAppliquer() } catch (e: Throwable) { } }, "reunion-geste").start()
    }

    // ---------------------------------------------------------------- ce que je sais des autres

    private fun majVoisin(o: JSONObject, hote: String, now: Long, portVu: Int = 0) {
        val id = o.optString("i")
        if (id.isEmpty() || id == idMoi()) return
        var v = voisins[id]
        if (v == null) {
            v = Voisin(id, o.optString("n", "Tablette"), o.optInt("s"), hote, o.optInt("p", MurProto.PORT_TCP), now)
            voisins[id] = v
            Log.i(ETIQUETTE, "voisin trouve : " + v.nom + " puissance " + v.score + " (" + hote + ")")
        }
        // le port interrogé est le bon (il peut être redirigé) ; pour une annonce reçue, c'est celui que la tablette annonce
        v.nom = o.optString("n", v.nom); v.score = o.optInt("s", v.score); v.adresse = hote; v.port = if (portVu > 0) portVu else o.optInt("p", v.port); v.vuLe = now
        v.eligible = o.optBoolean("e", true); v.cg = o.optInt("g"); v.cid = o.optString("c"); v.chefVu = o.optString("k"); v.role = o.optString("r")
        v.version = o.optInt("v"); v.qualite = o.optInt("q", 100)
        if (Election.emporte(cg, cid, v.cg, v.cid)) {
            cg = v.cg; cid = v.cid
            prefs().edit().putInt("mur_cg", cg).putString("mur_cid", cid).apply()
            Log.i(ETIQUETTE, "choix du chef reçu : " + (if (cid.isEmpty()) "automatique" else cid) + " (generation $cg)")
        }
        if (portVu == 0) connues["$hote:" + v.port] = now
    }

    /** Interroge une adresse (TCP « qui ») : renvoie sa fiche, ou null si personne n'y répond comme une tablette Entiti. */
    fun interroger(hote: String, port: Int, delaiConnexion: Int = 500, delaiLecture: Int = 1500): Boolean {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(hote, port), delaiConnexion)
                s.soTimeout = delaiLecture
                s.tcpNoDelay = true
                val w = s.getOutputStream()
                w.write("{\"t\":\"qui\"}\n".toByteArray(Charsets.UTF_8)); w.flush()
                val ligne = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8)).readLine()
                val o = if (ligne == null) null else JSONObject(ligne)
                if (o != null && o.optString("t") == "moi") { majVoisin(o, hote, maintenant(), port); true } else false
            }
        } catch (e: Exception) { false }
    }

    // ---------------------------------------------------------------- annonces et écoute (UDP)

    private fun boucleBalise() {
        while (actif) {
            try {
                val d = udp
                val a = app
                if (d != null && a != null) {
                    val b = balise()
                    for (ad in MurProto.diffusions(a)) try { d.send(DatagramPacket(b, b.size, ad, MurProto.PORT_UDP)) } catch (e: Exception) { }
                }
            } catch (e: Throwable) { }
            dormir(if (econome()) 3000 else 2000)
        }
    }

    private fun boucleEcoute() {
        while (actif) {
            try {
                val d = DatagramSocket(null)
                d.reuseAddress = true
                d.bind(InetSocketAddress(MurProto.PORT_UDP))
                d.broadcast = true
                udp = d
                val buf = ByteArray(1024)
                while (actif) {
                    val p = DatagramPacket(buf, buf.size)
                    d.receive(p)
                    val t = String(p.data, 0, p.length, Charsets.UTF_8)
                    val hote = p.address.hostAddress ?: continue
                    if (t.startsWith("MM-PAIR|")) {
                        try { majVoisin(JSONObject(t.substring(8)), hote, maintenant()) } catch (e: Exception) { }
                    } else if (t.startsWith("MM-MUR?") && Mur.chef != null) {
                        val r = ("MM-MUR!|" + (serveur?.port ?: MurProto.PORT_TCP) + "|" + Mur.nomAppareil(app!!)).toByteArray(Charsets.UTF_8)
                        d.send(DatagramPacket(r, r.size, p.address, p.port))
                    }
                }
            } catch (e: Exception) {
                udp = null
                if (actif) dormir(2000)
            }
        }
    }

    // ---------------------------------------------------------------- NSD (mDNS)

    private fun annoncerNsd() {
        try {
            val m = app!!.getSystemService(Context.NSD_SERVICE) as NsdManager
            nsd = m
            val info = NsdServiceInfo()
            info.serviceName = "Entiti-" + idMoi()
            info.serviceType = MurProto.SERVICE
            info.port = serveur?.port ?: MurProto.PORT_TCP
            val ec = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(i: NsdServiceInfo) {}
                override fun onRegistrationFailed(i: NsdServiceInfo, c: Int) {}
                override fun onServiceUnregistered(i: NsdServiceInfo) {}
                override fun onUnregistrationFailed(i: NsdServiceInfo, c: Int) {}
            }
            nsdReg = ec
            m.registerService(info, NsdManager.PROTOCOL_DNS_SD, ec)
        } catch (e: Throwable) { }
    }

    private fun chercherNsd() {
        try {
            val m = app!!.getSystemService(Context.NSD_SERVICE) as NsdManager
            nsd = m
            val ec = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(t: String, c: Int) {}
                override fun onStopDiscoveryFailed(t: String, c: Int) {}
                override fun onDiscoveryStarted(t: String) {}
                override fun onDiscoveryStopped(t: String) {}
                override fun onServiceLost(i: NsdServiceInfo) {}
                override fun onServiceFound(i: NsdServiceInfo) {
                    if (i.serviceName == "Entiti-" + idMoi()) return
                    synchronized(resolutions) { resolutions.addLast(i) }
                    ui.post { resoudreSuivant() }
                }
            }
            nsdDec = ec
            m.discoverServices(MurProto.SERVICE, NsdManager.PROTOCOL_DNS_SD, ec)
        } catch (e: Throwable) { }
    }

    private fun resoudreSuivant() {
        val m = nsd ?: return
        val i: NsdServiceInfo = synchronized(resolutions) {
            if (resolutionEnCours) null else resolutions.removeFirstOrNull()?.also { resolutionEnCours = true }
        } ?: return
        try {
            m.resolveService(i, object : NsdManager.ResolveListener {
                override fun onResolveFailed(x: NsdServiceInfo, c: Int) { finResolution() }
                override fun onServiceResolved(x: NsdServiceInfo) {
                    val h = x.host?.hostAddress
                    if (h != null) {
                        connues["$h:" + x.port] = maintenant()
                        try { pool.execute { interroger(h, x.port, 800) } } catch (e: Exception) { }
                    }
                    finResolution()
                }
            })
        } catch (e: Throwable) { finResolution() }
    }

    private fun finResolution() {
        synchronized(resolutions) { resolutionEnCours = false }
        ui.postDelayed({ resoudreSuivant() }, 300)
    }

    // ---------------------------------------------------------------- sondes TCP : adresses connues, saisies à la main, balayage du réseau

    private fun adressesManuelles(): List<Pair<String, Int>> {
        val t = prefs().getString("mur_pairs_manuels", "") ?: ""
        return t.split(Regex("[\\s;,]+")).filter { it.isNotBlank() }.map {
            val p = it.removePrefix("http://").split(":")
            Pair(p[0], p.getOrNull(1)?.toIntOrNull() ?: MurProto.PORT_TCP)
        }
    }

    fun monIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
    } catch (e: Throwable) { null }

    private fun boucleSondes() {
        while (actif) {
            try {
                val now = maintenant()
                val cibles = HashSet<Pair<String, Int>>()
                for (m in adressesManuelles()) cibles.add(m)
                for (k in connues.keys) {
                    val i = k.lastIndexOf(':')
                    if (i > 0) k.substring(i + 1).toIntOrNull()?.let { cibles.add(Pair(k.substring(0, i), it)) }
                }
                for (v in voisins.values) if (now - v.vuLe > 3000) cibles.add(Pair(v.adresse, v.port))
                val moiIp = monIp()
                val lot = cibles.filter { it.first != moiIp }
                if (lot.isNotEmpty()) {
                    val fin = CountDownLatch(lot.size)
                    for (c in lot) try { pool.execute { try { interroger(c.first, c.second, 600) } finally { fin.countDown() } } } catch (e: Exception) { fin.countDown() }
                    fin.await(4, TimeUnit.SECONDS)
                }
                // personne en vue depuis un moment : balayage du sous-réseau (repli quand diffusion et mDNS sont bloqués)
                val seul = presents().isEmpty()
                val attente = if (nbBalayages == 0) 6000L else 30000L
                if (seul && now - Math.max(debut, dernierBalayage) > attente) balayer()
            } catch (e: Throwable) { }
            dormir(if (econome()) 6000 else 4000)
        }
    }

    /** Teste les 254 adresses du réseau local (port de liaison) : toute tablette Entiti qui répond est ajoutée. */
    fun balayer() {
        val ip = monIp() ?: return
        val racine = ip.substringBeforeLast('.')
        val dernier = ip.substringAfterLast('.').toIntOrNull() ?: -1
        dernierBalayage = maintenant()
        nbBalayages++
        Log.i(ETIQUETTE, "balayage du reseau $racine.0/24")
        val fin = CountDownLatch(254)
        for (i in 1..254) {
            if (i == dernier) { fin.countDown(); continue }
            try {
                pool.execute {
                    try {
                        val h = "$racine.$i"
                        if (interroger(h, MurProto.PORT_TCP, 300)) connues["$h:" + MurProto.PORT_TCP] = maintenant()
                    } finally { fin.countDown() }
                }
            } catch (e: Exception) { fin.countDown() }
        }
        try { fin.await(10, TimeUnit.SECONDS) } catch (e: Exception) { }
    }

    // ---------------------------------------------------------------- choix du chef et changement de rôle

    private fun boucleChoix() {
        while (actif) {
            try { choisirEtAppliquer() } catch (e: Throwable) { Log.i(ETIQUETTE, "choix : $e") }
            dormir(if (econome()) 2000 else 1000)
        }
    }

    private fun choisirEtAppliquer() {
        val a = app ?: return
        val r = Mur.role(a)
        // quelques secondes d'écoute avant de décider : on ne se proclame pas chef avant d'avoir entendu les autres
        if (r != "chef" && maintenant() - debut < 3000) return
        val nouveau = if (r == "chef") idMoi() else Election.choisir(moi(), voisins.values, maintenant(), cid, chefId)
        val doitEtreChef = nouveau == idMoi()
        val change = nouveau != chefId
        val incoherent = doitEtreChef != (Mur.chef != null) || (!doitEtreChef && Mur.client == null)
        if (change) Log.i(ETIQUETTE, "chef choisi : " + (if (nouveau.isEmpty()) "aucun" else if (doitEtreChef) "moi" else voisins[nouveau]?.nom ?: nouveau))
        chefId = nouveau
        if (change || incoherent) ui.post { appliquer() }
    }

    /** Sur le fil de l'écran : met la tablette dans le bon rôle (chef ou écran en plus). */
    private fun appliquer() {
        val a = app ?: return
        if (!actif) return
        if (chefId == idMoi()) devenirChef(a) else devenirEcran(a)
    }

    /** Adresse du chef pour l'écran en plus : le chef élu, sinon l'adresse saisie à la main (réglage avancé). */
    private fun adresseChef(): Pair<String, Int>? {
        val v = voisins[chefId]
        if (v != null && chefId.isNotEmpty()) return Pair(v.adresse, v.port)
        val m = prefs().getString("mur_chef_adresse", null)
        if (m.isNullOrBlank()) return null
        val p = m.trim().removePrefix("http://").split(":")
        return Pair(p[0], p.getOrNull(1)?.toIntOrNull() ?: MurProto.PORT_TCP)
    }

    private fun devenirChef(a: Context) {
        if (Mur.chef != null) return
        val m = Mur.moteur ?: return
        Log.i(ETIQUETTE, "je deviens chef")
        try { Mur.client?.arreter() } catch (e: Throwable) { }
        Mur.client = null
        m.surApp = null
        m.lie = false
        m.estChef = true
        val s = serveur ?: return
        val ch = MurChef(a, m, s)
        Mur.chef = ch
        ch.demarrer()
        Mur.signalerRole()
    }

    private fun devenirEcran(a: Context) {
        val m = Mur.moteur ?: return
        val etaitChef = Mur.chef != null
        if (etaitChef) {
            Log.i(ETIQUETTE, "je ne suis plus chef")
            try { Mur.chef?.arreter() } catch (e: Throwable) { }
            Mur.chef = null
            m.estChef = false
            m.bureau = null; m.sim = null
            m.surScene?.invoke()
        }
        val cl = Mur.client
        if (cl == null) {
            m.estChef = false
            m.surApp = { o -> Mur.gererMessageApp(a, o) }
            val c = MurClient(a, {
                val t = Mur.tailleReelle(a, true)
                JSONObject().put("t", "salut").put("id", Mur.idAppareil(a)).put("nom", Mur.nomAppareil(a))
                    .put("w", t.first).put("h", t.second).put("diag", t.third).put("v", 2).put("vc", MiseAJour.installee(a))
            }, { o -> m.recevoir(o) }, { ok -> m.lie = ok }, m.horloge, { adresseChef() }, { Sante.rapport(a, m, Mur.client?.rtt ?: 0L) })
            Mur.client = c
            c.demarrer()
            Mur.signalerRole()
        } else {
            val cible = adresseChef()
            val courante = cl.adresseCourante
            if (courante != null && cible != null && courante != cible) { Log.i(ETIQUETTE, "le chef a change : reconnexion"); cl.couper() }
            if (etaitChef) Mur.signalerRole()
        }
    }

    private fun dormir(ms: Long) { try { Thread.sleep(ms) } catch (e: InterruptedException) { } }
}
