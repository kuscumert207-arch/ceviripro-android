package com.ceviripro.android.data

import java.util.Locale

data class PreparedText(
    val text: String,
    val placeholders: List<String>
)

/**
 * ÇeviriPro Türkçe Anlam İyileştirici, Deyim/Teknik Terim Koruyucu ve Dil Algılayıcı
 */
object TurkishRefiner {

    private val TR_LOCALE = Locale("tr", "TR")

    private val IDIOM_NORMALIZE_MAP: List<Pair<Regex, String>> = listOf(
        Regex("\\bbreak a leg\\b", RegexOption.IGNORE_CASE) to "good luck",
        Regex("\\braining cats and dogs\\b", RegexOption.IGNORE_CASE) to "pouring rain heavily",
        Regex("\\bpiece of cake\\b", RegexOption.IGNORE_CASE) to "extremely easy",
        Regex("\\bonce in a blue moon\\b", RegexOption.IGNORE_CASE) to "very rarely",
        Regex("\\bunder the weather\\b", RegexOption.IGNORE_CASE) to "feeling slightly unwell",
        Regex("\\bbite the bullet\\b", RegexOption.IGNORE_CASE) to "face the difficult situation bravely",
        Regex("\\bcut corners\\b", RegexOption.IGNORE_CASE) to "take shortcuts and compromise quality",
        Regex("\\bhit the nail on the head\\b", RegexOption.IGNORE_CASE) to "be completely right about this",
        Regex("\\bcosts an arm and a leg\\b", RegexOption.IGNORE_CASE) to "is extremely expensive",
        Regex("\\bcost an arm and a leg\\b", RegexOption.IGNORE_CASE) to "be extremely expensive",
        Regex("\\bkill two birds with one stone\\b", RegexOption.IGNORE_CASE) to "achieve two goals at once",
        Regex("\\bspill the beans\\b", RegexOption.IGNORE_CASE) to "reveal the secret",
        Regex("\\bthe ball is in your court\\b", RegexOption.IGNORE_CASE) to "the decision is now up to you",
        Regex("\\bbest of both worlds\\b", RegexOption.IGNORE_CASE) to "the advantages of both options",
        Regex("\\bno pain,?\\s*no gain\\b", RegexOption.IGNORE_CASE) to "nothing is achieved without effort",
        Regex("\\bburn the midnight oil\\b", RegexOption.IGNORE_CASE) to "work late into the night",
        Regex("\\bback to the drawing board\\b", RegexOption.IGNORE_CASE) to "start over from scratch",
        Regex("\\bget out of hand\\b", RegexOption.IGNORE_CASE) to "get out of control",
        Regex("\\bhang in there\\b", RegexOption.IGNORE_CASE) to "stay strong and do not give up",
        Regex("\\brule of thumb\\b", RegexOption.IGNORE_CASE) to "practical general guideline",
        Regex("\\bstate of the art\\b", RegexOption.IGNORE_CASE) to "cutting-edge modern",
        Regex("\\bin a nutshell\\b", RegexOption.IGNORE_CASE) to "in short",
        Regex("\\btake it with a grain of salt\\b", RegexOption.IGNORE_CASE) to "view it with healthy skepticism",
        Regex("\\bworks like a charm\\b", RegexOption.IGNORE_CASE) to "works wonderfully",
        Regex("\\byikes(?=[!\\s.,]|$)", RegexOption.IGNORE_CASE) to "oh no, that is bad",
        Regex("\\bnot gonna lie\\b", RegexOption.IGNORE_CASE) to "to be honest",
        Regex("\\bngl\\b", RegexOption.IGNORE_CASE) to "to be honest",
        Regex("\\bhot take\\b", RegexOption.IGNORE_CASE) to "bold opinion",
        Regex("\\bgame changer\\b", RegexOption.IGNORE_CASE) to "revolutionary breakthrough",
        Regex("\\bunder the hood\\b", RegexOption.IGNORE_CASE) to "internally behind the scenes",
        Regex("\\bout of the box\\b", RegexOption.IGNORE_CASE) to "ready to use immediately",
        Regex("\\bno[- ]brainer\\b", RegexOption.IGNORE_CASE) to "an obvious easy choice",
        Regex("\\bhands down\\b", RegexOption.IGNORE_CASE) to "without a doubt",
        Regex("\\bspot on\\b", RegexOption.IGNORE_CASE) to "completely accurate",
        Regex("\\bdead wrong\\b", RegexOption.IGNORE_CASE) to "completely wrong",
        Regex("\\blong story short\\b", RegexOption.IGNORE_CASE) to "to summarize briefly",
        Regex("\\bat the end of the day\\b", RegexOption.IGNORE_CASE) to "ultimately",
        Regex("\\bfair enough\\b", RegexOption.IGNORE_CASE) to "that is reasonable",
        Regex("\\bto be fair\\b", RegexOption.IGNORE_CASE) to "to be objective",
        Regex("\\bin the wild\\b", RegexOption.IGNORE_CASE) to "in real-world usage",
        Regex("\\bspace case\\b", RegexOption.IGNORE_CASE) to "space situation",
        Regex("\\bedge cases\\b", RegexOption.IGNORE_CASE) to "extreme boundary situations",
        Regex("\\bedge case\\b", RegexOption.IGNORE_CASE) to "extreme boundary situation",
        Regex("\\buse cases\\b", RegexOption.IGNORE_CASE) to "usage scenarios",
        Regex("\\buse case\\b", RegexOption.IGNORE_CASE) to "usage scenario",
        Regex("\\btest cases\\b", RegexOption.IGNORE_CASE) to "test scenarios",
        Regex("\\btest case\\b", RegexOption.IGNORE_CASE) to "test scenario",
        Regex("\\bbase case\\b", RegexOption.IGNORE_CASE) to "fundamental situation",
        Regex("\\bworst[- ]case\\b", RegexOption.IGNORE_CASE) to "worst scenario",
        Regex("\\bbest[- ]case\\b", RegexOption.IGNORE_CASE) to "best scenario",
        Regex("\\bagent harnesses\\b", RegexOption.IGNORE_CASE) to "AI agent test frameworks",
        Regex("\\bagent harness\\b", RegexOption.IGNORE_CASE) to "AI agent test framework",
        Regex("\\bagent tasks\\b", RegexOption.IGNORE_CASE) to "AI agent tasks",
        Regex("\\bagent task\\b", RegexOption.IGNORE_CASE) to "AI agent task",
        Regex("\\bare regressions versus\\b", RegexOption.IGNORE_CASE) to "show regression compared to",
        Regex("\\bis a regression versus\\b", RegexOption.IGNORE_CASE) to "shows regression compared to",
        Regex("\\bbenchmarks\\b", RegexOption.IGNORE_CASE) to "performance tests",
        Regex("\\bbenchmark\\b", RegexOption.IGNORE_CASE) to "performance test"
    )

    private val PROTECTED_TECH_NOUNS: List<Regex> = listOf(
        Regex("\\bLean(?=\\s+(?:version|proof|code|formalization|4|3|library|compiler|language|script))\\b"),
        Regex("\\bRust(?=\\s+(?:version|code|compiler|language|crate|library|backend|runtime))\\b"),
        Regex("\\bSwift(?=\\s+(?:version|code|compiler|language|UI|package|library))\\b")
    )

    private val TURKISH_POST_FIXES: List<Pair<Regex, String>> = listOf(
        Regex("\\s+([.,;:!?])(?=\\s|$|<)") to "$1",
        Regex("\\(\\s+") to "(",
        Regex("\\s+\\)") to ")",
        Regex("[ \\t]{2,}") to " ",
        Regex("\\bkurabiyeleri kabul et\\b", RegexOption.IGNORE_CASE) to "çerezleri kabul et",
        Regex("\\bkurabiye ayarları\\b", RegexOption.IGNORE_CASE) to "çerez ayarları",
        Regex("\\bkurabiye politikası\\b", RegexOption.IGNORE_CASE) to "çerez politikası",
        Regex("\\bkurabiyeler kullanıyoruz\\b", RegexOption.IGNORE_CASE) to "çerezler kullanıyoruz",
        Regex("\\bkaydolun veya oturum açın\\b", RegexOption.IGNORE_CASE) to "kaydolun veya giriş yapın",
        Regex("\\bdaha fazla bilgi edin\\b", RegexOption.IGNORE_CASE) to "daha fazla bilgi edinin",
        Regex("\\buzay davası\\b", RegexOption.IGNORE_CASE) to "uzayı durumu",
        Regex("\\buzayı davası\\b", RegexOption.IGNORE_CASE) to "uzayı durumu",
        Regex("\\bkenar davası\\b", RegexOption.IGNORE_CASE) to "uç durum",
        Regex("\\bkullanım davası\\b", RegexOption.IGNORE_CASE) to "kullanım senaryosu",
        Regex("\\btest davası\\b", RegexOption.IGNORE_CASE) to "test senaryosu",
        Regex("\\bAI aracı görev", RegexOption.IGNORE_CASE) to "yapay zeka ajanı görev",
        Regex("\\byapay zeka aracı görev", RegexOption.IGNORE_CASE) to "yapay zeka ajanı görev",
        Regex("\\bAI aracı test çerçeve", RegexOption.IGNORE_CASE) to "yapay zeka ajanı test çerçeve",
        Regex("\\byapay zeka aracı test çerçeve", RegexOption.IGNORE_CASE) to "yapay zeka ajanı test çerçeve",
        Regex("\\baracı test çerçeve", RegexOption.IGNORE_CASE) to "ajan test çerçeve",
        Regex("\\bajan koşumunda\\b", RegexOption.IGNORE_CASE) to "ajan test düzeneğinde",
        Regex("\\bajan koşumları", RegexOption.IGNORE_CASE) to "ajan test düzenekleri",
        Regex("\\btemsilci görev", RegexOption.IGNORE_CASE) to "ajan görev",
        Regex("\\bAh hayır, bu kötü!", RegexOption.IGNORE_CASE) to "Eyvah!",
        Regex("\\bAman Tanrım, bu kötü!", RegexOption.IGNORE_CASE) to "Eyvah!"
    )

    private val TURKISH_STOPWORDS = setOf(
        "ve", "bir", "bu", "da", "de", "için", "ile", "ama", "fakat", "ancak",
        "olarak", "gibi", "daha", "çok", "en", "her", "kadar", "sonra", "önce",
        "var", "yok", "olan", "oldu", "olur", "değil", "ben", "sen", "biz", "siz",
        "onlar", "şu", "şey", "nasıl", "neden", "niçin", "hangi", "tüm", "bütün",
        "hem", "veya", "ya", "mi", "mı", "mu", "mü", "ki", "ise", "çünkü", "eğer",
        "ayrıca", "sadece", "yalnızca", "şimdi", "burada", "hakkında", "üzerinde"
    )

    private val NON_LATIN_SCRIPT = Regex("[\\u0400-\\u04FF\\u0600-\\u06FF\\u3040-\\u30FF\\u4E00-\\u9FFF\\uAC00-\\uD7AF\\u0370-\\u03FF\\u0590-\\u05FF\\u0900-\\u097F]")
    private val UNIQUE_TR_CHARS = Regex("[ğĞşŞıİ]")
    private val ALL_TR_CHARS = Regex("[ğĞşŞıİçÇöÖüÜ]")
    private val COMMON_EN_WORDS = Regex("\\b(the|and|for|with|from|this|that|your|you|are|not)\\b", RegexOption.IGNORE_CASE)
    private val HTML_TAG_SPLIT = Regex("(<[^>]+>)")

    fun isLikelyTurkish(rawText: String?): Boolean {
        if (rawText.isNullOrBlank()) return false
        val text = rawText.replace(Regex("<[^>]+>"), " ").trim()
        if (text.length < 4) return false
        if (NON_LATIN_SCRIPT.containsMatchIn(text)) return false

        val words = text.lowercase(TR_LOCALE)
            .replace(Regex("[^a-zçğıöşü\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
        if (words.isEmpty()) return false

        val uniqueTr = UNIQUE_TR_CHARS.findAll(text).count()
        val allTr = ALL_TR_CHARS.findAll(text).count()
        val stops = words.count { it in TURKISH_STOPWORDS }
        val ratio = stops.toDouble() / words.size

        if (words.size <= 4) {
            if (uniqueTr >= 1 && !COMMON_EN_WORDS.containsMatchIn(text)) return true
            return stops >= 2 && ratio >= 0.4
        }
        return (uniqueTr >= 2 && stops >= 1) || (ratio >= 0.16 && allTr >= 1) || ratio >= 0.25
    }

    private fun preserveCase(original: String, replacement: String): String {
        if (original.isEmpty() || replacement.isEmpty()) return replacement
        if (original == original.uppercase(TR_LOCALE) && original != original.lowercase(TR_LOCALE)) {
            return replacement.uppercase(TR_LOCALE)
        }
        if (original[0].isUpperCase()) {
            return replacement.substring(0, 1).uppercase(TR_LOCALE) + replacement.substring(1)
        }
        return replacement
    }

    private fun replaceOutsideHtmlTags(html: String, regex: Regex, transform: (MatchResult) -> String): String {
        val sb = StringBuilder()
        var last = 0
        for (tag in HTML_TAG_SPLIT.findAll(html)) {
            val textChunk = html.substring(last, tag.range.first)
            if (textChunk.isNotEmpty()) sb.append(regex.replace(textChunk, transform))
            sb.append(tag.value)
            last = tag.range.last + 1
        }
        if (last < html.length) {
            sb.append(regex.replace(html.substring(last), transform))
        }
        return sb.toString()
    }

    fun prepareForTranslation(
        text: String,
        isHtml: Boolean,
        glossary: List<GlossaryEntry>,
        smartRefine: Boolean
    ): PreparedText {
        val placeholders = mutableListOf<String>()
        var out = text

        fun makePlaceholder(value: String): String {
            val idx = placeholders.size
            placeholders.add(value)
            return if (isHtml) "<span class=\"notranslate\" data-cp-ph=\"$idx\">CPPH${idx}X</span>" else "[[CPPH${idx}X]]"
        }

        // 1. Kullanıcı sözlüğü
        if (glossary.isNotEmpty()) {
            val sorted = glossary.sortedByDescending { it.source.length }
            for (item in sorted) {
                val src = item.source.trim()
                if (src.isEmpty()) continue
                val regex = Regex("\\b${Regex.escape(src)}\\b", RegexOption.IGNORE_CASE)
                val replacer: (MatchResult) -> String = { m ->
                    val targetVal = if (item.target == src) m.value else preserveCase(m.value, item.target)
                    makePlaceholder(targetVal)
                }
                out = if (isHtml) replaceOutsideHtmlTags(out, regex, replacer) else regex.replace(out, replacer)
            }
        }

        // 2. Düz metinde URL ve e-posta koruma
        if (!isHtml) {
            out = Regex("\\bhttps?://[^\\s<>()]+", RegexOption.IGNORE_CASE).replace(out) { makePlaceholder(it.value) }
            out = Regex("\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b", RegexOption.IGNORE_CASE)
                .replace(out) { makePlaceholder(it.value) }
        }

        // 3. Teknik özel adlar ve deyimler
        if (smartRefine) {
            for (nounRe in PROTECTED_TECH_NOUNS) {
                out = if (isHtml) replaceOutsideHtmlTags(out, nounRe) { makePlaceholder(it.value) }
                else nounRe.replace(out) { makePlaceholder(it.value) }
            }
            for ((pattern, clearEn) in IDIOM_NORMALIZE_MAP) {
                out = if (isHtml) replaceOutsideHtmlTags(out, pattern) { preserveCase(it.value, clearEn) }
                else pattern.replace(out) { preserveCase(it.value, clearEn) }
            }
        }

        return PreparedText(out, placeholders)
    }

    fun refineTurkishOutput(
        translated: String,
        placeholders: List<String>,
        isHtml: Boolean,
        smartRefine: Boolean
    ): String {
        var out = translated
        for (i in placeholders.indices) {
            val value = placeholders[i]
            if (isHtml) {
                val spanRe = Regex(
                    "<span[^>]*data-cp-ph=[\"']?$i[\"']?[^>]*>\\s*CPPH${i}X\\s*</span>",
                    RegexOption.IGNORE_CASE
                )
                out = spanRe.replace(out) { value }
            }
            val rawRe = Regex("\\[\\[\\s*CPPH${i}X\\s*]]|CPPH${i}X", RegexOption.IGNORE_CASE)
            out = rawRe.replace(out) { value }
        }

        if (!isHtml) {
            out = decodeBasicEntities(out)
        }

        if (smartRefine) {
            for ((pattern, replacement) in TURKISH_POST_FIXES) {
                out = if (isHtml) {
                    replaceOutsideHtmlTags(out, pattern) { m ->
                        if (replacement == "$1") m.groupValues[1] else replacement
                    }
                } else {
                    pattern.replace(out, replacement)
                }
            }
        }
        return out.trim()
    }

    fun decodeBasicEntities(str: String): String {
        return str
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
    }
}
