package fr.hadesdray.entiti

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build

/**
 * Auto-test, auto-analyse, auto-réparation : toutes les 10 secondes la tablette vérifie sa liaison, sa mémoire et son Wi-Fi,
 * répare ce qu'elle peut (serveur de liaison, liaison avec le chef, Wi-Fi) et écrit ce qu'elle a fait dans le journal.
 */
object AutoSoin {
    class Ligne(val ok: Boolean, val texte: String)

    private var serveurMuet = 0
    private var sansLiaison = 0
    private var memoireHaute = 0

    private fun tas(): Pair<Long, Long> {
        val r = Runtime.getRuntime()
        return Pair((r.totalMemory() - r.freeMemory()) / (1024 * 1024), r.maxMemory() / (1024 * 1024))
    }

    /** Le rapport de santé : une ligne par vérification. */
    fun test(c: Context): List<Ligne> {
        val a = c.applicationContext
        val l = ArrayList<Ligne>()
        try {
            val wm = a.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val ip = Reunion.monIp()
            l.add(Ligne(wm.isWifiEnabled && ip != null, if (ip != null) "Wi-Fi : relié, adresse $ip, qualité " + Sante.qualiteReseau(a) + " %" else "Wi-Fi : pas de réseau"))
        } catch (e: Throwable) { l.add(Ligne(false, "Wi-Fi : illisible")) }
        val port = Reunion.serveur?.port ?: MurProto.PORT_TCP
        val repond = Reunion.interroger("127.0.0.1", port, 800)
        l.add(Ligne(repond, "Serveur de liaison (port $port) : " + (if (repond) "répond" else "ne répond pas")))
        l.add(Ligne(Reunion.udpActif, if (Reunion.udpActif) "Annonces par diffusion : actives" else "Annonces par diffusion : bloquées (le mDNS et le balayage du réseau prennent le relais)"))
        val n = Reunion.presents().size
        l.add(Ligne(true, "Découverte : $n autre(s) tablette(s) en vue"))
        val chef = Reunion.chef()
        l.add(Ligne(chef != null, if (Mur.chef != null) "Chef : cette tablette" else if (chef != null) "Chef : " + chef.nom else "Chef : aucun pour l'instant"))
        val ch = Mur.chef
        val cl = Mur.client
        if (ch != null) l.add(Ligne(true, "Liaison : " + (ch.plan.count { it.connecte && it.id != ch.monId }) + " écran(s) relié(s), qualité " + QualiteLiaison.texte(QualiteLiaison.niveau()) + ", " + (Reunion.serveur?.enAttenteTotal() ?: 0) + " message(s) important(s) en attente"))
        else if (cl != null) l.add(Ligne(cl.connecte, if (cl.connecte) "Liaison avec le chef : " + QualiteLiaison.texte(cl.qualite()) + ", latence " + cl.rtt + " ms (moyenne " + Math.round(cl.mesure.moyenne) + " ms, maximum " + cl.mesure.maximum + " ms), " + cl.coupuresRecentes() + " coupure(s) en 5 min, " + cl.enAttente() + " message(s) en attente" else "Liaison avec le chef : coupée (reconnexion automatique, " + cl.enAttente() + " message(s) gardé(s))"))
        l.add(Ligne(true, "Verrous Wi-Fi : " + (if (Verrous.wifiTenu) "haute performance pris" else "non pris") + ", découverte multicast " + (if (Verrous.multicastTenu) "active" else "inactive")))
        val m = Mur.moteur
        if (m != null && !m.estChef && cl != null) l.add(Ligne(m.horloge.pret, if (m.horloge.pret) "Horloge commune : réglée à " + m.horloge.precision + " ms près" else "Horloge commune : pas encore réglée"))
        l.add(Ligne(true, "Bluetooth : " + Proximite.etat()))
        val t = tas()
        l.add(Ligne(t.first * 100 < t.second * 85, "Mémoire : " + t.first + " Mo utilisés sur " + t.second + " Mo"))
        if (m != null) l.add(Ligne(m.qualiteEffets < 3, "Effets : niveau " + m.qualiteEffets + (if (m.qualiteEffets == 0) " (tous les effets)" else " (allégés pour rester fluide)")))
        l.add(Ligne(true, "Veille : " + (if (Dormance.verrouActif) "liaison gardée écran éteint" else "normale") + (if (Dormance.branchee(a)) ", tablette branchée" else ", sur batterie")))
        return l
    }

    /** Une passe de surveillance et de réparation (hors du fil de l'écran). */
    fun cycle(c: Context) {
        val a = c.applicationContext
        // 1. le serveur de liaison doit répondre à un appel local
        val port = Reunion.serveur?.port ?: MurProto.PORT_TCP
        val occupe = (Reunion.serveur?.connectes()?.size ?: 0) > 0   // des écrans sont reliés : le serveur marche, rien à réparer
        if (!occupe && !Reunion.interroger("127.0.0.1", port, 2500, 3000)) {
            serveurMuet++
            if (serveurMuet >= 3) { serveurMuet = 0; Journal.ajouter("Réparation : le serveur de liaison ne répond plus, redémarrage"); Reunion.relancerServeur() }
        } else serveurMuet = 0
        // 2. Wi-Fi coupé : on le rallume quand Android le permet
        try {
            val wm = a.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (!wm.isWifiEnabled && Build.VERSION.SDK_INT < 29) {
                @Suppress("DEPRECATION") wm.isWifiEnabled = true
                Journal.ajouter("Réparation : Wi-Fi coupé, rallumé")
            }
        } catch (e: Throwable) { }
        // 3. écran en plus sans liaison depuis trop longtemps : on coupe pour repartir sur une connexion neuve et on cherche à nouveau
        val cl = Mur.client
        if (cl != null && !cl.connecte && Reunion.chefId.isNotEmpty()) {
            sansLiaison += 10
            if (sansLiaison >= 30) { sansLiaison = 0; Journal.ajouter("Réparation : liaison avec le chef perdue, nouvelle recherche"); cl.couper(); Reunion.balayer() }
        } else sansLiaison = 0
        // 4. mémoire presque pleine : on allège les effets sur cette tablette et on libère ce qui traîne
        val t = tas()
        if (t.first * 100 >= t.second * 85) {
            memoireHaute++
            if (memoireHaute >= 2) {
                memoireHaute = 0
                val m = Mur.moteur
                if (m != null && m.qualiteEffets < 2) { m.qualiteEffets = 2; Journal.ajouter("Mémoire presque pleine (" + t.first + " Mo sur " + t.second + " Mo) : effets allégés sur cette tablette") }
                System.gc()
            }
        } else memoireHaute = 0
        // 5. veille légère
        Dormance.ajuster(a)
    }
}
