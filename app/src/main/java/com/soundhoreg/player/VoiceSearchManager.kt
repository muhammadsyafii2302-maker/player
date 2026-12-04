package com.soundhoreg.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

sealed class VoiceCommand {
    object Mute : VoiceCommand()
    object Unmute : VoiceCommand()
    data class Preset(val id: PresetId) : VoiceCommand()
    data class Search(val query: String, val play: Boolean = false) : VoiceCommand()
}

/** Mengurai hasil ucapan (beberapa alternatif) menjadi perintah. Perintah non-pencarian diprioritaskan. */
fun parseVoiceCommand(alternatives: List<String>): VoiceCommand? {
    if (alternatives.isEmpty()) return null
    for (alt in alternatives) {
        val t = alt.lowercase(Locale.ROOT).trim()
        if (t.isEmpty()) continue
        if (t.contains("unmute") || t.contains("nyalakan suara") || t.contains("hidupkan suara") ||
            t.contains("bunyikan") || t.contains("buka suara")
        ) return VoiceCommand.Unmute
        if (Regex("\\bmute\\b").containsMatchIn(t) || t.contains("bisukan") || t.contains("matikan suara")) {
            return VoiceCommand.Mute
        }
        val hasMode = t.contains("mode") || t.contains("preset")
        if (hasMode) {
            if (t.contains("normal") || t.contains("asli") || t.contains("original")) {
                return VoiceCommand.Preset(PresetId.NORMAL)
            }
            if (t.contains("horeg")) return VoiceCommand.Preset(PresetId.HOREG)
            if (t.contains("koplo") || t.contains("dangdut")) return VoiceCommand.Preset(PresetId.KOPLO)
            if (t.contains("cinema") || t.contains("sinema") || t.contains("bioskop")) {
                return VoiceCommand.Preset(PresetId.CINEMA)
            }
            if (t.contains("studio") || t.contains("flat")) return VoiceCommand.Preset(PresetId.STUDIO)
        }
    }
    var q = alternatives[0].trim()
    val wantsPlay = Regex("^(tolong\\s+|coba\\s+)?(putar(kan)?|mainkan|play)\\b", RegexOption.IGNORE_CASE)
        .containsMatchIn(q)
    val prefix = Regex("^(tolong\\s+|coba\\s+)?(putar(kan)?|mainkan|cari(kan)?|play|search|lagu|video)\\s+", RegexOption.IGNORE_CASE)
    while (true) {
        val m = prefix.find(q) ?: break
        q = q.substring(m.range.last + 1).trim()
    }
    if (q.isEmpty()) q = alternatives[0].trim()
    return if (q.isEmpty()) null else VoiceCommand.Search(q, wantsPlay)
}

private val STOP_WORDS = setOf("lagu", "video", "dari", "yang", "feat", "ft", "official", "musik", "music")

private fun normalizeTitle(s: String): String =
    s.lowercase(Locale.ROOT)
        .replace(Regex("\\.[a-z0-9]{2,4}$"), "")
        .map { if (it.isLetterOrDigit()) it else ' ' }
        .joinToString("")
        .replace(Regex("\\s+"), " ")
        .trim()

/** Mencari judul terbaik dari daftar item berdasarkan kecocokan kata (minimal 2/3 kata kueri cocok). */
fun <T> bestTitleMatch(query: String, items: List<T>, title: (T) -> String): T? {
    val qTokens = normalizeTitle(query).split(' ').filter { it.isNotEmpty() && it !in STOP_WORDS }
    if (qTokens.isEmpty()) return null
    var best: T? = null
    var bestScore = 0.0
    var bestLen = Int.MAX_VALUE
    for (item in items) {
        val t = normalizeTitle(title(item))
        if (t.isEmpty()) continue
        val hit = qTokens.count { t.contains(it) }
        val score = hit.toDouble() / qTokens.size
        if (score >= 0.67 && (score > bestScore || (score == bestScore && t.length < bestLen))) {
            best = item
            bestScore = score
            bestLen = t.length
        }
    }
    return best
}

class VoiceSearchManager(
    private val context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onListening()
        fun onRms(level: Float)
        fun onPartial(text: String)
        fun onCommand(command: VoiceCommand, heard: String)
        fun onError(message: String)
        fun onFinished()
    }

    private var recognizer: SpeechRecognizer? = null
    var isListening = false
        private set

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {
            listener.onRms(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
        }

        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}

        override fun onError(error: Int) {
            isListening = false
            listener.onError(errorText(error))
            destroyRecognizer()
            listener.onFinished()
        }

        override fun onResults(results: Bundle?) {
            isListening = false
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
            val cmd = parseVoiceCommand(list)
            if (cmd == null) {
                listener.onError("Suara tidak terdengar jelas, coba lagi.")
            } else {
                listener.onCommand(cmd, list.firstOrNull() ?: "")
            }
            listener.onFinished()
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val t = list?.firstOrNull()
            if (!t.isNullOrEmpty()) listener.onPartial(t)
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun errorText(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
            "Tidak ada suara yang dikenali."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Izin mikrofon belum diberikan."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            "Pengenalan suara butuh koneksi internet."
        SpeechRecognizer.ERROR_AUDIO -> "Gagal mengakses mikrofon."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Pengenal suara sedang sibuk, coba lagi."
        else -> "Pengenalan suara gagal (kode $code)."
    }

    fun start() {
        if (isListening) {
            stop()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener.onError("Layanan pengenalan suara tidak tersedia. Pada TV pastikan aplikasi Google/Voice terpasang.")
            return
        }
        try {
            val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also {
                it.setRecognitionListener(recognitionListener)
                recognizer = it
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "id-ID")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            }
            isListening = true
            listener.onListening()
            r.startListening(intent)
        } catch (e: Exception) {
            isListening = false
            destroyRecognizer()
            listener.onError("Gagal memulai pengenalan suara.")
            listener.onFinished()
        }
    }

    fun stop() {
        if (!isListening) return
        isListening = false
        try {
            recognizer?.cancel()
        } catch (e: Exception) {
        }
        listener.onFinished()
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.destroy()
        } catch (e: Exception) {
        }
        recognizer = null
    }

    fun destroy() {
        isListening = false
        destroyRecognizer()
    }
}
