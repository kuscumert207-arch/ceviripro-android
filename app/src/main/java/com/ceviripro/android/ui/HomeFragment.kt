package com.ceviripro.android.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.ceviripro.android.R
import com.ceviripro.android.data.AppSettings
import com.ceviripro.android.engine.TranslationEngine
import com.ceviripro.android.overlay.FloatingTranslateService
import com.ceviripro.android.overlay.ProjectionCaptureActivity
import kotlinx.coroutines.launch
import java.util.Locale

class HomeFragment : Fragment() {

    private lateinit var settings: AppSettings
    private lateinit var tvPermStatus: TextView
    private lateinit var btnToggleFloating: Button
    private lateinit var etInput: EditText
    private lateinit var tvDetected: TextView
    private lateinit var boxOutput: View
    private lateinit var tvOutput: TextView
    private lateinit var tvDict: TextView

    private var tts: TextToSpeech? = null
    private var pendingIncomingText: String? = null

    private val notifPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            launchProjectionPermission()
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_home, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        settings = AppSettings(requireContext())

        tvPermStatus = view.findViewById(R.id.tv_overlay_perm_status)
        btnToggleFloating = view.findViewById(R.id.btn_toggle_floating)
        etInput = view.findViewById(R.id.et_quick_input)
        tvDetected = view.findViewById(R.id.tv_home_detected)
        boxOutput = view.findViewById(R.id.box_home_output)
        tvOutput = view.findViewById(R.id.tv_home_output)
        tvDict = view.findViewById(R.id.tv_home_dict)

        btnToggleFloating.setOnClickListener {
            if (FloatingTranslateService.isRunning) {
                val stopIntent = Intent(requireContext(), FloatingTranslateService::class.java).apply {
                    action = FloatingTranslateService.ACTION_STOP
                }
                requireContext().startService(stopIntent)
                btnToggleFloating.postDelayed({ refreshFloatingState() }, 250)
            } else {
                startFloatingFlow()
            }
        }

        view.findViewById<Button>(R.id.btn_home_translate).setOnClickListener {
            runQuickTranslate(etInput.text.toString())
        }

        view.findViewById<Button>(R.id.btn_home_clear).setOnClickListener {
            etInput.setText("")
            tvDetected.text = ""
            boxOutput.visibility = View.GONE
        }

        view.findViewById<Button>(R.id.btn_home_copy).setOnClickListener {
            val txt = tvOutput.text.toString()
            if (txt.isNotBlank()) {
                val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ÇeviriPro", txt))
                Toast.makeText(requireContext(), "Kopyalandı", Toast.LENGTH_SHORT).show()
            }
        }

        view.findViewById<Button>(R.id.btn_home_speak).setOnClickListener {
            speakTurkish(tvOutput.text.toString())
        }

        pendingIncomingText?.let {
            etInput.setText(it)
            runQuickTranslate(it)
            pendingIncomingText = null
        }

        refreshFloatingState()
    }

    override fun onResume() {
        super.onResume()
        refreshFloatingState()
    }

    fun translateIncomingText(text: String) {
        if (view == null) {
            pendingIncomingText = text
        } else {
            etInput.setText(text)
            runQuickTranslate(text)
        }
    }

    private fun refreshFloatingState() {
        if (!isAdded) return
        val canDraw = Settings.canDrawOverlays(requireContext())
        if (FloatingTranslateService.isRunning) {
            tvPermStatus.text = "● Yüzen Baloncuk şu an AKTİF — Brave veya X'e geçip 'Ç'ye dokunun!"
            tvPermStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_green))
            btnToggleFloating.text = "Yüzen Baloncuğu Durdur"
            btnToggleFloating.backgroundTintList =
                ContextCompat.getColorStateList(requireContext(), R.color.accent_red)
        } else if (!canDraw) {
            tvPermStatus.text = "⚠ İlk açılışta 'Diğer uygulamaların üzerinde göster' izni gereklidir."
            tvPermStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_amber))
            btnToggleFloating.text = "İzin Ver ve Yüzen Baloncuğu Başlat"
            btnToggleFloating.backgroundTintList =
                ContextCompat.getColorStateList(requireContext(), R.color.primary_blue)
        } else {
            tvPermStatus.text = "✓ Hazır — Başlatınca tek dokunuşla tüm ekranı çevirebilirsiniz."
            tvPermStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_sky))
            btnToggleFloating.text = "Yüzen Çeviri Baloncuğunu Başlat"
            btnToggleFloating.backgroundTintList =
                ContextCompat.getColorStateList(requireContext(), R.color.primary_blue)
        }
    }

    private fun startFloatingFlow() {
        val ctx = requireContext()
        if (!Settings.canDrawOverlays(ctx)) {
            Toast.makeText(ctx, "Lütfen ÇeviriPro için 'Üzerinde göster' iznini açıp geri dönün", Toast.LENGTH_LONG).show()
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
            startActivity(intent)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }

        launchProjectionPermission()
    }

    private fun launchProjectionPermission() {
        startActivity(Intent(requireContext(), ProjectionCaptureActivity::class.java))
    }

    private fun runQuickTranslate(raw: String) {
        val clean = raw.trim()
        if (clean.isEmpty()) return
        tvDetected.text = "Çevriliyor..."

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val res = TranslationEngine.translateDetailed(clean, settings)
                tvDetected.text = "${res.detectedLangName} → Türkçe"
                tvOutput.text = res.translated
                boxOutput.visibility = View.VISIBLE

                val sb = StringBuilder()
                if (res.transliteration.isNotBlank()) sb.append("Okunuş: ${res.transliteration}\n")
                if (res.alternatives.isNotEmpty()) sb.append("Alternatifler: ${res.alternatives.joinToString(", ")}\n")
                for (g in res.dictionary) sb.append("${g.pos}: ${g.terms.joinToString(", ")}\n")
                val extra = sb.toString().trim()
                if (extra.isNotEmpty()) {
                    tvDict.text = extra
                    tvDict.visibility = View.VISIBLE
                } else {
                    tvDict.visibility = View.GONE
                }
            } catch (e: Exception) {
                tvDetected.text = "Hata"
                Toast.makeText(requireContext(), "Çeviri hatası: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun speakTurkish(text: String) {
        if (text.isBlank()) return
        if (tts == null) {
            tts = TextToSpeech(requireContext()) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale("tr", "TR")
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "cp_home")
                }
            }
        } else {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "cp_home")
        }
    }

    override fun onDestroyView() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onDestroyView()
    }
}
