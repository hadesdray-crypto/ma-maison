package fr.hadesdray.entiti

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File

/**
 * Autotest de la tablette : au démarrage du service (après 45 s) puis toutes les 10 minutes.
 * Six contrôles (réseau, service, chef trouvé, mur affiché, mémoire, version à jour) ; chaque problème déclenche une réparation
 * automatique (relancer le service, refaire la découverte, refaire l'élection, remettre le zoom à 1, vider le cache, vérifier la mise à jour).
 * Tout est écrit dans le journal de diagnostic et dans la page « État ».
 */
object Autotest {
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var boucle = false
    private const val PERIODE = 10 * 60 * 1000L
    private var echecsChef = 0
    private var zoomVu = -1.0
    @Volatile private var enCours = false

    fun demarrer(c: Context, premier: Long = 45000L) {
        if (boucle) return
        boucle = true
        val app = c.applicationContext
        val r = object : Runnable { override fun run() { if (!boucle) return; lancer(app); ui.postDelayed(this, PERIODE) } }
        ui.postDelayed(r, premier)
    }

    fun arreter() { boucle = false }

    /** Lance un autotest sans bloquer l'écran ; le résultat est dans Suivi.dernierAutotest. */
    fun lancer(c: Context) {
        if (enCours) return
        enCours = true
        val app = c.applicationContext
        Thread { try { faire(app) } catch (e: Throwable) { Suivi.autotest(app, "erreur de l'autotest : " + e) } finally { enCours = false } }.apply { isDaemon = true }.start()
    }

    private fun faire(c: Context) {
        val p = c.getSharedPreferences("entiti", Context.MODE_PRIVATE)
        val pb = ArrayList<String>()
        val role = Mur.role(c)
        val m = Mur.moteur

        // 1) réseau
        val ip = Diagnostic.adresseIp()
        if (ip == "inconnue") pb.add("réseau absent")

        // 2) service vivant
        if (role.isNotEmpty() && !LiaisonService.vivant) {
            pb.add("service arrêté"); Suivi.reparation(c, "service relancé"); LiaisonService.synchroniser(c)
        }

        // 3) chef trouvé
        if (role.isNotEmpty()) {
            val lie = Mur.chef != null || Mur.client?.connecte == true
            if (lie) echecsChef = 0
            else {
                echecsChef++
                pb.add("chef introuvable (" + echecsChef + ")")
                when (echecsChef) {
                    1 -> { Suivi.reparation(c, "découverte refaite (liaison relancée)"); Diagnostic.relancer(c, false) }
                    2 -> { Suivi.reparation(c, "élection refaite"); try { Reunion.imposerChef("") } catch (e: Throwable) { } }
                    else -> { Suivi.reparation(c, "application relancée"); echecsChef = 0; Diagnostic.relancer(c, true) }
                }
            }
        }

        // 4) mur affiché (écran en plus relié, mode rassemblé)
        val cl = Mur.client
        if (cl != null && cl.connecte && Mur.mode(c) == "rassembler" && PremierPlan.activite !is EcranPlusActivity && !AutoMaj.enAttente(c)) {
            pb.add("mur non affiché"); Suivi.reparation(c, "mur rouvert")
            ui.post { try { Mur.rouvrirMur(c) } catch (e: Throwable) { } }
        }

        // zoom bloqué hors de 1 pendant deux autotests de suite : on le remet à 1
        val z = m?.zoom ?: 1.0
        if (z < 0.999 && Math.abs(z - zoomVu) < 0.001) {
            pb.add("zoom resté à " + String.format("%.2f", z)); Suivi.reparation(c, "zoom remis à 1")
            ui.post { Diagnostic.zoom1() }; zoomVu = -1.0
        } else zoomVu = if (z < 0.999) z else -1.0

        // 5) mémoire
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo(); am.getMemoryInfo(mi)
        if (mi.lowMemory || mi.availMem < 90L * 1048576) {
            pb.add("mémoire basse (" + mi.availMem / 1048576 + " Mo libres)")
            var n = 0L
            c.cacheDir.listFiles()?.forEach { f -> if (f.name != "maj") { n += taille(f); f.deleteRecursively() } }
            System.gc()
            Suivi.reparation(c, "cache vidé (" + n / 1024 + " Ko)")
        }

        // 6) version à jour
        if (MiseAJour.disponible(c) != null || AutoMaj.enAttente(c)) {
            pb.add("version " + (MiseAJour.disponible(c)?.optString("nom") ?: "") + " pas installée")
            Suivi.reparation(c, "vérification de mise à jour immédiate")
            AutoMaj.verifier(c, true)
            if (AutoMaj.enAttente(c) && File(p.getString("maj_fichier", "") ?: "").exists()) ui.post { AutoMaj.proposer(c) }
        }

        Suivi.autotest(c, if (pb.isEmpty()) "tout va bien (réseau " + ip + ", " + (if (Mur.chef != null) "chef" else if (cl != null) "écran relié" else "sans rôle") + ", mémoire " + mi.availMem / 1048576 + " Mo libres)" else pb.size.toString() + " problème(s) : " + pb.joinToString(", "))
    }

    private fun taille(f: File): Long = if (f.isFile) f.length() else (f.listFiles()?.sumOf { taille(it) } ?: 0L)
}
