package com.ceviripro.android.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.util.Base64
import com.ceviripro.android.data.AppSettings
import com.ceviripro.android.data.TurkishRefiner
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
    val boxNorm: RectF, // 0f..1f normalize koordinatlar
    val bgColor: Int = Color.parseColor("#0F172A"),
    val textColor: Int = Color.WHITE,
    val lineCount: Int = 1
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
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val NOISE_TOKEN_RE = Regex(
        "^([@#]\\S+|https?://\\S+|\\d+(?:[.,]\\d+)?\\s*(s|sn|m|dk|h|sa|d|g|w|b|k|m|pt|pts|%|\\$|€|₺)?|[A-Z0-9._/-]{1,4})$",
        RegexOption.IGNORE_CASE
    )

    private data class RawLine(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float)
    private data class CandidateBlock(val text: String, val rectNorm: RectF, val lineCount: Int)

    suspend fun recognizeAndTranslate(
        bitmap: Bitmap,
        settings: AppSettings,
        ocrLangOverride: String? = null,
        isFullScreenCapture: Boolean = false
    ): OcrTranslationResult = withContext(Dispatchers.IO) {
        val langCode = ocrLangOverride ?: settings.ocrLanguage
        val langOpt = AppSettings.OCR_LANGUAGES.firstOrNull { it.code == langCode }
            ?: AppSettings.OCR_LANGUAGES.first()
        val ocrMode = settings.ocrMode

        // 1. İsteğe bağlı Gemini AI Vision
        if ((ocrMode == "gemini" || ocrMode == "auto") && settings.geminiKey.isNotBlank()) {
            runCatching { runGeminiVision(bitmap, settings.geminiKey) }
                .getOrNull()
                ?.takeIf { it.blocks.isNotEmpty() }
                ?.let { return@withContext enrichColors(it, bitmap) }
        }

        // Hız için tam ekran görüntüsünü ML Kit'e vermeden önce en fazla 1280px'e ölçekle (~3 kat hızlı!)
        val ocrBitmap = scaleBitmapForOcr(bitmap, if (isFullScreenCapture) 1280 else 1600)
        val imgW = ocrBitmap.width.coerceAtLeast(1).toFloat()
        val imgH = ocrBitmap.height.coerceAtLeast(1).toFloat()

        var candidates: List<CandidateBlock> = emptyList()
        var usedEngine = "mlkit-local"

        try {
            // 2. Japonca / Korece / Çince / Rusça / Arapça / Yunanca seçiliyse önce OCR.space
            if (langOpt.preferCloud && ocrMode != "local") {
                runCatching {
                    val lines = runOcrSpace(ocrBitmap, langOpt.ocrSpaceCode, langOpt.ocrSpaceEngine, settings.ocrSpaceKey)
                    candidates = clusterLines(lines, imgW, imgH)
                    usedEngine = "ocrspace"
                }
            }

            // 3. Cihaz içi sınırsız Google ML Kit OCR (~90ms!)
            if (candidates.isEmpty()) {
                candidates = runMlKitLocal(ocrBitmap, imgW, imgH, isFullScreenCapture)
                usedEngine = "mlkit-local"
            }

            // 4. Boşsa ve bulut açıksa OCR.space yedek
            if (candidates.isEmpty() && ocrMode != "local") {
                runCatching {
                    val lines = runOcrSpace(ocrBitmap, langOpt.ocrSpaceCode, langOpt.ocrSpaceEngine, settings.ocrSpaceKey)
                    candidates = clusterLines(lines, imgW, imgH)
                    usedEngine = "ocrspace"
                }
            }
        } finally {
            if (ocrBitmap !== bitmap) ocrBitmap.recycle()
        }

        // Tam ekran modunda tarayıcı adres çubuğu, alt navigasyon ve çöp kısa etiketleri temizle
        val filtered = candidates.filter { c ->
            isTranslatableBlock(c, isFullScreenCapture)
        }

        if (filtered.isEmpty()) {
            return@withContext OcrTranslationResult(
                blocks = emptyList(),
                fullOriginal = "",
                fullTranslated = "",
                detectedLang = "auto",
                detectedLangName = "Metin Bulunamadı",
                ocrEngineUsed = usedEngine
            )
        }

        val translations = TranslationEngine.translateBatch(
            items = filtered.map { BatchItem(it.text, isHtml = false) },
            settings = settings
        )

        val finalBlocks = mutableListOf<OcrTranslatedBlock>()
        for (idx in filtered.indices) {
            val cand = filtered[idx]
            val tr = translations[idx]
            // Zaten Türkçe veya çevirisi orijinaliyle birebir aynıysa ekranı gereksiz kapatma!
            if (tr.skipped) continue
            if (tr.translated.trim().equals(cand.text.trim(), ignoreCase = true)) continue

            val (bg, fg) = sampleBlockColors(bitmap, cand.rectNorm)
            finalBlocks.add(
                OcrTranslatedBlock(
                    original = cand.text,
                    translated = tr.translated,
                    detectedLang = tr.detectedLang,
                    boxNorm = cand.rectNorm,
                    bgColor = bg,
                    textColor = fg,
                    lineCount = cand.lineCount
                )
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

    private fun isTranslatableBlock(c: CandidateBlock, isFullScreen: Boolean): Boolean {
        val text = c.text.trim()
        if (text.length < 3) return false
        if (NOISE_TOKEN_RE.matches(text)) return false

        // Harf oranı çok düşükse (grafik rakamları, koordinatlar, 8B, S 20, Qt3 vb.) atla
        val letterCount = text.count { it.isLetter() }
        if (letterCount < 3) return false
        val nonSpace = text.count { !it.isWhitespace() }.coerceAtLeast(1)
        if (letterCount.toFloat() / nonSpace < 0.42f) return false

        if (isFullScreen) {
            // Üst durum + tarayıcı adres çubuğunu ve alt navigasyon çubuğunu bozma
            if (c.rectNorm.bottom < 0.085f || c.rectNorm.top > 0.905f) return false
            // Çok küçük tek kelimelik grafik/buton parçalarını (genişlik < %16 ve tek kısa kelime) atla
            val words = text.split(Regex("\\s+")).filter { it.any { ch -> ch.isLetter() } }
            if (words.size == 1 && text.length <= 5 && c.rectNorm.width() < 0.18f) return false
            // Sosyal medya kullanıcı satırı ("Shirin Ghaffary @shiringhaffary · 13s")
            if (text.contains("@") && words.size <= 4 && text.length < 48) return false
            // Zaten Türkçe ise atla
            if (TurkishRefiner.isLikelyTurkish(text)) return false
        }

        return true
    }

    /**
     * Ekran görüntüsünde metin kutusunun kenar piksellerinden gerçek arka plan rengini örnekler.
     * Böylece çeviri kutusu sayfanın kendi rengine (siyah, koyu gri, beyaz vb.) %100 uyum sağlar!
     */
    private fun sampleBlockColors(bitmap: Bitmap, norm: RectF): Pair<Int, Int> {
        val w = bitmap.width
        val h = bitmap.height
        val l = (norm.left * w).toInt().coerceIn(0, w - 1)
        val t = (norm.top * h).toInt().coerceIn(0, h - 1)
        val r = (norm.right * w).toInt().coerceIn(l, w - 1)
        val b = (norm.bottom * h).toInt().coerceIn(t, h - 1)

        val padX = ((r - l) * 0.04f).toInt().coerceIn(2, 10)
        val padY = ((b - t) * 0.12f).toInt().coerceIn(2, 10)
        val sx1 = (l - padX).coerceAtLeast(0)
        val sx2 = (r + padX).coerceAtMost(w - 1)
        val sy1 = (t - padY).coerceAtLeast(0)
        val sy2 = (b + padY).coerceAtMost(h - 1)
        val midX = (l + r) / 2
        val midY = (t + b) / 2

        val pts = listOf(
            sx1 to sy1, midX to sy1, sx2 to sy1,
            sx1 to sy2, midX to sy2, sx2 to sy2,
            sx1 to midY, sx2 to midY
        )

        val rs = mutableListOf<Int>()
        val gs = mutableListOf<Int>()
        val bs = mutableListOf<Int>()
        for ((px, py) in pts) {
            val c = bitmap.getPixel(px.coerceIn(0, w - 1), py.coerceIn(0, h - 1))
            rs.add(Color.red(c))
            gs.add(Color.green(c))
            bs.add(Color.blue(c))
        }
        rs.sort(); gs.sort(); bs.sort()
        val medR = rs[rs.size / 2]
        val medG = gs[gs.size / 2]
        val medB = bs[bs.size / 2]

        val bg = Color.rgb(medR, medG, medB)
        // WCAG parlaklık formülü ile en net okunan yazı rengini seç
        val luminance = (0.299 * medR + 0.587 * medG + 0.114 * medB)
        val fg = if (luminance < 138.0) Color.parseColor("#F1F5F9") else Color.parseColor("#0F172A")
        return bg to fg
    }

    private fun enrichColors(res: OcrTranslationResult, bitmap: Bitmap): OcrTranslationResult {
        val colored = res.blocks.map { b ->
            val (bg, fg) = sampleBlockColors(bitmap, b.boxNorm)
            b.copy(bgColor = bg, textColor = fg)
        }
        return res.copy(blocks = colored)
    }

    private fun scaleBitmapForOcr(bitmap: Bitmap, maxDim: Int): Bitmap {
        val curMax = maxOf(bitmap.width, bitmap.height)
        if (curMax <= maxDim) return bitmap
        val scale = maxDim.toFloat() / curMax.toFloat()
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true
        )
    }

    private suspend fun runMlKitLocal(
        bitmap: Bitmap,
        imgW: Float,
        imgH: Float,
        isFullScreen: Boolean
    ): List<CandidateBlock> {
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

        val out = mutableListOf<CandidateBlock>()
        for (block in visionText.textBlocks) {
            val box = block.boundingBox ?: continue
            val lines = block.lines.map { it.text.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue

            val text = lines.fold("") { acc, cur ->
                when {
                    acc.isEmpty() -> cur
                    acc.endsWith("-") && cur.firstOrNull()?.isLetter() == true -> acc.dropLast(1) + cur
                    else -> "$acc $cur"
                }
            }.trim()

            if (text.length < 2 || !text.any { it.isLetter() }) continue
            val norm = RectF(
                (box.left / imgW).coerceIn(0f, 1f),
                (box.top / imgH).coerceIn(0f, 1f),
                (box.right / imgW).coerceIn(0f, 1f),
                (box.bottom / imgH).coerceIn(0f, 1f)
            )
            // Çok ince/küçük görsel gürültüsü
            if (isFullScreen && norm.height() < 0.011f) continue
            out.add(CandidateBlock(text, norm, lines.size))
        }
        return out
    }

    private fun encodeOptimizedJpegBase64(bitmap: Bitmap, maxDim: Int = 1400): String {
        val scaled = scaleBitmapForOcr(bitmap, maxDim)
        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 84, baos)
        if (scaled !== bitmap) scaled.recycle()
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

    private fun clusterLines(lines: List<RawLine>, imgW: Float, imgH: Float): List<CandidateBlock> {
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
            CandidateBlock(merged, rect, g.items.size)
        }
    }

    private fun runGeminiVision(bitmap: Bitmap, apiKey: String): OcrTranslationResult {
        val b64 = encodeOptimizedJpegBase64(bitmap)
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${URLEncoder.encode(apiKey, "UTF-8")}"
        val prompt = """
            Bu görseldeki TÜM anlamlı metin bloklarını oku ve her bloğu doğal, birebir anlamda Türkçeye çevir.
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
