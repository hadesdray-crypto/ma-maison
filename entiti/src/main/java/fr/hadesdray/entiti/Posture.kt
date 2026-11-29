package fr.hadesdray.entiti

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import org.json.JSONObject

/** Ce que l'accéléromètre dit de la tablette : verticale (fenêtre), penchée, à plat (sol), et si elle est immobile. */
object Posture {
    /** Classe la posture d'après l'accélération (m/s²) : « plat » (écran vers le haut ou le bas), « vertical », « penche ». */
    fun classer(ax: Double, ay: Double, az: Double): String {
        val g = Math.sqrt(ax * ax + ay * ay + az * az)
        if (g < 1.0) return "penche"
        val c = Math.abs(az) / g   // 1 = à plat, 0 = debout
        return if (c > 0.90) "plat" else if (c < 0.40) "vertical" else "penche"
    }

    @Volatile var courante = "inconnue"
        private set
    @Volatile var immobile = false
        private set
    @Volatile var surDessus = true   // à plat : écran vers le haut
        private set

    private var sm: SensorManager? = null
    private var ecoute: SensorEventListener? = null
    private var lx = 0.0; private var ly = 0.0; private var lz = 9.8
    private var moyMag = 9.8; private var variation = 0.0
    private var dernierEnvoi = 0L
    private var dernierEtat = ""
    private var candidate = ""; private var depuis = 0L
    private var immPrec = false

    /** Même classement, avec une marge autour des seuils pour ne pas basculer sans cesse quand la tablette est posée à la limite. */
    fun classerAvecMarge(ax: Double, ay: Double, az: Double, avant: String): String {
        val g = Math.sqrt(ax * ax + ay * ay + az * az)
        if (g < 1.0) return if (avant == "inconnue") "penche" else avant
        val c = Math.abs(az) / g
        return when (avant) {
            "plat" -> if (c > 0.85) "plat" else classer(ax, ay, az)
            "vertical" -> if (c < 0.48) "vertical" else classer(ax, ay, az)
            "penche" -> if (c > 0.93) "plat" else if (c < 0.35) "vertical" else "penche"
            else -> classer(ax, ay, az)
        }
    }

    @Synchronized fun demarrer(c: Context) {
        if (ecoute != null) return
        try {
            val m = c.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            val s = m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            val l = object : SensorEventListener {
                override fun onAccuracyChanged(s: Sensor?, a: Int) {}
                override fun onSensorChanged(e: SensorEvent) { maj(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble()) }
            }
            m.registerListener(l, s, SensorManager.SENSOR_DELAY_NORMAL)
            sm = m; ecoute = l
            Log.i("EntitiGeste", "posture : accéléromètre écouté")
        } catch (e: Throwable) { }
    }

    @Synchronized fun arreter() {
        try { ecoute?.let { sm?.unregisterListener(it) } } catch (e: Throwable) { }
        ecoute = null; sm = null; courante = "inconnue"
    }

    private fun maj(x: Double, y: Double, z: Double) {
        lx = lx * 0.8 + x * 0.2; ly = ly * 0.8 + y * 0.2; lz = lz * 0.8 + z * 0.2
        val mag = Math.sqrt(x * x + y * y + z * z)
        variation = variation * 0.9 + Math.abs(mag - moyMag) * 0.1
        moyMag = moyMag * 0.9 + mag * 0.1
        val brute = classerAvecMarge(lx, ly, lz, courante)
        // une posture ne change qu'après 2 s de stabilité : plus de va-et-vient penchée / verticale à la limite
        val t0 = System.currentTimeMillis()
        if (brute != candidate) { candidate = brute; depuis = t0 }
        val nouvelle = if (courante == "inconnue" || t0 - depuis >= 2000) brute else courante
        val imm = if (immPrec) variation < 0.25 else variation < 0.12
        immPrec = imm
        surDessus = lz > 0
        courante = nouvelle; immobile = imm
        val etat = nouvelle + (if (imm) "-immobile" else "-bouge")
        val t = System.currentTimeMillis()
        if (etat != dernierEtat && t - dernierEnvoi > 1500 || t - dernierEnvoi > 8000) {
            if (etat != dernierEtat) Log.i("EntitiGeste", "posture : " + nouvelle + (if (imm) ", immobile" else ", en mouvement"))
            dernierEtat = etat; dernierEnvoi = t
            Mur.annoncerPosture(JSONObject().put("t", "posture").put("p", nouvelle).put("i", imm).put("h", surDessus))
        }
    }

    /** Rôle que le chef donne à une tablette selon sa posture : à plat et immobile = sol, vertical = fenêtre. */
    fun role(p: String, immobile: Boolean): String = when {
        p == "plat" && immobile -> "sol"
        p == "vertical" -> "fenetre"
        p == "plat" -> "sol-mobile"
        else -> "penche"
    }

    fun nomFr(p: String): String = when (p) { "plat" -> "à plat"; "vertical" -> "verticale"; "penche" -> "penchée"; else -> "inconnue" }
    fun roleFr(r: String): String = when (r) { "sol" -> "sol"; "fenetre" -> "fenêtre"; "sol-mobile" -> "sol (bouge)"; else -> "inclinée" }
}
