package app.zona

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/** Voces en español instaladas (sin las que requieren internet, que fallan corriendo sin señal). */
fun spanishVoices(t: TextToSpeech): List<Voice> = runCatching {
    t.voices.orEmpty().filter { it.locale.language == "es" && !it.isNetworkConnectionRequired && "notinstalled" !in it.features }
        .sortedWith(compareBy({ it.locale.country != "US" && it.locale.country != "MX" && it.locale.country != "CO" }, { it.name }))
}.getOrDefault(emptyList())

/** Nombre legible: "Latinoamérica · voz 3" / "España · voz 1". */
fun voiceLabel(v: Voice, i: Int): String {
    val region = when (v.locale.country) { "ES" -> "España"; "US", "MX", "CO", "419" -> "Latinoamérica"; else -> v.locale.displayCountry.ifEmpty { "Español" } }
    return "$region · voz ${i + 1}"
}

fun applyVoice(t: TextToSpeech, c: Context) {
    val name = Prefs.voiceName(c)
    val v = name?.let { n -> runCatching { t.voices.orEmpty().firstOrNull { it.name == n } }.getOrNull() }
    if (v != null) t.voice = v
    else t.language = Locale.forLanguageTag("es-US").takeIf { t.isLanguageAvailable(it) >= 0 } ?: Locale("es")
    t.setSpeechRate(Prefs.voiceRate(c))
    t.setPitch(Prefs.voicePitch(c))
}
