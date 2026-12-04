package com.ceviripro.android.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.ceviripro.android.R
import com.ceviripro.android.data.AppSettings
import com.ceviripro.android.data.GlossaryEntry
import com.ceviripro.android.engine.TranslationEngine

class SettingsFragment : Fragment() {

    private lateinit var settings: AppSettings

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_settings, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        settings = AppSettings(requireContext())

        val spEngine = view.findViewById<Spinner>(R.id.sp_engine)
        val chkRefine = view.findViewById<CheckBox>(R.id.chk_smart_refine)
        val spOcrLang = view.findViewById<Spinner>(R.id.sp_ocr_lang)
        val etGlossary = view.findViewById<EditText>(R.id.et_glossary)
        val etGemini = view.findViewById<EditText>(R.id.et_key_gemini)
        val etGroq = view.findViewById<EditText>(R.id.et_key_groq)
        val etDeepl = view.findViewById<EditText>(R.id.et_key_deepl)
        val etOcrSpace = view.findViewById<EditText>(R.id.et_key_ocrspace)
        val btnSave = view.findViewById<Button>(R.id.btn_save_settings)

        spEngine.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            AppSettings.ENGINE_OPTIONS.map { it.second }
        )
        spEngine.setSelection(
            AppSettings.ENGINE_OPTIONS.indexOfFirst { it.first == settings.engine }.coerceAtLeast(0)
        )

        spOcrLang.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            AppSettings.OCR_LANGUAGES.map { it.label }
        )
        spOcrLang.setSelection(
            AppSettings.OCR_LANGUAGES.indexOfFirst { it.code == settings.ocrLanguage }.coerceAtLeast(0)
        )

        chkRefine.isChecked = settings.smartTurkishRefine
        etGlossary.setText(settings.getGlossary().joinToString("\n") { "${it.source} = ${it.target}" })
        etGemini.setText(settings.geminiKey)
        etGroq.setText(settings.groqKey)
        etDeepl.setText(settings.deeplKey)
        etOcrSpace.setText(settings.ocrSpaceKey)

        btnSave.setOnClickListener {
            settings.engine = AppSettings.ENGINE_OPTIONS[spEngine.selectedItemPosition].first
            settings.ocrLanguage = AppSettings.OCR_LANGUAGES[spOcrLang.selectedItemPosition].code
            settings.smartTurkishRefine = chkRefine.isChecked
            settings.geminiKey = etGemini.text.toString()
            settings.groqKey = etGroq.text.toString()
            settings.deeplKey = etDeepl.text.toString()
            settings.ocrSpaceKey = etOcrSpace.text.toString()

            val glossary = etGlossary.text.toString()
                .lines()
                .mapNotNull { line ->
                    val trimmed = line.trim()
                    if (trimmed.isEmpty()) null
                    else if (trimmed.contains("=")) {
                        val src = trimmed.substringBefore("=").trim()
                        val dst = trimmed.substringAfter("=").trim()
                        if (src.isNotEmpty()) GlossaryEntry(src, dst.ifEmpty { src }) else null
                    } else {
                        GlossaryEntry(trimmed, trimmed)
                    }
                }
            settings.saveGlossary(glossary)
            TranslationEngine.clearCache()
            Toast.makeText(requireContext(), "✓ Ayarlar kaydedildi", Toast.LENGTH_SHORT).show()
        }
    }
}
