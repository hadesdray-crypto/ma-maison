package fr.hadesdray.mamaison

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Voix de l'IA : lit les réponses à voix haute avec la voix choisie dans Réglages > Voix de l'IA. */
class Voix(private val ctx: Context) {
    private val ui = Handler(Looper.getMainLooper())
    private val prefs = ctx.getSharedPreferences("maison", Context.MODE_PRIVATE)
    private var tts: TextToSpeech? = null
    private var pret = false
    private val attente = ArrayList<(TextToSpeech?) -> Unit>()
    @Volatile private var dernierMot = 0L
    private var parle = false

    private fun preparer(suite: (TextToSpeech?) -> Unit) {
        val t = tts
        if (t != null && pret) { suite(t); return }
        attente.add(suite)
        if (t != null) return
        tts = TextToSpeech(ctx.applicationContext) { statut ->
            pret = statut == TextToSpeech.SUCCESS
            val m = tts
            if (pret && m != null) {
                try { m.language = Locale.FRANCE } catch (e: Exception) { }
                appliquer(m)
            }
            val l = ArrayList(attente)
            attente.clear()
            for (f in l) f(if (pret) m else null)
        }
    }

    /** Voix (de langue française) choisie, vitesse et hauteur. */
    private fun appliquer(m: TextToSpeech) {
        try {
            val nom = prefs.getString("voix_nom", "") ?: ""
            if (nom.isNotEmpty()) m.voices?.firstOrNull { it.name == nom }?.let { m.voice = it }
            m.setSpeechRate(prefs.getFloat("voix_vitesse", 1f))
            m.setPitch(prefs.getFloat("voix_aigu", 1f))
        } catch (e: Exception) { }
    }

    fun voixFrancaises(suite: (List<Voice>) -> Unit) {
        preparer { m ->
            val l = try { m?.voices?.filter { it.locale.language == "fr" }?.sortedBy { it.name } ?: emptyList() } catch (e: Exception) { emptyList() }
            suite(l)
        }
    }

    fun choisir(v: Voice?) { prefs.edit().putString("voix_nom", v?.name ?: "").apply() }
    fun reglerVitesse(x: Float) { prefs.edit().putFloat("voix_vitesse", x).apply() }
    fun reglerAigu(x: Float) { prefs.edit().putFloat("voix_aigu", x).apply() }
    fun vitesse() = prefs.getFloat("voix_vitesse", 1f)
    fun aigu() = prefs.getFloat("voix_aigu", 1f)
    fun nomChoisi() = prefs.getString("voix_nom", "") ?: ""

    /** Lit le texte. surMot est appelé à chaque mot prononcé (ou au rythme de la parole si le moteur ne donne pas les mots). */
    fun parler(texte: String, surMot: () -> Unit, fini: () -> Unit) {
        preparer { m ->
            if (m == null) { fini(); return@preparer }
            appliquer(m)
            val morceaux = decouper(texte)
            if (morceaux.isEmpty()) { fini(); return@preparer }
            parle = true
            dernierMot = 0
            val rythme = object : Runnable {
                override fun run() {
                    if (!parle) return
                    // le moteur ne donne pas les mots : pulse régulier
                    if (System.currentTimeMillis() - dernierMot > 700) surMot()
                    ui.postDelayed(this, 330)
                }
            }
            m.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { if (id == "fin") ui.post { parle = false; ui.removeCallbacks(rythme); fini() } }
                @Suppress("OVERRIDE_DEPRECATION")
                override fun onError(id: String?) { ui.post { parle = false; ui.removeCallbacks(rythme); fini() } }
                override fun onRangeStart(id: String?, debut: Int, fin: Int, frame: Int) {
                    dernierMot = System.currentTimeMillis()
                    ui.post { surMot() }
                }
            })
            ui.postDelayed(rythme, 900)
            morceaux.forEachIndexed { i, t ->
                val id = if (i == morceaux.size - 1) "fin" else "m$i"
                m.speak(t, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
            }
        }
    }

    private fun decouper(t: String): List<String> {
        val r = ArrayList<String>()
        var reste = t.trim()
        while (reste.isNotEmpty()) {
            if (reste.length <= 3000) { r.add(reste); break }
            var c = reste.lastIndexOf('.', 3000)
            if (c < 500) c = 3000
            r.add(reste.substring(0, c + 1))
            reste = reste.substring(c + 1).trim()
        }
        return r
    }

    fun arreter() {
        parle = false
        try { tts?.stop() } catch (e: Exception) { }
    }

    fun liberer() {
        arreter()
        try { tts?.shutdown() } catch (e: Exception) { }
        tts = null
        pret = false
    }
}

/** Question posée à l'IA locale du PC fixe, par la passerelle (route /ia, qui parle à Ollama). Hors du fil de l'écran. */
object IaPc {
    class Reponse(val texte: String, val recherche: Boolean, val erreur: String)

    fun demander(base: String, question: String): Reponse = try {
        val c = URL("$base/ia").openConnection() as HttpURLConnection
        c.connectTimeout = 4000
        c.readTimeout = 180_000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(JSONObject().put("question", question).toString().toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        val corps = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        c.disconnect()
        val o = try { JSONObject(corps) } catch (e: Exception) { JSONObject() }
        if (code in 200..299 && o.optString("reponse").isNotEmpty()) Reponse(o.optString("reponse"), o.optBoolean("recherche", false), "")
        else if (code == 404 && o.optString("erreur").isEmpty()) Reponse("", false, "La passerelle du PC est trop ancienne pour l'IA : mets passerelle.js à jour sur le PC.")
        else Reponse("", false, o.optString("erreur", "L'IA du PC n'a pas répondu."))
    } catch (e: Exception) {
        Reponse("", false, "Le PC ne répond pas.")
    }
}
