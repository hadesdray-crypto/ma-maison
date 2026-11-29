package fr.hadesdray.entiti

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

    /** Écriture immédiate (réponses courtes d'annuaire, avant fermeture de la liaison). */
    fun ecrireDirect(o: JSONObject) {
        try { synchronized(ecrit) { ecrit.write(o.toString()); ecrit.write("\n"); ecrit.flush() } } catch (e: Exception) { }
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
    const val SERVICE = "_entiti-mur._tcp."
    fun maintenant(): Long = SystemClock.elapsedRealtime()

    fun verrouMulticast(c: Context): WifiManager.MulticastLock? = try {
        val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wm.createMulticastLock("entiti-mur").apply { setReferenceCounted(false); acquire() }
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
 * Serveur de liaison TCP de la tablette : toujours à l'écoute (annuaire « qui es-tu ? »), n'accepte les écrans en plus que
 * lorsque cette tablette est le chef. La découverte (UDP, NSD, balayage) est dans Reunion.
 */
class MurServeur(private val ctx: Context) {
    private val liaisons = ConcurrentHashMap<String, LiaisonMur>()
    @Volatile private var actif = false
    @Volatile var accepte = false
    @Volatile var port = MurProto.PORT_TCP
        private set
    @Volatile var surMessage: (LiaisonMur, JSONObject) -> Unit = { _, _ -> }
    @Volatile var surArrivee: (LiaisonMur, JSONObject) -> Unit = { _, _ -> }
    @Volatile var surDepart: (LiaisonMur) -> Unit = { }
    @Volatile var infoMoi: () -> JSONObject = { JSONObject() }
    private var serveur: ServerSocket? = null

    fun connectes(): Set<String> = liaisons.filterValues { it.vivant }.keys

    fun demarrer() {
        if (actif) return
        actif = true
        try {
            val s = try { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(MurProto.PORT_TCP)) } }
            catch (e: Exception) { ServerSocket(0) }
            serveur = s
            port = s.localPort
        } catch (e: Exception) { actif = false; return }
        Thread({ accepter() }, "mur-accept").apply { isDaemon = true }.start()
    }

    fun arreter() {
        actif = false
        try { serveur?.close() } catch (e: Exception) { }
        fermerLiaisons()
    }

    fun fermerLiaisons() {
        for (l in liaisons.values) l.fermer()
        liaisons.clear()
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
        var transfere = false
        try {
            s.tcpNoDelay = true
            s.soTimeout = 20000
            val lecteur = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            while (l.vivant) {
                val ligne = lecteur.readLine() ?: break
                val o = try { JSONObject(ligne) } catch (e: Exception) { continue }
                when (o.optString("t")) {
                    "qui" -> { l.ecrireDirect(infoMoi().put("t", "moi").put("ok", accepte)); break }
                    "salut" -> {
                        if (!accepte) { l.ecrireDirect(JSONObject().put("t", "pas-chef")); break }
                        val id = o.optString("id")
                        if (id.isEmpty()) continue
                        l.id = id
                        liaisons.put(id, l)?.let { if (it !== l) it.fermer() }
                        surArrivee(l, o)
                    }
                    // une tablette demande le flux vidéo de l'appli : la connexion est confiée à l'hôte d'appli (flux binaire)
                    "flux" -> { transfere = true; AppliHote.prendre(s); return }
                    "p" -> l.envoyer(JSONObject().put("t", "r").put("t0", o.optLong("t0")).put("tc", MurProto.maintenant()))
                    else -> if (l.id.isNotEmpty()) surMessage(l, o)
                }
            }
        } catch (e: Exception) {
        } finally {
            if (!transfere) l.fermer()
            if (l.id.isNotEmpty() && liaisons.remove(l.id, l)) surDepart(l)
        }
    }
}

/**
 * Côté écran en plus : se connecte au chef que lui désigne la réunion (adresse fournie), se reconnecte après chaque coupure.
 */
class MurClient(private val ctx: Context, private val salut: () -> JSONObject,
                private val surMessage: (JSONObject) -> Unit,
                private val surEtat: (Boolean) -> Unit,
                private val horloge: EstimHorloge,
                private val fournisseur: () -> Pair<String, Int>?,
                private val rapport: () -> JSONObject = { JSONObject() }) {
    @Volatile private var actif = false
    @Volatile private var liaison: LiaisonMur? = null
    @Volatile var adresseCourante: Pair<String, Int>? = null
        private set
    private val prefs = ctx.getSharedPreferences("entiti", Context.MODE_PRIVATE)

    val connecte: Boolean get() = liaison?.vivant == true
    /** Dernier aller-retour avec le chef, en millisecondes. */
    @Volatile var rtt = 0L
        private set

    fun envoyer(o: JSONObject) { liaison?.envoyer(o) }

    fun demarrer() {
        if (actif) return
        actif = true
        Thread({ boucle() }, "mur-client").apply { isDaemon = true }.start()
    }

    fun arreter() {
        actif = false
        liaison?.fermer()
    }

    /** Coupe la liaison actuelle (le chef a changé) : la boucle se reconnecte à la bonne adresse. */
    fun couper() { liaison?.fermer() }

    private fun boucle() {
        while (actif) {
            val adr = fournisseur()
            if (adr == null || !joignable(adr, 1500)) { dormir(1000); continue }
            var s: Socket? = null
            try {
                s = Socket()
                s.connect(InetSocketAddress(adr.first, adr.second), 4000)
                s.tcpNoDelay = true
                s.soTimeout = 12000
                val l = LiaisonMur(s)
                liaison = l
                adresseCourante = adr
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
                // santé de la tablette remontée au chef toutes les 3 secondes
                Thread({
                    while (actif && l.vivant) {
                        try { l.envoyer(rapport().put("t", "sante")) } catch (e: Throwable) { }
                        dormir(3000)
                    }
                }, "mur-sante").apply { isDaemon = true }.start()
                val lecteur = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                while (actif && l.vivant) {
                    val ligne = lecteur.readLine() ?: break
                    val o = try { JSONObject(ligne) } catch (e: Exception) { continue }
                    if (o.optString("t") == "r") { val t1 = MurProto.maintenant(); rtt = t1 - o.optLong("t0"); horloge.ajouter(o.optLong("t0"), o.optLong("tc"), t1) }
                    else try { surMessage(o) } catch (e: Throwable) { }
                }
            } catch (e: Exception) {
            } finally {
                liaison?.fermer()
                liaison = null
                adresseCourante = null
                try { s?.close() } catch (e: Exception) { }
                surEtat(false)
            }
            dormir(1000)
        }
    }

    private fun dormir(ms: Long) { try { Thread.sleep(ms) } catch (e: InterruptedException) { } }

    private fun joignable(a: Pair<String, Int>, ms: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(a.first, a.second), ms) }
        true
    } catch (e: Exception) { false }
}
