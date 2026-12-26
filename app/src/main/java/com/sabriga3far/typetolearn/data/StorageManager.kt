package com.sabriga3far.typetolearn.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class WordEntry(
    val original: String,
    val translated: String,
    val sl: String,
    val tl: String,
    val count: Int,
    val lastUsed: Long
)

class StorageManager(context: Context) {

    private val prefs = context.getSharedPreferences("type_to_learn_prefs", Context.MODE_PRIVATE)

    var isTranslationEnabled: Boolean
        get() = prefs.getBoolean("translation_enabled", true)
        set(value) = prefs.edit().putBoolean("translation_enabled", value).apply()

    var isHapticEnabled: Boolean
        get() = prefs.getBoolean("haptic_enabled", true)
        set(value) = prefs.edit().putBoolean("haptic_enabled", value).apply()

    var sourceLang: String
        get() = prefs.getString("source_lang", "ar") ?: "ar"
        set(value) = prefs.edit().putString("source_lang", value).apply()

    var targetLang: String
        get() = prefs.getString("target_lang", "en") ?: "en"
        set(value) = prefs.edit().putString("target_lang", value).apply()

    fun getCacheKey(word: String, sl: String, tl: String): String = "$sl:$tl:$word"

    fun getTranslationCache(): MutableMap<String, String> {
        val raw = prefs.getString("translation_cache_json", "{}") ?: "{}"
        val map = mutableMapOf<String, String>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optString(k, "")
            }
        } catch (_: Exception) {}
        return map
    }

    fun getCachedTranslation(word: String, sl: String, tl: String): String? {
        if (sl == "ar" && tl == "en") {
            InstantDictionary.arToEn[word]?.let { return it }
        }
        val cache = getTranslationCache()
        return cache[getCacheKey(word, sl, tl)]
    }

    fun getWordHistory(): MutableMap<String, WordEntry> {
        val raw = prefs.getString("word_history_json", "{}") ?: "{}"
        val map = mutableMapOf<String, WordEntry>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val item = obj.optJSONObject(k) ?: continue
                map[k] = WordEntry(
                    original = item.optString("original", ""),
                    translated = item.optString("translated", ""),
                    sl = item.optString("sl", "ar"),
                    tl = item.optString("tl", "en"),
                    count = item.optInt("count", 1),
                    lastUsed = item.optLong("lastUsed", System.currentTimeMillis())
                )
            }
        } catch (_: Exception) {}
        return map
    }

    fun recordTranslation(original: String, sl: String, tl: String, translated: String) {
        val key = getCacheKey(original, sl, tl)

        // Update offline cache
        val cacheObj = try {
            JSONObject(prefs.getString("translation_cache_json", "{}") ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        cacheObj.put(key, translated)

        // Update reverse lookup map (exact translated lowercase -> original word)
        val reverseObj = try {
            JSONObject(prefs.getString("reverse_revert_json", "{}") ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        reverseObj.put(translated.trim().lowercase(), original)

        // Update history with usage count
        val histObj = try {
            JSONObject(prefs.getString("word_history_json", "{}") ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        val existing = histObj.optJSONObject(key)
        val newCount = (existing?.optInt("count", 0) ?: 0) + 1
        val entryObj = JSONObject().apply {
            put("original", original)
            put("translated", translated)
            put("sl", sl)
            put("tl", tl)
            put("count", newCount)
            put("lastUsed", System.currentTimeMillis())
        }
        histObj.put(key, entryObj)

        prefs.edit()
            .putString("translation_cache_json", cacheObj.toString())
            .putString("reverse_revert_json", reverseObj.toString())
            .putString("word_history_json", histObj.toString())
            .apply()
    }

    fun getReverseLookupMap(): Map<String, String> {
        val map = mutableMapOf<String, String>()
        // Preload instant dictionary reverse entries
        InstantDictionary.arToEn.forEach { (ar, en) ->
            map[en.trim().lowercase()] = ar
        }
        // Overlay user's actual typed translations (highest priority)
        try {
            val obj = JSONObject(prefs.getString("reverse_revert_json", "{}") ?: "{}")
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "")
                if (v.isNotEmpty()) map[k] = v
            }
        } catch (_: Exception) {}
        return map
    }

    fun getIgnoreList(): MutableList<String> {
        val raw = prefs.getString("ignore_list_json", "[]") ?: "[]"
        val list = mutableListOf<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val w = arr.optString(i, "").trim()
                if (w.isNotEmpty()) list.add(w)
            }
        } catch (_: Exception) {}
        return list
    }

    fun saveIgnoreList(list: List<String>) {
        val arr = JSONArray()
        list.distinctBy { it.lowercase() }.forEach { arr.put(it) }
        prefs.edit().putString("ignore_list_json", arr.toString()).apply()
    }

    fun isIgnored(word: String): Boolean {
        val lower = word.trim().lowercase()
        return getIgnoreList().any { it.lowercase() == lower }
    }

    // 100% compatible with Chrome Extension type-to-learn-backup.json
    fun exportBackupJson(): String {
        val root = JSONObject()
        root.put("version", "1.0-android")
        root.put("developer", "Eng / sabri Ga3far")
        root.put("exportedAt", System.currentTimeMillis())
        root.put("ignoreList", JSONArray(getIgnoreList()))
        root.put("translationCache", JSONObject(prefs.getString("translation_cache_json", "{}") ?: "{}"))
        root.put("wordHistory", JSONObject(prefs.getString("word_history_json", "{}") ?: "{}"))
        return root.toString(2)
    }

    fun importBackupJson(jsonString: String): Boolean {
        return try {
            val data = JSONObject(jsonString)

            // Merge Ignore List
            val currentIgnore = getIgnoreList()
            val importedIgnore = data.optJSONArray("ignoreList")
            if (importedIgnore != null) {
                for (i in 0 until importedIgnore.length()) {
                    val w = importedIgnore.optString(i, "").trim()
                    if (w.isNotEmpty() && currentIgnore.none { it.equals(w, ignoreCase = true) }) {
                        currentIgnore.add(w)
                    }
                }
                saveIgnoreList(currentIgnore)
            }

            // Merge Cache & Reverse Map
            val cacheObj = JSONObject(prefs.getString("translation_cache_json", "{}") ?: "{}")
            val reverseObj = JSONObject(prefs.getString("reverse_revert_json", "{}") ?: "{}")
            val importedCache = data.optJSONObject("translationCache")
            if (importedCache != null) {
                val keys = importedCache.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = importedCache.optString(k, "")
                    if (v.isNotEmpty()) {
                        cacheObj.put(k, v)
                        val parts = k.split(":", limit = 3)
                        if (parts.size == 3) {
                            reverseObj.put(v.trim().lowercase(), parts[2])
                        }
                    }
                }
            }

            // Merge Word History
            val histObj = JSONObject(prefs.getString("word_history_json", "{}") ?: "{}")
            val importedHist = data.optJSONObject("wordHistory")
            if (importedHist != null) {
                val keys = importedHist.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val item = importedHist.optJSONObject(k)
                    if (item != null) {
                        histObj.put(k, item)
                        val orig = item.optString("original", "")
                        val trans = item.optString("translated", "")
                        if (orig.isNotEmpty() && trans.isNotEmpty()) {
                            reverseObj.put(trans.trim().lowercase(), orig)
                        }
                    }
                }
            }

            prefs.edit()
                .putString("translation_cache_json", cacheObj.toString())
                .putString("reverse_revert_json", reverseObj.toString())
                .putString("word_history_json", histObj.toString())
                .apply()
            true
        } catch (_: Exception) {
            false
        }
    }
}
