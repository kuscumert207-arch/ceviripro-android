package com.ceviripro.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.ceviripro.android.R
import com.ceviripro.android.data.AppSettings
import com.ceviripro.android.engine.TranslationEngine
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Brave, X, Reddit, WhatsApp veya herhangi bir uygulamada metin seçildiğinde
 * çıkan "ÇeviriPro" seçeneğine basınca sayfanın üzerinde yüzen çeviri kartı olarak açılır.
 */
class QuickTranslateActivity : AppCompatActivity() {

    private lateinit var settings: AppSettings
    private lateinit var tvLang: TextView
    private lateinit var tvResult: TextView
    private lateinit var tvExtra: TextView
    private lateinit var pb: ProgressBar
    private lateinit var btnCompare: Button

    private var sourceText: String = ""
    private var lastTranslated: String = ""
    private var currentEngine: String? = null
    private var tts: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_quick_translate)
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        settings = AppSettings(this)
        tvLang = findViewById(R.id.tv_quick_lang)
        tvResult = findViewById(R.id.tv_quick_result)
        tvExtra = findViewById(R.id.tv_quick_extra)
        pb = findViewById(R.id.pb_quick)
        btnCompare = findViewById(R.id.btn_quick_compare)

        findViewById<View>(R.id.btn_quick_close).setOnClickListener { finish() }

        findViewById<Button>(R.id.btn_quick_copy).setOnClickListener {
            if (lastTranslated.isNotBlank()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ÇeviriPro", lastTranslated))
                Toast.makeText(this, "Kopyalandı", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btn_quick_speak).setOnClickListener {
            speakTurkish(lastTranslated)
        }

        btnCompare.setOnClickListener {
            val next = if (currentEngine == "yandex") "google" else "yandex"
            runTranslation(next)
        }

        sourceText = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim()
            ?: intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
            ?: ""

        if (sourceText.isEmpty()) {
            finish()
            return
        }

        runTranslation(null)
    }

    private fun runTranslation(forceEngine: String?) {
        pb.visibility = View.VISIBLE
        tvResult.text = ""
        tvExtra.visibility = View.GONE
        tvLang.text = "Çevriliyor..."

        lifecycleScope.launch {
            try {
                val res = TranslationEngine.translateDetailed(sourceText, settings, forceEngine)
                pb.visibility = View.GONE
                lastTranslated = res.translated
                currentEngine = res.engineUsed
                tvLang.text = "${res.detectedLangName} → Türkçe"
                tvResult.text = res.translated
                btnCompare.text = if (res.engineUsed == "yandex") "⚡ Google" else "⚡ Yandex"

                val extraSb = StringBuilder()
                if (res.transliteration.isNotBlank()) {
                    extraSb.append("Okunuş: ").append(res.transliteration).append("\n")
                }
                if (res.alternatives.isNotEmpty()) {
                    extraSb.append("Alternatifler: ").append(res.alternatives.joinToString(", ")).append("\n")
                }
                for (g in res.dictionary) {
                    extraSb.append("${g.pos}: ${g.terms.joinToString(", ")}\n")
                }
                val extraStr = extraSb.toString().trim()
                if (extraStr.isNotEmpty()) {
                    tvExtra.text = extraStr
                    tvExtra.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                pb.visibility = View.GONE
                tvLang.text = "Hata"
                tvResult.text = "Çeviri yapılamadı: ${e.message}"
            }
        }
    }

    private fun speakTurkish(text: String) {
        if (text.isBlank()) return
        if (tts == null) {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale("tr", "TR")
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "cp_quick")
                }
            }
        } else {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "cp_quick")
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
