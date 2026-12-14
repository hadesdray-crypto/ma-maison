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

/** Écoute de la voix : donne le volume réel du micro (pour gonfler l'essaim) puis le texte compris. */
class Ecoute(private val ctx: Context) {
    private var rec: SpeechRecognizer? = null

    fun disponible(): Boolean = SpeechRecognizer.isRecognitionAvailable(ctx)

    /** À appeler sur le fil de l'écran. erreur : code Android (7 = rien compris, 6 = silence, 9 = accès refusé…). */
    fun demarrer(surVolume: (Float) -> Unit, surTexte: (String) -> Unit, surErreur: (Int) -> Unit) {
        arreter()
        val r = SpeechRecognizer.createSpeechRecognizer(ctx)
        rec = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rms: Float) { surVolume(((rms + 2f) / 12f).coerceIn(0f, 1f)) }
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(e: Int) { surErreur(e) }
            override fun onResults(b: Bundle?) {
                val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (t.isNullOrBlank()) surErreur(SpeechRecognizer.ERROR_NO_MATCH) else surTexte(t)
            }
            override fun onPartialResults(b: Bundle?) {}
            override fun onEvent(t: Int, b: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
        r.startListening(i)
    }

    fun arreter() {
        try { rec?.cancel(); rec?.destroy() } catch (e: Exception) { }
        rec = null
    }
}

