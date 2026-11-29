package fr.hadesdray.entiti

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.util.Log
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
    @Volatile var perdus = 0
    private val enAttente = java.util.concurrent.atomic.AtomicInteger(0)
    // écriture sur un fil à part (le fil de l'écran n'a pas le droit d'écrire sur le réseau) ; l'ordre des messages est gardé
    private val fil = Executors.newSingleThreadExecutor { r -> Thread(r, "mur-ecrit").apply { isDaemon = true } }

    fun envoyer(o: JSONObject): Boolean {
        // 1.7.0 : le moteur miroir de cette tablette (dessin hors écran sur le chef) reçoit les mêmes messages d'état, sauf les copies numérotées
        if (id.isNotEmpty() && !Fiabilite.numerote(o) && o.optString("t") != "ack") RenduChef.miroir(id)?.recevoir(o)
        if (!vivant) return false
        // la file ne grossit pas : si la tablette est en retard, les mises à jour qui se remplacent d'elles-mêmes sont lâchées ;
        // les messages importants (numérotés) et les accusés passent toujours ; une file géante veut dire liaison morte : on la coupe
        val important = Fiabilite.numerote(o) || o.optString("t") == "ack"
        val n = enAttente.get()
        if (!important && n > 150) { perdus++; return true }
        if (n > 800) { fermer(); return false }
        val texte = o.toString()
        enAttente.incrementAndGet()
        try {
            fil.execute {
                try { ecrit.write(texte); ecrit.write("\n"); ecrit.flush() } catch (e: Exception) { fermer() } finally { enAttente.decrementAndGet() }
            }
        } catch (e: Exception) { enAttente.decrementAndGet(); return false }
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
    // messages importants : une file d'envoi et un compteur de réception par tablette, gardés d'une liaison à l'autre
    private val sorties = ConcurrentHashMap<String, SortieFiable>()
    private val entrees = ConcurrentHashMap<String, EntreeFiable>()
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
        Thread({ renvoyer() }, "mur-renvoi").apply { isDaemon = true }.start()
    }

    /** Toutes les secondes : ce qu'une tablette n'a pas acquitté depuis 3 s lui est renvoyé (elle ignore les doublons). */
    private fun renvoyer() {
        while (actif) {
            try { Thread.sleep(1000) } catch (e: InterruptedException) { }
            val now = MurProto.maintenant()
            for ((id, so) in sorties) {
                val l = liaisons[id] ?: continue
                if (!l.vivant) continue
                for (m in so.aRenvoyer(now, 3000)) l.envoyer(m)
            }
        }
    }

    private fun envoyerFiable(id: String, o: JSONObject) {
        val so = sorties.getOrPut(id) { SortieFiable() }
        val m = so.preparer(o, MurProto.maintenant())
        val l = liaisons[id]
        if (l != null && l.vivant) l.envoyer(m)
    }

    /** Messages importants encore en attente pour une tablette (file pendant une coupure). */
    fun enAttente(id: String): Int = sorties[id]?.enAttente() ?: 0
    fun enAttenteTotal(): Int = sorties.values.sumOf { it.enAttente() }

    /** Essai : renvoie les derniers messages partis vers une tablette, même acquittés (les doublons doivent être ignorés). */
    fun rejouerVers(id: String) {
        val so = sorties[id] ?: return
        val l = liaisons[id] ?: return
        for (m in so.rejeu()) l.envoyer(m)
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

    fun envoyerA(id: String, o: JSONObject) {
        if (Fiabilite.importantVersTablette(o)) envoyerFiable(id, o) else liaisons[id]?.envoyer(o)
    }
    fun diffuser(o: JSONObject) {
        if (Fiabilite.importantVersTablette(o)) {
            val ids = HashSet<String>(sorties.keys); ids.addAll(liaisons.keys)
            for (id in ids) envoyerFiable(id, o)
        } else for (l in liaisons.values) l.envoyer(o)
    }
    fun couper(id: String) { liaisons[id]?.fermer() }

    private fun accepter() {
        while (actif) {
            val s = try { serveur?.accept() } catch (e: Exception) { null } ?: if (actif) { Thread.sleep(300); continue } else return
            Thread({ servir(s) }, "mur-liaison").apply { isDaemon = true }.start()
        }
    }

    /** Message numéroté : accusé de réception, et faux si c'est un doublon (déjà traité). Message ordinaire : toujours vrai. */
    private fun nouveau(l: LiaisonMur, o: JSONObject): Boolean {
        if (!Fiabilite.numerote(o)) return true
        val e = entrees.getOrPut(l.id) { EntreeFiable() }
        val neuf = e.neuf(o)
        l.envoyer(e.accuse())
        return neuf
    }

    private fun servir(s: Socket) {
        val l = LiaisonMur(s)
        var transfere = false
        try {
            s.tcpNoDelay = true
            s.soTimeout = 8000   // chaque tablette envoie un battement toutes les 2 s : 8 s de silence = liaison morte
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
                        // les messages importants qui attendaient cette tablette repartent avant tout le reste, dans l'ordre
                        val so = sorties.getOrPut(id) { SortieFiable() }
                        val attendus = so.toutRenvoyer(MurProto.maintenant())
                        if (attendus.isNotEmpty()) Log.i("EntitiLiaison", "chef : " + attendus.size + " message(s) important(s) remis à " + id + " après la coupure")
                        for (m in attendus) l.envoyer(m)
                        liaisons.put(id, l)?.let { if (it !== l) it.fermer() }
                        surArrivee(l, o)
                    }
                    // une tablette demande le flux vidéo de l'appli : la connexion est confiée à l'hôte d'appli (flux binaire)
                    "flux" -> { transfere = true; AppliHote.prendre(s); return }
                    "p" -> l.envoyer(JSONObject().put("t", "r").put("t0", o.optLong("t0")).put("tc", MurProto.maintenant()))
                    "ack" -> if (l.id.isNotEmpty()) sorties[l.id]?.acquitter(o.optString("ep"), o.optLong("a"))
                    else -> if (l.id.isNotEmpty() && nouveau(l, o)) {
                        if (o.optString("t") == "essai") Log.i("EntitiLiaison", "chef : essai " + o.optInt("n") + " reçu de " + l.id)
                        else surMessage(l, o)
                    }
                }
            }
        } catch (e: Exception) {
        } finally {
            if (!transfere) l.fermer()
            if (l.id.isNotEmpty() && liaisons.remove(l.id, l)) surDepart(l)
        }
    }
}

/** Pour les essais : coupure de réseau simulée (la liaison est fermée et ne se rétablit qu'après le délai). */
object LiaisonEssai {
    @Volatile var coupureJusqua = 0L
    fun coupee(): Boolean = MurProto.maintenant() < coupureJusqua

    /** Commandes des essais automatiques (adb) : coupure simulée, envoi de messages importants numérotés, rejeu pour vérifier les doublons. */
    fun executer(a: String, u: String, ctx: Context? = null) {
        val ch = Mur.chef
        val cl = Mur.client
        when (a) {
            "liaison-coupure" -> {
                val s = u.toLongOrNull() ?: 10L
                coupureJusqua = MurProto.maintenant() + s * 1000
                Log.i("EntitiLiaison", "essai : coupure du réseau simulée pendant $s s")
                cl?.couper()
            }
            "liaison-envoi" -> {
                val p = u.split(":")
                val debut = p.getOrNull(0)?.toIntOrNull() ?: 1
                val nb = p.getOrNull(1)?.toIntOrNull() ?: 5
                for (n in debut until debut + nb) {
                    val m = JSONObject().put("t", "essai").put("n", n)
                    if (ch != null) { for (e in ch.plan) if (e.id != ch.monId) Reunion.serveur?.envoyerA(e.id, m) } else cl?.envoyer(m)
                }
                Log.i("EntitiLiaison", "essai : $nb message(s) important(s) envoyé(s) à partir du numéro $debut")
            }
            "liaison-rejeu" -> {
                if (ch != null) { for (e in ch.plan) if (e.id != ch.monId) Reunion.serveur?.rejouerVers(e.id) } else cl?.rejouerEssai()
                Log.i("EntitiLiaison", "essai : derniers messages renvoyés une deuxième fois (doublons)")
            }
            "detecteur-visage" -> { val c = ctx; val mo = Mur.moteur; if (c != null && mo != null) Thread { TeteCamera(c, mo).essai() }.start() else Log.i("EntitiScene", "essai détecteur de visage : pas de mur actif") }
            "liaison-etat" -> {
                val att = if (ch != null) (Reunion.serveur?.enAttenteTotal() ?: 0) else (cl?.enAttente() ?: 0)
                Log.i("EntitiLiaison", "essai : état : " + att + " message(s) en attente, qualité " + QualiteLiaison.texte(QualiteLiaison.niveau()) + ", verrou Wi-Fi " + Verrous.wifiTenu + ", multicast " + Verrous.multicastTenu)
            }
        }
    }
}

/**
 * Côté écran en plus : se connecte au chef que lui désigne la réunion (adresse fournie), se reconnecte tout de suite après chaque coupure.
 * Battement toutes les 2 s (latence mesurée au passage), messages importants numérotés, acquittés, gardés pendant une coupure puis remis.
 */
class MurClient(private val ctx: Context, private val salut: () -> JSONObject,
                private val surMessage: (JSONObject) -> Unit,
                private val surEtat: (Boolean) -> Unit,
                private val horloge: EstimHorloge,
                private val fournisseur: () -> Pair<String, Int>?,
                private val rapport: () -> JSONObject = { JSONObject() }) {
    @Volatile private var actif = false
    @Volatile private var liaison: LiaisonMur? = null
    @Volatile private var fil: Thread? = null
    @Volatile var adresseCourante: Pair<String, Int>? = null
        private set
    private var derniereAdresse: Pair<String, Int>? = null
    private val prefs = ctx.getSharedPreferences("entiti", Context.MODE_PRIVATE)
    private val sortie = SortieFiable()
    private val entree = EntreeFiable()
    val mesure = MesureLatence()
    private val coupures = ArrayList<Long>()
    @Volatile private var derniereReception = 0L
    @Volatile private var echecs = 0

    val connecte: Boolean get() = liaison?.vivant == true
    /** Dernier aller-retour avec le chef, en millisecondes. */
    @Volatile var rtt = 0L
        private set

    /** Messages importants pas encore acquittés par le chef. */
    fun enAttente(): Int = sortie.enAttente()

    /** Les mises à jour qui se remplacent d'elles-mêmes (touchers, mesures) partent tout de suite ; les ordres importants sont gardés jusqu'à l'accusé. */
    fun envoyer(o: JSONObject) {
        if (Fiabilite.importantVersChef(o)) {
            val m = sortie.preparer(o, MurProto.maintenant())
            val l = liaison
            if (l != null && l.vivant) l.envoyer(m)
        } else liaison?.envoyer(o)
    }

    /** Essai : renvoie les derniers messages partis, même acquittés (les doublons doivent être ignorés par le chef). */
    fun rejouerEssai() { val l = liaison ?: return; for (m in sortie.rejeu()) l.envoyer(m) }

    fun demarrer() {
        if (actif) return
        actif = true
        fil = Thread({ boucle() }, "mur-client").apply { isDaemon = true; start() }
    }

    fun arreter() {
        actif = false
        liaison?.fermer()
        fil?.interrupt()
    }

    /** Coupe la liaison actuelle (le chef a changé) : la boucle se reconnecte à la bonne adresse. */
    fun couper() { liaison?.fermer() }

    /** Le réseau revient ou la tablette se réveille : on n'attend pas la fin de la pause, on se reconnecte tout de suite. */
    fun reveiller() { echecs = 0; if (!connecte) fil?.interrupt() }

    /** Qualité de la liaison : 0 bonne, 1 moyenne, 2 mauvaise. */
    fun qualite(): Int {
        val now = MurProto.maintenant()
        val recentes = synchronized(coupures) { coupures.removeAll { now - it > 300000 }; coupures.size }
        return Fiabilite.niveauQualite(mesure.moyenne.toLong(), if (derniereReception == 0L) 0L else now - derniereReception, recentes, connecte)
    }

    fun coupuresRecentes(): Int { val now = MurProto.maintenant(); return synchronized(coupures) { coupures.count { now - it <= 300000 } } }

    private fun boucle() {
        while (actif) {
            if (LiaisonEssai.coupee()) { liaison?.fermer(); dormir(300); continue }
            val adr = fournisseur()
            if (adr == null || !joignable(adr, 1500)) { echecs++; dormir(Math.min(1000L, 250L * echecs)); continue }
            var s: Socket? = null
            var l: LiaisonMur? = null
            var avait = false
            try {
                s = Socket()
                s.connect(InetSocketAddress(adr.first, adr.second), 4000)
                s.tcpNoDelay = true
                s.keepAlive = true
                s.soTimeout = 6000   // le chef répond à chaque battement (2 s) : 6 s de silence = liaison morte, on se reconnecte
                val lv = LiaisonMur(s)
                l = lv
                if (derniereAdresse != null && derniereAdresse != adr) sortie.vider()   // autre chef : les anciens ordres ne le concernent pas
                derniereAdresse = adr
                adresseCourante = adr
                horloge.reinitialiser()
                derniereReception = MurProto.maintenant()
                lv.envoyer(salut())
                // ordres gardés pendant la coupure : ils repartent d'abord, dans l'ordre, avant tout nouvel ordre
                val attendus = sortie.toutRenvoyer(MurProto.maintenant())
                if (attendus.isNotEmpty()) Log.i("EntitiLiaison", "écran : " + attendus.size + " message(s) important(s) remis au chef après la coupure")
                for (m in attendus) lv.envoyer(m)
                liaison = lv
                avait = true
                echecs = 0
                prefs.edit().putString("mur_chef_derniere", adr.first + ":" + adr.second).apply()
                Log.i("EntitiLiaison", "écran : relié au chef " + adr.first)
                surEtat(true)
                Thread({
                    while (actif && lv.vivant) {
                        val now = MurProto.maintenant()
                        lv.envoyer(JSONObject().put("t", "p").put("t0", now))
                        for (m in sortie.aRenvoyer(now, 3000)) lv.envoyer(m)
                        dormir(if (horloge.pret) 2000 else 400)
                    }
                }, "mur-ping").apply { isDaemon = true }.start()
                // santé de la tablette remontée au chef toutes les 3 secondes
                Thread({
                    while (actif && lv.vivant) {
                        try { lv.envoyer(rapport().put("t", "sante").put("att", sortie.enAttente()).put("cp", coupuresRecentes()).put("ql", qualite())) } catch (e: Throwable) { }
                        dormir(3000)
                    }
                }, "mur-sante").apply { isDaemon = true }.start()
                val lecteur = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                while (actif && lv.vivant) {
                    val ligne = lecteur.readLine() ?: break
                    derniereReception = MurProto.maintenant()
                    val o = try { JSONObject(ligne) } catch (e: Exception) { continue }
                    recu(lv, o)
                }
            } catch (e: Exception) {
            } finally {
                liaison?.fermer()
                l?.fermer()
                liaison = null
                adresseCourante = null
                try { s?.close() } catch (e: Exception) { }
                if (avait) {
                    synchronized(coupures) { coupures.add(MurProto.maintenant()) }
                    Log.i("EntitiLiaison", "écran : liaison coupée, reconnexion immédiate (" + sortie.enAttente() + " message(s) important(s) en attente)")
                    Journal.ajouter("Liaison avec le chef coupée : reconnexion automatique")
                }
                surEtat(false)
            }
            dormir(if (echecs == 0) 150 else Math.min(1000L, 250L * (echecs + 1)))
            echecs++
        }
    }

    private fun recu(l: LiaisonMur, o: JSONObject) {
        when (o.optString("t")) {
            "r" -> {
                val t1 = MurProto.maintenant()
                rtt = t1 - o.optLong("t0")
                mesure.ajouter(rtt)
                horloge.ajouter(o.optLong("t0"), o.optLong("tc"), t1)
                if (mesure.nombre % 15 == 0) {
                    Log.i("EntitiLiaison", "latence : dernière " + rtt + " ms, moyenne " + Math.round(mesure.moyenne) + " ms, maximum " + mesure.maximum + " ms (" + mesure.nombre + " mesures), coupures récentes " + coupuresRecentes() + ", qualité " + qualite())
                    if (mesure.nombre % 150 == 0) { Journal.ajouter("Liaison : latence moyenne " + Math.round(mesure.moyenne) + " ms, maximum " + mesure.maximum + " ms"); mesure.remettre() }
                }
            }
            "ack" -> sortie.acquitter(o.optString("ep"), o.optLong("a"))
            else -> {
                var neuf = true
                if (Fiabilite.numerote(o)) { neuf = entree.neuf(o); l.envoyer(entree.accuse()) }
                if (neuf) {
                    if (o.optString("t") == "essai") Log.i("EntitiLiaison", "écran : essai " + o.optInt("n") + " reçu du chef")
                    else try { surMessage(o) } catch (e: Throwable) { }
                }
            }
        }
    }

    private fun dormir(ms: Long) { try { Thread.sleep(ms) } catch (e: InterruptedException) { } }

    private fun joignable(a: Pair<String, Int>, ms: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(a.first, a.second), ms) }
        true
    } catch (e: Exception) { false }
}
