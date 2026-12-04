package com.ceviripro.android.engine

import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Base64
import com.ceviripro.android.data.AppSettings
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class OcrTranslatedBlock(
    val original: String,
    val translated: String,
    val detectedLang: String,
    val boxNorm: RectF // 0f..1f normalize koordinatlar
)

data class OcrTranslationResult(
    val blocks: List<OcrTranslatedBlock>,
    val fullOriginal: String,
    val fullTranslated: String,
    val detectedLang: String,
    val detectedLangName: String,
    val ocrEngineUsed: String
)

object OcrEngine {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private data class RawLine(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float)

    suspend fun recognizeAndTranslate(
        bitmap: Bitmap,
        settings: AppSettings,
        ocrLangOverride: String? = null
    ): OcrTranslationResult = withContext(Dispatchers.IO) {
        val langCode = ocrLangOverride ?: settings.ocrLanguage
        val langOpt = AppSettings.OCR_LANGUAGES.firstOrNull { it.code == langCode }
            ?: AppSettings.OCR_LANGUAGES.first()
        val ocrMode = settings.ocrMode

        // 1. İsteğe bağlı Gemini AI Vision (ücretsiz anahtar girilmişse manga/el yazısı için en iyisi)
        if ((ocrMode == "gemini" || ocrMode == "auto") && settings.geminiKey.isNotBlank()) {
            runCatching { runGeminiVision(bitmap, settings.geminiKey) }
                .getOrNull()
                ?.takeIf { it.blocks.isNotEmpty() }
                ?.let { return@withContext it }
        }

        val imgW = bitmap.width.coerceAtLeast(1).toFloat()
        val imgH = bitmap.height.coerceAtLeast(1).toFloat()
        var blocks: List<Pair<String, RectF>> = emptyList()
        var usedEngine = "mlkit"

        // 2. Japonca / Korece / Çince / Rusça / Arapça / Yunanca seçiliyse önce OCR.space dene
        if (langOpt.preferCloud && ocrMode != "local") {
            runCatching {
                val lines = runOcrSpace(bitmap, langOpt.ocrSpaceCode, langOpt.ocrSpaceEngine, settings.ocrSpaceKey)
                blocks = clusterLines(lines, imgW, imgH)
                usedEngine = "ocrspace"
            }
        }

        // 3. Birincil Cihaz İçi Sınırsız Google ML Kit OCR (~150ms, %100 çevrimdışı, sıfır kota!)
        if (blocks.isEmpty()) {
            blocks = runMlKitLocal(bitmap, imgW, imgH)
            usedEngine = "mlkit-local"
        }

        // 4. ML Kit boş döndüyse ve bulut kapalı değilse OCR.space yedek dene
        if (blocks.isEmpty() && ocrMode != "local") {
            runCatching {
                val lines = runOcrSpace(bitmap, langOpt.ocrSpaceCode, langOpt.ocrSpaceEngine, settings.ocrSpaceKey)
                blocks = clusterLines(lines, imgW, imgH)
                usedEngine = "ocrspace"
            }
        }

        if (blocks.isEmpty()) {
            return@withContext OcrTranslationResult(
                blocks = emptyList(),
                fullOriginal = "",
                fullTranslated = "",
                detectedLang = "auto",
                detectedLangName = "Metin Bulunamadı",
                ocrEngineUsed = usedEngine
            )
        }

        // Tüm metin bloklarını ÇeviriPro motoruyla topluca Türkçeye çevir
        val translations = TranslationEngine.translateBatch(
            items = blocks.map { BatchItem(it.first, isHtml = false) },
            settings = settings
        )

        val finalBlocks = blocks.mapIndexed { idx, (orig, rect) ->
            val tr = translations[idx]
            OcrTranslatedBlock(
                original = orig,
                translated = tr.translated,
                detectedLang = tr.detectedLang,
                boxNorm = rect
            )
        }

        val primaryLang = finalBlocks.firstOrNull { it.detectedLang != "auto" && it.detectedLang != "tr" }?.detectedLang
            ?: finalBlocks.firstOrNull()?.detectedLang
            ?: "auto"

        OcrTranslationResult(
            blocks = finalBlocks,
            fullOriginal = finalBlocks.joinToString("\n\n") { it.original },
            fullTranslated = finalBlocks.joinToString("\n\n") { it.translated },
            detectedLang = primaryLang,
            detectedLangName = AppSettings.getLanguageNameTr(primaryLang),
            ocrEngineUsed = usedEngine
        )
    }

    private suspend fun runMlKitLocal(bitmap: Bitmap, imgW: Float, imgH: Float): List<Pair<String, RectF>> {
        val image = InputImage.fromBitmap(bitmap, 0)
        val visionText = suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener { err ->
                    if (cont.isActive) cont.resumeWithException(err)
                }
        }

        val out = mutableListOf<Pair<String, RectF>>()
        for (block in visionText.textBlocks) {
            val box = block.boundingBox ?: continue
            // Satır sonlarını doğal cümle akışına birleştir
            val text = block.lines
                .map { it.text.trim() }
                .filter { it.isNotEmpty() }
                .fold("") { acc, cur ->
                    when {
                        acc.isEmpty() -> cur
                        acc.endsWith("-") && cur.firstOrNull()?.isLetter() == true -> acc.dropLast(1) + cur
                        else -> "$acc $cur"
                    }
                }
                .trim()

            if (text.length < 2 || !text.any { it.isLetter() }) continue
            val norm = RectF(
                (box.left / imgW).coerceIn(0f, 1f),
                (box.top / imgH).coerceIn(0f, 1f),
                (box.right / imgW).coerceIn(0f, 1f),
                (box.bottom / imgH).coerceIn(0f, 1f)
            )
            out.add(text to norm)
        }
        return out
    }

    private fun encodeOptimizedJpegBase64(bitmap: Bitmap, maxDim: Int = 1600): String {
        val scale = if (maxOf(bitmap.width, bitmap.height) > maxDim) {
            maxDim.toFloat() / maxOf(bitmap.width, bitmap.height)
        } else 1f
        val bmp = if (scale < 1f) {
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true)
        } else bitmap
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, baos)
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    private fun runOcrSpace(bitmap: Bitmap, lang: String, engine: String, userKey: String): List<RawLine> {
        val b64 = encodeOptimizedJpegBase64(bitmap)
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("apikey", userKey.ifBlank { "helloworld" })
            .addFormDataPart("base64Image", "data:image/jpeg;base64,$b64")
            .addFormDataPart("isOverlayRequired", "true")
            .addFormDataPart("detectOrientation", "true")
            .addFormDataPart("scale", "true")
            .addFormDataPart("OCREngine", engine)
            .addFormDataPart("language", if (lang == "auto" && engine != "2") "eng" else lang)
            .build()

        val req = Request.Builder().url("https://api.ocr.space/parse/image").post(body).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("OCR.space HTTP ${resp.code}")
            val json = JSONObject(resp.body?.string() ?: "{}")
            if (json.optBoolean("IsErroredOnProcessing", false)) error("OCR.space hatası")
            val parsed = json.optJSONArray("ParsedResults")?.optJSONObject(0) ?: return emptyList()
            val linesArr = parsed.optJSONObject("TextOverlay")?.optJSONArray("Lines") ?: return emptyList()
            val out = mutableListOf<RawLine>()
            for (i in 0 until linesArr.length()) {
                val lineObj = linesArr.optJSONObject(i) ?: continue
                val words = lineObj.optJSONArray("Words") ?: continue
                if (words.length() == 0) continue
                var minX = Float.MAX_VALUE
                var minY = Float.MAX_VALUE
                var maxX = 0f
                var maxY = 0f
                for (w in 0 until words.length()) {
                    val wObj = words.optJSONObject(w) ?: continue
                    val l = wObj.optDouble("Left", 0.0).toFloat()
                    val t = wObj.optDouble("Top", 0.0).toFloat()
                    val r = l + wObj.optDouble("Width", 0.0).toFloat()
                    val b = t + wObj.optDouble("Height", 0.0).toFloat()
                    if (l < minX) minX = l
                    if (t < minY) minY = t
                    if (r > maxX) maxX = r
                    if (b > maxY) maxY = b
                }
                val text = lineObj.optString("LineText", "").trim()
                if (text.isNotEmpty() && maxX > minX && maxY > minY) {
                    out.add(RawLine(text, minX, minY, maxX, maxY))
                }
            }
            return out
        }
    }

    private fun clusterLines(lines: List<RawLine>, imgW: Float, imgH: Float): List<Pair<String, RectF>> {
        if (lines.isEmpty()) return emptyList()
        val sorted = lines.sortedWith(compareBy<RawLine> { it.top }.thenBy { it.left })
        data class Group(
            val items: MutableList<RawLine>,
            var minX: Float, var minY: Float, var maxX: Float, var maxY: Float, var avgH: Float
        )
        val groups = mutableListOf<Group>()
        for (l in sorted) {
            val h = (l.bottom - l.top).coerceAtLeast(1f)
            val match = groups.firstOrNull { g ->
                val vGap = l.top - g.maxY
                val vOk = vGap >= -g.avgH * 0.4f && vGap <= g.avgH * 1.15f
                val hOverlap = minOf(l.right, g.maxX) - maxOf(l.left, g.minX)
                val hOk = hOverlap > -g.avgH * 1.4f
                val sizeOk = h <= g.avgH * 1.85f && g.avgH <= h * 1.85f
                vOk && hOk && sizeOk
            }
            if (match != null) {
                match.items.add(l)
                match.minX = minOf(match.minX, l.left)
                match.minY = minOf(match.minY, l.top)
                match.maxX = maxOf(match.maxX, l.right)
                match.maxY = maxOf(match.maxY, l.bottom)
                match.avgH = match.items.map { it.bottom - it.top }.average().toFloat()
            } else {
                groups.add(Group(mutableListOf(l), l.left, l.top, l.right, l.bottom, h))
            }
        }
        return groups.map { g ->
            val merged = g.items.joinToString(" ") { it.text }.trim()
            val rect = RectF(
                (g.minX / imgW).coerceIn(0f, 1f),
                (g.minY / imgH).coerceIn(0f, 1f),
                (g.maxX / imgW).coerceIn(0f, 1f),
                (g.maxY / imgH).coerceIn(0f, 1f)
            )
            merged to rect
        }
    }

    private fun runGeminiVision(bitmap: Bitmap, apiKey: String): OcrTranslationResult {
        val b64 = encodeOptimizedJpegBase64(bitmap)
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${URLEncoder.encode(apiKey, "UTF-8")}"
        val prompt = """
            Bu görseldeki TÜM metin bloklarını oku ve her bloğu doğal, birebir anlamda Türkçeye çevir.
            Her blok için 0-1000 ölçeğinde [ymin, xmin, ymax, xmax] konum kutusu ver.
            SADECE şu JSON'u döndür:
            {"detectedLang":"en","blocks":[{"original":"...","translated":"...","box_2d":[ymin,xmin,ymax,xmax]}]}
        """.trimIndent()

        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().apply {
                    put(JSONObject().put("text", prompt))
                    put(JSONObject().put("inline_data", JSONObject().apply {
                        put("mime_type", "image/jpeg")
                        put("data", b64)
                    }))
                })
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.1)
                put("responseMimeType", "application/json")
            })
        }

        val req = Request.Builder().url(url).post(payload.toString().toRequestBody(JSON_MEDIA)).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Gemini Vision HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string() ?: "{}")
            var raw = root.getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
                .getJSONArray("parts").getJSONObject(0).getString("text")
            val fence = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE).find(raw)
            if (fence != null) raw = fence.groupValues[1].trim()

            val parsed = JSONObject(raw)
            val lang = parsed.optString("detectedLang", "auto")
            val arr = parsed.optJSONArray("blocks") ?: JSONArray()
            val blocks = mutableListOf<OcrTranslatedBlock>()
            for (i in 0 until arr.length()) {
                val b = arr.optJSONObject(i) ?: continue
                val orig = b.optString("original", "").trim()
                val tr = b.optString("translated", orig).trim()
                if (orig.isEmpty() && tr.isEmpty()) continue
                val boxArr = b.optJSONArray("box_2d")
                val rect = if (boxArr != null && boxArr.length() == 4) {
                    val ymin = (boxArr.optDouble(0, 40.0) / 1000.0).toFloat().coerceIn(0f, 1f)
                    val xmin = (boxArr.optDouble(1, 40.0) / 1000.0).toFloat().coerceIn(0f, 1f)
                    val ymax = (boxArr.optDouble(2, 960.0) / 1000.0).toFloat().coerceIn(0f, 1f)
                    val xmax = (boxArr.optDouble(3, 960.0) / 1000.0).toFloat().coerceIn(0f, 1f)
                    RectF(xmin, ymin, maxOf(xmin + 0.05f, xmax), maxOf(ymin + 0.03f, ymax))
                } else RectF(0.05f, 0.05f, 0.95f, 0.95f)
                blocks.add(OcrTranslatedBlock(orig, tr, lang, rect))
            }
            return OcrTranslationResult(
                blocks = blocks,
                fullOriginal = blocks.joinToString("\n\n") { it.original },
                fullTranslated = blocks.joinToString("\n\n") { it.translated },
                detectedLang = lang,
                detectedLangName = AppSettings.getLanguageNameTr(lang),
                ocrEngineUsed = "gemini-vision"
            )
        }
    }
}
