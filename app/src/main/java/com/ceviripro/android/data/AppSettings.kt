package com.ceviripro.android.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class GlossaryEntry(
    val source: String,
    val target: String
)

data class OcrLanguageOption(
    val code: String,
    val label: String,
    val ocrSpaceCode: String,
    val ocrSpaceEngine: String,
    val preferCloud: Boolean
)

class AppSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("ceviripro_prefs", Context.MODE_PRIVATE)

    var engine: String
        get() = prefs.getString("engine", "hybrid") ?: "hybrid"
        set(value) = prefs.edit().putString("engine", value).apply()

    var displayMode: String
        get() = prefs.getString("display_mode", "replace") ?: "replace"
        set(value) = prefs.edit().putString("display_mode", value).apply()

    var smartTurkishRefine: Boolean
        get() = prefs.getBoolean("smart_refine", true)
        set(value) = prefs.edit().putBoolean("smart_refine", value).apply()

    var ocrLanguage: String
        get() = prefs.getString("ocr_lang", "auto") ?: "auto"
        set(value) = prefs.edit().putString("ocr_lang", value).apply()

    var ocrMode: String
        get() = prefs.getString("ocr_mode", "auto") ?: "auto"
        set(value) = prefs.edit().putString("ocr_mode", value).apply()

    var geminiKey: String
        get() = prefs.getString("key_gemini", "") ?: ""
        set(value) = prefs.edit().putString("key_gemini", value.trim()).apply()

    var groqKey: String
        get() = prefs.getString("key_groq", "") ?: ""
        set(value) = prefs.edit().putString("key_groq", value.trim()).apply()

    var deeplKey: String
        get() = prefs.getString("key_deepl", "") ?: ""
        set(value) = prefs.edit().putString("key_deepl", value.trim()).apply()

    var openrouterKey: String
        get() = prefs.getString("key_openrouter", "") ?: ""
        set(value) = prefs.edit().putString("key_openrouter", value.trim()).apply()

    var ocrSpaceKey: String
        get() = prefs.getString("key_ocrspace", "") ?: ""
        set(value) = prefs.edit().putString("key_ocrspace", value.trim()).apply()

    fun getGlossary(): List<GlossaryEntry> {
        val raw = prefs.getString("glossary_json", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val src = obj.optString("source").trim()
                    val dst = obj.optString("target").trim()
                    if (src.isNotEmpty()) add(GlossaryEntry(src, dst.ifEmpty { src }))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveGlossary(list: List<GlossaryEntry>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(JSONObject().apply {
                put("source", item.source)
                put("target", item.target)
            })
        }
        prefs.edit().putString("glossary_json", arr.toString()).apply()
    }

    companion object {
        val ENGINE_OPTIONS = listOf(
            "hybrid" to "Akıllı Hibrit Nöral (Ücretsiz · Önerilen)",
            "google" to "Google Nöral HTML (Ücretsiz · 130+ Dil)",
            "yandex" to "Yandex Nöral (Ücretsiz · Yedek)",
            "gemini" to "Google Gemini AI (Ücretsiz Anahtar · Ultra)",
            "groq" to "Groq Llama 3.3 70B (Ücretsiz Anahtar · Çok Hızlı)",
            "deepl" to "DeepL Free API (Ücretsiz Anahtar · 500K/ay)",
            "openrouter" to "OpenRouter Ücretsiz AI (Ücretsiz Anahtar)"
        )

        val OCR_LANGUAGES = listOf(
            OcrLanguageOption("auto", "Otomatik (İngilizce / Latince · Cihaz İçi Sınırsız)", "auto", "2", false),
            OcrLanguageOption("ja", "Japonca (Manga / Metin)", "jpn", "1", true),
            OcrLanguageOption("ko", "Korece", "kor", "1", true),
            OcrLanguageOption("zh-CN", "Çince (Basitleştirilmiş)", "chs", "1", true),
            OcrLanguageOption("ru", "Rusça / Kiril", "rus", "1", true),
            OcrLanguageOption("ar", "Arapça", "ara", "1", true),
            OcrLanguageOption("de", "Almanca", "ger", "2", false),
            OcrLanguageOption("fr", "Fransızca", "fre", "2", false),
            OcrLanguageOption("es", "İspanyolca", "spa", "2", false),
            OcrLanguageOption("it", "İtalyanca", "ita", "2", false),
            OcrLanguageOption("el", "Yunanca", "gre", "1", true)
        )

        private val LANG_NAMES_TR = mapOf(
            "auto" to "Otomatik",
            "en" to "İngilizce",
            "tr" to "Türkçe",
            "de" to "Almanca",
            "fr" to "Fransızca",
            "es" to "İspanyolca",
            "it" to "İtalyanca",
            "pt" to "Portekizce",
            "ru" to "Rusça",
            "ja" to "Japonca",
            "ko" to "Korece",
            "zh" to "Çince",
            "zh-CN" to "Çince",
            "zh-TW" to "Çince (Geleneksel)",
            "ar" to "Arapça",
            "fa" to "Farsça",
            "nl" to "Felemenkçe",
            "pl" to "Lehçe",
            "uk" to "Ukraynaca",
            "el" to "Yunanca",
            "sv" to "İsveççe",
            "no" to "Norveççe",
            "da" to "Danca",
            "fi" to "Fince",
            "cs" to "Çekçe",
            "ro" to "Rumence",
            "hu" to "Macarca",
            "bg" to "Bulgarca",
            "sr" to "Sırpça",
            "hr" to "Hırvatça",
            "hi" to "Hintçe",
            "id" to "Endonezce",
            "vi" to "Vietnamca",
            "th" to "Tayca",
            "he" to "İbranice",
            "iw" to "İbranice",
            "az" to "Azerbaycanca",
            "kk" to "Kazakça",
            "uz" to "Özbekçe"
        )

        fun getLanguageNameTr(code: String?): String {
            if (code.isNullOrBlank()) return "Otomatik"
            val trimmed = code.trim()
            LANG_NAMES_TR[trimmed]?.let { return it }
            val base = trimmed.substringBefore('-').lowercase()
            return LANG_NAMES_TR[base] ?: trimmed.uppercase()
        }
    }
}
