package fr.hadesdray.entiti

import org.json.JSONObject
import java.util.UUID

/*
 * Messages importants entre le chef et les tablettes : numérotés, acquittés, renvoyés s'ils ne sont pas acquittés, jamais traités deux fois.
 * Calculs purs (sans Android) : testés par FiabiliteTest.
 *
 *  - l'émetteur garde chaque message jusqu'à son accusé ; pendant une coupure, les messages attendent ; à la reconnexion ils repartent dans l'ordre ;
 *  - le récepteur ne traite un message que s'il porte un numéro plus grand que le dernier reçu de cet émetteur (même « ep » = même session d'émetteur) ;
 *  - l'accusé est cumulatif : « j'ai tout reçu jusqu'au numéro a ».
 */
class SortieFiable(private val maxAttente: Int = 300, private val duree: Long = 30000L) {
    /** Identifiant de cette session d'émetteur : si l'appli redémarre, le récepteur repart de zéro. */
    val ep: String = UUID.randomUUID().toString().replace("-", "").take(12)

    private class Entree(val q: Long, val m: JSONObject, val cree: Long, var envoye: Long)

    private val attente = ArrayList<Entree>()
    private var suivant = 1L
    private val derniers = ArrayList<JSONObject>()   // les derniers messages partis (pour l'essai de rejeu : doublons)

    /** Numérote une copie du message et la garde jusqu'à l'accusé. L'appelant l'envoie tout de suite si la liaison est là. */
    @Synchronized fun preparer(o: JSONObject, maintenant: Long): JSONObject {
        val m = JSONObject(o.toString())
        m.put("q", suivant).put("ep", ep)
        attente.add(Entree(suivant, m, maintenant, maintenant))
        suivant++
        derniers.add(m)
        while (derniers.size > 16) derniers.removeAt(0)
        purger(maintenant)
        return m
    }

    private fun purger(maintenant: Long) {
        attente.removeAll { maintenant - it.cree > duree }
        while (attente.size > maxAttente) attente.removeAt(0)
    }

    /** Accusé reçu : tout ce qui porte un numéro jusqu'à `a` est arrivé. Un accusé d'une autre session est ignoré. */
    @Synchronized fun acquitter(epRecu: String, a: Long) {
        if (epRecu != ep) return
        attente.removeAll { it.q <= a }
    }

    /** Tout ce qui n'est pas acquitté, dans l'ordre (à la reconnexion). */
    @Synchronized fun toutRenvoyer(maintenant: Long): List<JSONObject> {
        purger(maintenant)
        for (e in attente) e.envoye = maintenant
        return attente.map { it.m }
    }

    /** Ce qui n'a pas reçu d'accusé depuis plus de `delai` ms (liaison vivante mais message perdu). */
    @Synchronized fun aRenvoyer(maintenant: Long, delai: Long): List<JSONObject> {
        purger(maintenant)
        val l = ArrayList<JSONObject>()
        for (e in attente) if (maintenant - e.envoye >= delai) { e.envoye = maintenant; l.add(e.m) }
        return l
    }

    @Synchronized fun enAttente(): Int = attente.size
    @Synchronized fun vider() { attente.clear() }

    /** Essai : les derniers messages partis, acquittés ou non (pour vérifier que les doublons sont bien ignorés). */
    @Synchronized fun rejeu(): List<JSONObject> = ArrayList(derniers)
}

class EntreeFiable {
    private var ep = ""
    private var dernier = 0L

    /** Vrai si le message est nouveau (à traiter) ; faux si c'est un doublon (déjà traité, à seulement acquitter). */
    @Synchronized fun neuf(o: JSONObject): Boolean {
        val e = o.optString("ep")
        val q = o.optLong("q")
        if (e != ep) { ep = e; dernier = 0L }
        if (q <= dernier) return false
        dernier = q
        return true
    }

    @Synchronized fun accuse(): JSONObject = JSONObject().put("t", "ack").put("ep", ep).put("a", dernier)
}

object Fiabilite {
    /**
     * Vrai si le message est un message important numéroté (il porte à la fois « ep » et « q »).
     * Cause du doublon relevé en 1.6.1 : d'autres messages (santé, annonces) portent aussi une clé « q » (qualité) sans « ep » ;
     * le récepteur les prenait pour des messages numérotés, ce qui remettait son compteur à zéro et laissait passer les renvois.
     */
    fun numerote(o: JSONObject): Boolean = o.has("q") && o.optString("ep").isNotEmpty()

    /** Message d'une tablette vers le chef qui ne doit jamais se perdre (le reste : mesures, touchers, positions, se remplace tout seul). */
    fun importantVersChef(o: JSONObject): Boolean = when (o.optString("t")) {
        "scene", "menu", "demande", "role", "recalage", "reveil", "appli", "cir", "essai" -> true
        "zoom" -> o.optBoolean("f")
        "hub" -> o.optString("a") != "tete"
        else -> false
    }

    /** Message du chef vers une tablette qui ne doit jamais se perdre (les états du bureau, du plan, des scènes sont renvoyés entiers à l'arrivée). */
    fun importantVersTablette(o: JSONObject): Boolean = when (o.optString("t")) {
        "maj", "reveil", "mode", "quitter", "appli", "essai" -> true
        else -> false
    }

    /** Qualité de la liaison : 0 bonne, 1 moyenne, 2 mauvaise (d'après la latence, le silence du chef et les coupures récentes). */
    fun niveauQualite(rttMs: Long, silenceMs: Long, coupuresRecentes: Int, liee: Boolean): Int {
        if (!liee) return 2
        if (silenceMs > 6000 || rttMs > 600 || coupuresRecentes >= 4) return 2
        if (silenceMs > 3500 || rttMs > 200 || coupuresRecentes >= 2) return 1
        return 0
    }
}

/** Mesure de latence : moyenne lissée, maximum et nombre de mesures (sert aux journaux et à l'indicateur). */
class MesureLatence {
    var moyenne = 0.0
        private set
    var maximum = 0L
        private set
    var nombre = 0
        private set

    @Synchronized fun ajouter(ms: Long) {
        val v = Math.max(0L, ms)
        moyenne = if (nombre == 0) v.toDouble() else moyenne * 0.85 + v * 0.15
        if (v > maximum) maximum = v
        nombre++
    }

    @Synchronized fun remettre() { maximum = 0L }
}
