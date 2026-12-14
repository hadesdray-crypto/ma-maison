package fr.hadesdray.mamaison

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import org.json.JSONObject
import kotlin.math.roundToInt

/** Météo du moment, par le service gratuit open-meteo (aucune clé). Tout se fait hors du fil de l'écran. */
class Ciel(val temperature: Int, val code: Int, val ventKmh: Int, val directionDeg: Int, val jour: Boolean, val ville: String) {
    /** Nom de l'icône bijou. */
    val icone: String get() = when (code) {
        0 -> if (jour) "soleil" else "lune"
        1, 2 -> if (jour) "soleil_nuage" else "lune_nuage"
        3 -> "nuages"
        45, 48 -> "brouillard"
        51, 53, 55, 56, 57, 80, 81, 82 -> "averses"
        61, 63, 65, 66, 67 -> "pluie"
        71, 73, 75, 77, 85, 86 -> "neige"
        95, 96, 99 -> "orage"
        else -> "nuages"
    }

    val libelle: String get() = when (code) {
        0 -> if (jour) "Ciel dégagé" else "Nuit claire"
        1 -> "Plutôt dégagé"
        2 -> "Éclaircies"
        3 -> "Couvert"
        45, 48 -> "Brouillard"
        51, 53, 55 -> "Bruine"
        56, 57 -> "Bruine verglaçante"
        61 -> "Pluie faible"
        63 -> "Pluie"
        65 -> "Forte pluie"
        66, 67 -> "Pluie verglaçante"
        71, 73, 75, 77 -> "Neige"
        80, 81, 82 -> "Averses"
        85, 86 -> "Averses de neige"
        95, 96, 99 -> "Orage"
        else -> "Variable"
    }

    /** « 25 km/h nord-ouest » : le vent vient de cette direction. */
    val vent: String get() = "$ventKmh km/h " + Meteo.directionEnLettres(directionDeg)
}

object Meteo {
    private const val PERIODE = 20 * 60 * 1000L

    fun directionEnLettres(deg: Int): String {
        val noms = arrayOf("nord", "nord-est", "est", "sud-est", "sud", "sud-ouest", "ouest", "nord-ouest")
        return noms[(((deg % 360) + 360) % 360 / 45f + 0.5f).toInt() % 8]
    }

    private fun prefs(c: Context) = c.getSharedPreferences("maison", Context.MODE_PRIVATE)

    fun aLaPermission(c: Context): Boolean = Build.VERSION.SDK_INT < 23 ||
        c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Position du téléphone (dernière connue, si l'accès est donné), sinon la ville saisie dans Réglages. Null si rien. */
    fun position(c: Context): Triple<Double, Double, String>? {
        val p = prefs(c)
        if (aLaPermission(c)) {
            try {
                val lm = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                var meilleur: android.location.Location? = null
                for (f in lm.getProviders(true)) {
                    val l = try { lm.getLastKnownLocation(f) } catch (e: SecurityException) { null } ?: continue
                    if (meilleur == null || l.time > meilleur.time) meilleur = l
                }
                if (meilleur != null) {
                    p.edit().putString("meteo_lat", meilleur.latitude.toString()).putString("meteo_lon", meilleur.longitude.toString()).apply()
                    return Triple(meilleur.latitude, meilleur.longitude, p.getString("meteo_ville", "") ?: "")
                }
            } catch (e: Throwable) { }
        }
        val lat = p.getString("meteo_lat", null)?.toDoubleOrNull()
        val lon = p.getString("meteo_lon", null)?.toDoubleOrNull()
        if (lat != null && lon != null) return Triple(lat, lon, p.getString("meteo_ville", "") ?: "")
        return null
    }

    /** Cherche une ville (service gratuit open-meteo) et la retient. Renvoie son nom, ou null si introuvable. */
    fun choisirVille(c: Context, nom: String): String? {
        val t = Reseau.lire("https://geocoding-api.open-meteo.com/v1/search?count=1&language=fr&format=json&name=" + Reseau.encode(nom.trim()), 8000) ?: return null
        return try {
            val r = JSONObject(t).optJSONArray("results")?.optJSONObject(0) ?: return null
            val ville = r.optString("name")
            prefs(c).edit()
                .putString("meteo_lat", r.getDouble("latitude").toString())
                .putString("meteo_lon", r.getDouble("longitude").toString())
                .putString("meteo_ville", ville)
                .putLong("meteo_vue", 0).apply()
            ville
        } catch (e: Exception) { null }
    }

    /** Dernière météo retenue (même ancienne), pour afficher tout de suite quelque chose. */
    fun retenue(c: Context): Ciel? = lireRetenue(prefs(c))

    private fun lireRetenue(p: android.content.SharedPreferences): Ciel? {
        val t = p.getString("meteo_json", null) ?: return null
        return try { depuis(JSONObject(t), p.getString("meteo_ville", "") ?: "") } catch (e: Exception) { null }
    }

    private fun depuis(o: JSONObject, ville: String): Ciel? {
        val cur = o.optJSONObject("current") ?: return null
        if (!cur.has("temperature_2m")) return null
        return Ciel(
            cur.getDouble("temperature_2m").roundToInt(), cur.optInt("weather_code", 3),
            cur.optDouble("wind_speed_10m", 0.0).roundToInt(), cur.optInt("wind_direction_10m", 0),
            cur.optInt("is_day", 1) == 1, ville
        )
    }

    /** Météo à jour (au plus une demande toutes les 20 minutes). Hors du fil de l'écran. Null si rien de connu. */
    fun lire(c: Context, forcer: Boolean = false): Ciel? {
        val p = prefs(c)
        val pos = position(c) ?: return null
        val vue = p.getLong("meteo_vue", 0)
        if (!forcer && System.currentTimeMillis() - vue < PERIODE) lireRetenue(p)?.let { return it }
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${pos.first}&longitude=${pos.second}" +
            "&current=temperature_2m,weather_code,wind_speed_10m,wind_direction_10m,is_day&wind_speed_unit=kmh&timezone=auto"
        val t = Reseau.lire(url, 8000) ?: return lireRetenue(p)
        return try {
            val ciel = depuis(JSONObject(t), pos.third) ?: return lireRetenue(p)
            p.edit().putString("meteo_json", t).putLong("meteo_vue", System.currentTimeMillis()).apply()
            ciel
        } catch (e: Exception) { lireRetenue(p) }
    }
}
