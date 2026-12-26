package com.sabriga3far.typetolearn.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object TranslationEngine {

    suspend fun translate(text: String, sl: String, tl: String): String = withContext(Dispatchers.IO) {
        val clean = text.trim()
        if (clean.isEmpty() || sl == tl) return@withContext clean

        // Primary: Google Translate public endpoint (no API key needed)
        val googleResult = tryGoogleTranslate(clean, sl, tl)
        if (!googleResult.isNullOrBlank()) return@withContext googleResult

        // Fallback: MyMemory API
        val fallbackResult = tryMyMemoryTranslate(clean, sl, tl)
        if (!fallbackResult.isNullOrBlank()) return@withContext fallbackResult

        clean
    }

    private fun tryGoogleTranslate(text: String, sl: String, tl: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val urlStr = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=$sl&tl=$tl&dt=t&q=$encoded"
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4500
                readTimeout = 4500
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode != 200) return null
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val root = JSONArray(body)
            val chunks = root.optJSONArray(0) ?: return null
            val sb = StringBuilder()
            for (i in 0 until chunks.length()) {
                val part = chunks.optJSONArray(i)?.optString(0, "") ?: ""
                sb.append(part)
            }
            sb.toString().trim().ifEmpty { null }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun tryMyMemoryTranslate(text: String, sl: String, tl: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val pair = URLEncoder.encode("$sl|$tl", "UTF-8")
            val urlStr = "https://api.mymemory.translated.net/get?q=$encoded&langpair=$pair"
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4500
                readTimeout = 4500
            }
            if (conn.responseCode != 200) return null
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val root = JSONObject(body)
            val translated = root.optJSONObject("responseData")?.optString("translatedText", "")?.trim() ?: ""
            if (translated.isNotEmpty() && !translated.uppercase().contains("MYMEMORY WARNING")) {
                translated
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
