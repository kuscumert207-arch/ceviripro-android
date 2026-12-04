package com.ceviripro.android.engine

import android.util.LruCache
import com.ceviripro.android.data.AppSettings
import com.ceviripro.android.data.TurkishRefiner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class BatchItem(
    val text: String,
    val isHtml: Boolean = false
)

data class TranslationResult(
    val translated: String,
    val detectedLang: String,
    val detectedLangName: String,
    val engineUsed: String,
    val skipped: Boolean = false
)

data class DictGroup(
    val pos: String,
    val terms: List<String>
)

data class DetailedTranslation(
    val original: String,
    val translated: String,
    val detectedLang: String,
    val detectedLangName: String,
    val engineUsed: String,
    val transliteration: String = "",
    val alternatives: List<String> = emptyList(),
    val dictionary: List<DictGroup> = emptyList()
)

object TranslationEngine {

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val cache = LruCache<String, TranslationResult>(4000)
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val SYMBOLS_ONLY = Regex("^[\\d\\s.,:;+\\-*/=<>()\\[\\]{}|\\\\/@#\$%^&*~`\"'!?•·—–…%€£₺¥₹]+$")

    fun clearCache() {
        cache.evictAll()
    }

    private fun stripTags(html: String): String =
        html.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()

    private fun isAiConfigured(engine: String, settings: AppSettings): Boolean = when (engine) {
        "gemini" -> settings.geminiKey.isNotBlank()
        "groq" -> settings.groqKey.isNotBlank()
        "openrouter" -> settings.openrouterKey.isNotBlank()
        else -> false
    }

    suspend fun translateBatch(
        items: List<BatchItem>,
        settings: AppSettings,
        forceEngine: String? = null,
        targetLang: String = "tr"
    ): List<TranslationResult> = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext emptyList()

        val requestedEngine = forceEngine ?: settings.engine
        val smartRefine = settings.smartTurkishRefine && targetLang == "tr"
        val glossary = settings.getGlossary()
        val isAi = isAiConfigured(requestedEngine, settings)

        val results = arrayOfNulls<TranslationResult>(items.size)

        data class WorkEntry(
            val index: Int,
            val raw: String,
            val isHtml: Boolean,
            val cacheKey: String,
            val preparedText: String,
            val placeholders: List<String>
        )

        val pending = mutableListOf<WorkEntry>()

        for (i in items.indices) {
            val raw = items[i].text
            val isHtml = items[i].isHtml
            val plain = if (isHtml) stripTags(raw) else raw.trim()

            if (plain.isEmpty() || SYMBOLS_ONLY.matches(plain)) {
                results[i] = TranslationResult(raw, targetLang, AppSettings.getLanguageNameTr(targetLang), "skip", true)
                continue
            }

            if (targetLang == "tr" && TurkishRefiner.isLikelyTurkish(plain)) {
                results[i] = TranslationResult(raw, "tr", "Türkçe", "skip-tr", true)
                continue
            }

            val cacheKey = "$requestedEngine|$targetLang|${if (isHtml) "h" else "t"}|$raw"
            val cached = cache.get(cacheKey)
            if (cached != null) {
                results[i] = cached
                continue
            }

            val prepared = TurkishRefiner.prepareForTranslation(
                text = raw,
                isHtml = isHtml,
                glossary = glossary,
                smartRefine = smartRefine && !isAi
            )
            pending.add(WorkEntry(i, raw, isHtml, cacheKey, prepared.text, prepared.placeholders))
        }

        if (pending.isEmpty()) {
            return@withContext results.map { it!! }
        }

        suspend fun processGroup(group: List<WorkEntry>, isHtml: Boolean) {
            if (group.isEmpty()) return

            data class ExpandedPart(
                val entry: WorkEntry,
                val partIndex: Int,
                val totalParts: Int,
                val text: String
            )

            val sep = if (isHtml) "<br><br>" else "\n\n"
            val expanded = mutableListOf<ExpandedPart>()
            for (e in group) {
                if (e.preparedText.length <= 3600) {
                    expanded.add(ExpandedPart(e, 0, 1, e.preparedText))
                } else {
                    val segs = splitLongText(e.preparedText, sep, 3200)
                    segs.forEachIndexed { idx, seg ->
                        expanded.add(ExpandedPart(e, idx, segs.size, seg))
                    }
                }
            }

            // Parçaları makul paketlere böl ve paralel çalıştır
            val chunks = mutableListOf<List<ExpandedPart>>()
            var cur = mutableListOf<ExpandedPart>()
            var chars = 0
            for (item in expanded) {
                if (cur.isNotEmpty() && (cur.size >= 18 || chars + item.text.length > 3800)) {
                    chunks.add(cur)
                    cur = mutableListOf()
                    chars = 0
                }
                cur.add(item)
                chars += item.text.length
            }
            if (cur.isNotEmpty()) chunks.add(cur)

            val chunkResults = coroutineScope {
                chunks.map { chunk ->
                    async {
                        executeWithFailover(
                            texts = chunk.map { it.text },
                            isHtml = isHtml,
                            targetLang = targetLang,
                            requestedEngine = requestedEngine,
                            settings = settings
                        )
                    }
                }.awaitAll()
            }

            data class Bucket(
                val parts: Array<String?>,
                var detectedLang: String,
                val engineUsed: String
            )

            val buckets = LinkedHashMap<WorkEntry, Bucket>()
            for (cIdx in chunks.indices) {
                val chunk = chunks[cIdx]
                val out = chunkResults[cIdx]
                for (j in chunk.indices) {
                    val item = chunk[j]
                    val res = out[j]
                    val bucket = buckets.getOrPut(item.entry) {
                        Bucket(arrayOfNulls(item.totalParts), res.detectedLang, res.engineUsed)
                    }
                    bucket.parts[item.partIndex] = res.translated
                    if (bucket.detectedLang == "auto" && res.detectedLang != "auto") {
                        bucket.detectedLang = res.detectedLang
                    }
                }
            }

            for ((entry, bucket) in buckets) {
                val merged = bucket.parts.mapNotNull { it }.joinToString(sep)
                val refined = TurkishRefiner.refineTurkishOutput(merged, entry.placeholders, entry.isHtml, smartRefine)
                val detected = bucket.detectedLang.ifBlank { "auto" }
                val finalRes = TranslationResult(
                    translated = refined.ifBlank { entry.raw },
                    detectedLang = detected,
                    detectedLangName = AppSettings.getLanguageNameTr(detected),
                    engineUsed = bucket.engineUsed
                )
                cache.put(entry.cacheKey, finalRes)
                results[entry.index] = finalRes
            }
        }

        coroutineScope {
            val h = async { processGroup(pending.filter { it.isHtml }, true) }
            val t = async { processGroup(pending.filter { !it.isHtml }, false) }
            h.await()
            t.await()
        }

        results.mapIndexed { idx, r ->
            r ?: TranslationResult(items[idx].text, "auto", "Otomatik", "fallback")
        }
    }

    suspend fun translateDetailed(
        text: String,
        settings: AppSettings,
        forceEngine: String? = null,
        targetLang: String = "tr"
    ): DetailedTranslation = withContext(Dispatchers.IO) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            return@withContext DetailedTranslation("", "", "auto", "Otomatik", "skip")
        }

        coroutineScope {
            val mainDeferred = async {
                translateBatch(listOf(BatchItem(clean, false)), settings, forceEngine, targetLang).first()
            }
            val metaDeferred = async {
                runCatching { fetchGoogleDictMeta(clean, targetLang) }.getOrNull()
            }

            val main = mainDeferred.await()
            val meta = metaDeferred.await()
            val detected = if (main.detectedLang != "auto") main.detectedLang else (meta?.detectedLang ?: "auto")

            DetailedTranslation(
                original = clean,
                translated = main.translated,
                detectedLang = detected,
                detectedLangName = AppSettings.getLanguageNameTr(detected),
                engineUsed = main.engineUsed,
                transliteration = meta?.transliteration ?: "",
                alternatives = meta?.alternatives ?: emptyList(),
                dictionary = meta?.dictionary ?: emptyList()
            )
        }
    }

    private data class RawRes(val translated: String, val detectedLang: String, val engineUsed: String)

    private fun executeWithFailover(
        texts: List<String>,
        isHtml: Boolean,
        targetLang: String,
        requestedEngine: String,
        settings: AppSettings
    ): List<RawRes> {
        val chain = mutableListOf<String>()
        fun add(e: String) { if (e !in chain) chain.add(e) }

        when (requestedEngine) {
            "gemini" -> if (settings.geminiKey.isNotBlank()) add("gemini")
            "groq" -> if (settings.groqKey.isNotBlank()) add("groq")
            "openrouter" -> if (settings.openrouterKey.isNotBlank()) add("openrouter")
            "deepl" -> if (settings.deeplKey.isNotBlank()) add("deepl")
            "yandex" -> add("yandex")
        }
        add("google")
        add("google-single")
        add("yandex")

        var lastErr: Exception? = null
        for (engine in chain) {
            try {
                return when (engine) {
                    "gemini" -> translateWithGemini(texts, isHtml, targetLang, settings.geminiKey)
                    "groq" -> translateWithOpenAiCompat(
                        texts, isHtml, targetLang,
                        "https://api.groq.com/openai/v1/chat/completions",
                        settings.groqKey, "llama-3.3-70b-versatile", "groq"
                    )
                    "openrouter" -> translateWithOpenAiCompat(
                        texts, isHtml, targetLang,
                        "https://openrouter.ai/api/v1/chat/completions",
                        settings.openrouterKey, "meta-llama/llama-3.3-70b-instruct:free", "openrouter"
                    )
                    "deepl" -> translateWithDeepL(texts, isHtml, targetLang, settings.deeplKey)
                    "google" -> translateWithGoogleBatch(texts, isHtml, targetLang)
                    "google-single" -> translateWithGoogleSingle(texts, targetLang)
                    "yandex" -> translateWithYandex(texts, isHtml, targetLang)
                    else -> translateWithGoogleBatch(texts, isHtml, targetLang)
                }
            } catch (e: Exception) {
                lastErr = e
            }
        }
        throw lastErr ?: RuntimeException("Çeviri motorlarına ulaşılamadı. İnternet bağlantınızı kontrol edin.")
    }

    private fun translateWithGoogleBatch(texts: List<String>, isHtml: Boolean, targetLang: String): List<RawRes> {
        val url = buildString {
            append("https://translate.googleapis.com/translate_a/t?client=gtx&sl=auto&tl=")
            append(URLEncoder.encode(targetLang, "UTF-8"))
            if (isHtml) append("&format=html")
        }
        val form = FormBody.Builder()
        for (t in texts) form.add("q", t)

        val req = Request.Builder().url(url).post(form.build()).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Google Batch HTTP ${resp.code}")
            val bodyStr = resp.body?.string() ?: error("Boş yanıt")
            val arr = JSONArray(bodyStr)

            if (texts.size == 1 && arr.length() >= 1 && arr.get(0) is String) {
                val lang = if (arr.length() == 2 && arr.optString(1).length <= 8) arr.optString(1) else "auto"
                return listOf(RawRes(arr.getString(0), lang, "google"))
            }

            return texts.mapIndexed { idx, orig ->
                val item = arr.opt(idx)
                when (item) {
                    is JSONArray -> RawRes(item.optString(0, orig), item.optString(1, "auto"), "google")
                    is String -> RawRes(item, "auto", "google")
                    else -> RawRes(orig, "auto", "google")
                }
            }
        }
    }

    private fun translateWithGoogleSingle(texts: List<String>, targetLang: String): List<RawRes> {
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=${URLEncoder.encode(targetLang, "UTF-8")}&dt=t&dj=1"
        return texts.map { t ->
            val req = Request.Builder().url(url).post(FormBody.Builder().add("q", t).build()).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Google Single HTTP ${resp.code}")
                val obj = JSONObject(resp.body?.string() ?: "{}")
                val sents = obj.optJSONArray("sentences")
                val sb = StringBuilder()
                if (sents != null) {
                    for (i in 0 until sents.length()) {
                        sb.append(sents.optJSONObject(i)?.optString("trans") ?: "")
                    }
                }
                RawRes(sb.toString().ifBlank { t }, obj.optString("src", "auto"), "google-single")
            }
        }
    }

    private fun translateWithYandex(texts: List<String>, isHtml: Boolean, targetLang: String): List<RawRes> {
        val url = "https://translate.yandex.net/api/v1/tr.json/translate?srv=browser_video_translation&lang=${URLEncoder.encode(targetLang, "UTF-8")}"
        return texts.map { t ->
            val input = if (isHtml) stripTags(t) else t
            val req = Request.Builder().url(url).post(FormBody.Builder().add("text", input).build()).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Yandex HTTP ${resp.code}")
                val obj = JSONObject(resp.body?.string() ?: "{}")
                val arr = obj.optJSONArray("text") ?: error("Yandex geçersiz yanıt")
                val joined = (0 until arr.length()).joinToString(" ") { arr.optString(it) }
                val langRaw = obj.optString("lang", "auto")
                val detected = if (langRaw.contains("-")) langRaw.substringBefore("-") else "auto"
                RawRes(joined.ifBlank { input }, detected, "yandex")
            }
        }
    }

    private fun translateWithDeepL(texts: List<String>, isHtml: Boolean, targetLang: String, apiKey: String): List<RawRes> {
        val endpoint = if (apiKey.endsWith(":fx")) "https://api-free.deepl.com/v2/translate" else "https://api.deepl.com/v2/translate"
        val payload = JSONObject().apply {
            put("text", JSONArray(texts))
            put("target_lang", targetLang.uppercase())
            if (isHtml) put("tag_handling", "html")
        }
        val req = Request.Builder()
            .url(endpoint)
            .header("Authorization", "DeepL-Auth-Key $apiKey")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("DeepL HTTP ${resp.code}")
            val arr = JSONObject(resp.body?.string() ?: "{}").optJSONArray("translations") ?: error("DeepL boş")
            return texts.mapIndexed { i, orig ->
                val obj = arr.optJSONObject(i)
                RawRes(
                    obj?.optString("text", orig) ?: orig,
                    obj?.optString("detected_source_language", "auto")?.lowercase() ?: "auto",
                    "deepl"
                )
            }
        }
    }

    private fun buildAiPrompt(targetLang: String, isHtml: Boolean): String {
        val langName = AppSettings.getLanguageNameTr(targetLang)
        return listOf(
            "Sen profesyonel bir çevirmensin. Verilen metin dizisini doğal ve birebir anlamda $langName diline çevir.",
            "1. Anlamı eksiksiz aktar; deyim, argo ve teknik terimleri doğal Türkçeyle karşıla.",
            if (isHtml) "2. <span id=\"ct0\">...</span>, <br> ve notranslate etiketlerini aynen koru." else "2. [[CPPH0X]] belirteçlerine dokunma.",
            "3. SADECE şu JSON nesnesini döndür: {\"items\":[{\"t\":\"çeviri\",\"l\":\"dil_kodu\"}]}. Dizi uzunluğu girdiyle aynı olmalı."
        ).joinToString("\n")
    }

    private fun parseAiJson(raw: String, expected: Int, fallback: List<String>, label: String): List<RawRes> {
        var cleaned = raw.trim()
        val fence = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE).find(cleaned)
        if (fence != null) cleaned = fence.groupValues[1].trim()
        val arr = JSONObject(cleaned).getJSONArray("items")
        if (arr.length() != expected) error("AI çıktı sayısı eşleşmedi")
        return (0 until expected).map { i ->
            val el = arr.get(i)
            if (el is JSONObject) RawRes(el.optString("t", fallback[i]), el.optString("l", "auto"), label)
            else RawRes(el.toString(), "auto", label)
        }
    }

    private fun translateWithGemini(texts: List<String>, isHtml: Boolean, targetLang: String, apiKey: String): List<RawRes> {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${URLEncoder.encode(apiKey, "UTF-8")}"
        val payload = JSONObject().apply {
            put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", buildAiPrompt(targetLang, isHtml)))))
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", JSONObject().put("items", JSONArray(texts)).toString())))
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.15)
                put("responseMimeType", "application/json")
            })
        }
        val req = Request.Builder().url(url).post(payload.toString().toRequestBody(JSON_MEDIA)).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Gemini HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string() ?: "{}")
            val text = root.getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
                .getJSONArray("parts").getJSONObject(0).getString("text")
            return parseAiJson(text, texts.size, texts, "gemini")
        }
    }

    private fun translateWithOpenAiCompat(
        texts: List<String>,
        isHtml: Boolean,
        targetLang: String,
        url: String,
        apiKey: String,
        model: String,
        label: String
    ): List<RawRes> {
        val payload = JSONObject().apply {
            put("model", model)
            put("temperature", 0.15)
            put("response_format", JSONObject().put("type", "json_object"))
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", buildAiPrompt(targetLang, isHtml)))
                put(JSONObject().put("role", "user").put("content", JSONObject().put("items", JSONArray(texts)).toString()))
            })
        }
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("$label HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string() ?: "{}")
            val content = root.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
            return parseAiJson(content, texts.size, texts, label)
        }
    }

    private fun fetchGoogleDictMeta(text: String, targetLang: String): DetailedTranslation? {
        if (text.length > 1000) return null
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=${URLEncoder.encode(targetLang, "UTF-8")}&dt=t&dt=bd&dt=rm&dt=at&dj=1"
        val req = Request.Builder().url(url).post(FormBody.Builder().add("q", text).build()).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val data = JSONObject(resp.body?.string() ?: "{}")
            val sents = data.optJSONArray("sentences")
            val translit = StringBuilder()
            val trans = StringBuilder()
            if (sents != null) {
                for (i in 0 until sents.length()) {
                    val s = sents.optJSONObject(i) ?: continue
                    trans.append(s.optString("trans", ""))
                    val rm = s.optString("src_translit", "")
                    if (rm.isNotBlank()) {
                        if (translit.isNotEmpty()) translit.append(" ")
                        translit.append(rm)
                    }
                }
            }
            val dictList = mutableListOf<DictGroup>()
            val dictArr = data.optJSONArray("dict")
            if (dictArr != null) {
                for (i in 0 until minOf(4, dictArr.length())) {
                    val g = dictArr.optJSONObject(i) ?: continue
                    val pos = mapPosTr(g.optString("pos", ""))
                    val termsArr = g.optJSONArray("terms") ?: continue
                    val terms = (0 until minOf(6, termsArr.length())).map { termsArr.optString(it) }.filter { it.isNotBlank() }
                    if (terms.isNotEmpty()) dictList.add(DictGroup(pos, terms))
                }
            }
            val alts = mutableListOf<String>()
            val altArr = data.optJSONArray("alternative_translations")?.optJSONObject(0)?.optJSONArray("alternative")
            if (altArr != null) {
                for (i in 0 until altArr.length()) {
                    val w = altArr.optJSONObject(i)?.optString("word_postproc", "") ?: ""
                    if (w.isNotBlank() && !w.equals(trans.toString(), ignoreCase = true) && w !in alts) {
                        alts.add(w)
                    }
                    if (alts.size >= 4) break
                }
            }
            val src = data.optString("src", "auto")
            return DetailedTranslation(
                original = text,
                translated = trans.toString(),
                detectedLang = src,
                detectedLangName = AppSettings.getLanguageNameTr(src),
                engineUsed = "google",
                transliteration = translit.toString(),
                alternatives = alts,
                dictionary = dictList
            )
        }
    }

    private fun mapPosTr(pos: String): String = when (pos.lowercase()) {
        "noun" -> "İsim"
        "verb" -> "Fiil"
        "adjective" -> "Sıfat"
        "adverb" -> "Zarf"
        "pronoun" -> "Zamir"
        "preposition" -> "Edat"
        "conjunction" -> "Bağlaç"
        "interjection", "exclamation" -> "Ünlem"
        else -> pos
    }

    private fun splitLongText(text: String, sep: String, maxLen: Int): List<String> {
        val rawParts = text.split(sep)
        val out = mutableListOf<String>()
        var buf = ""
        for (part in rawParts) {
            if (part.length > maxLen) {
                if (buf.isNotEmpty()) { out.add(buf); buf = "" }
                val sentences = part.split(Regex("(?<=[.!?])\\s+"))
                var sBuf = ""
                for (s in sentences) {
                    if (sBuf.isNotEmpty() && sBuf.length + s.length + 1 > maxLen) {
                        out.add(sBuf); sBuf = s
                    } else {
                        sBuf = if (sBuf.isEmpty()) s else "$sBuf $s"
                    }
                }
                if (sBuf.isNotEmpty()) out.add(sBuf)
                continue
            }
            if (buf.isNotEmpty() && buf.length + sep.length + part.length > maxLen) {
                out.add(buf); buf = part
            } else {
                buf = if (buf.isEmpty()) part else "$buf$sep$part"
            }
        }
        if (buf.isNotEmpty()) out.add(buf)
        return out.ifEmpty { listOf(text) }
    }
}
