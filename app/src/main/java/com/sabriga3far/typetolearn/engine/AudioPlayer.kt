package com.sabriga3far.typetolearn.engine

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

class AudioPlayer(private val context: Context) {

    private var mediaPlayer: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
        }
    }

    fun speak(text: String, langCode: String, scope: CoroutineScope) {
        val clean = text.trim()
        if (clean.isEmpty()) return

        scope.launch(Dispatchers.IO) {
            val playedOnline = tryPlayGoogleTts(clean.take(180), langCode)
            if (!playedOnline) {
                speakOfflineFallback(clean, langCode)
            }
        }
    }

    private fun tryPlayGoogleTts(text: String, langCode: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val urlStr = "https://translate.googleapis.com/translate_tts?ie=UTF-8&client=tw-ob&tl=$langCode&q=$encoded"
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = 4000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode != 200) return false
            val bytes = conn.inputStream.readBytes()
            if (bytes.size < 128) return false

            val tempFile = File(context.cacheDir, "tts_clip.mp3")
            tempFile.writeBytes(bytes)

            stopMediaPlayer()
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(tempFile.absolutePath)
                setOnCompletionListener { it.release() }
                prepare()
                start()
            }
            mediaPlayer = mp
            true
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun speakOfflineFallback(text: String, langCode: String) {
        if (!ttsReady) return
        try {
            val locale = when (langCode) {
                "ar" -> Locale("ar", "SA")
                "en" -> Locale.US
                "fr" -> Locale.FRANCE
                "de" -> Locale.GERMANY
                "es" -> Locale("es", "ES")
                "tr" -> Locale("tr", "TR")
                "it" -> Locale.ITALY
                "ru" -> Locale("ru", "RU")
                else -> Locale.US
            }
            tts?.language = locale
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ttl_utterance")
        } catch (_: Exception) {}
    }

    private fun stopMediaPlayer() {
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
    }

    fun release() {
        stopMediaPlayer()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {}
    }
}
