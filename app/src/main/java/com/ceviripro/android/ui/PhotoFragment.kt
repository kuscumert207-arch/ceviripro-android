package com.ceviripro.android.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.ceviripro.android.R
import com.ceviripro.android.data.AppSettings
import com.ceviripro.android.engine.OcrEngine
import com.ceviripro.android.overlay.ScreenTranslationOverlayView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class PhotoFragment : Fragment() {

    private lateinit var settings: AppSettings
    private lateinit var spLang: Spinner
    private lateinit var photoStage: View
    private lateinit var ivPreview: ImageView
    private lateinit var overlayView: ScreenTranslationOverlayView
    private lateinit var pbPhoto: ProgressBar
    private lateinit var photoControls: View
    private lateinit var tvMeta: TextView
    private lateinit var tvTextResult: TextView

    private var currentBitmap: Bitmap? = null
    private var lastFullTranslated: String = ""
    private var cameraPhotoUri: Uri? = null
    private var pendingSharedUri: Uri? = null

    private val galleryLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) decodeAndTranslateUri(uri)
        }

    private val cameraLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            val uri = cameraPhotoUri
            if (ok && uri != null) decodeAndTranslateUri(uri)
        }

    private val cameraPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) launchCamera()
            else Toast.makeText(requireContext(), "Kamera izni gerekli", Toast.LENGTH_SHORT).show()
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_photo, container, false)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        settings = AppSettings(requireContext())

        spLang = view.findViewById(R.id.sp_photo_lang)
        photoStage = view.findViewById(R.id.photo_stage)
        ivPreview = view.findViewById(R.id.iv_photo_preview)
        overlayView = view.findViewById(R.id.photo_overlay_view)
        pbPhoto = view.findViewById(R.id.pb_photo)
        photoControls = view.findViewById(R.id.photo_controls)
        tvMeta = view.findViewById(R.id.tv_photo_meta)
        tvTextResult = view.findViewById(R.id.tv_photo_text_result)

        val langLabels = AppSettings.OCR_LANGUAGES.map { it.label }
        spLang.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, langLabels)
        val savedIdx = AppSettings.OCR_LANGUAGES.indexOfFirst { it.code == settings.ocrLanguage }.coerceAtLeast(0)
        spLang.setSelection(savedIdx)

        view.findViewById<Button>(R.id.btn_pick_gallery).setOnClickListener {
            galleryLauncher.launch("image/*")
        }

        view.findViewById<Button>(R.id.btn_take_camera).setOnClickListener {
            if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                launchCamera()
            } else {
                cameraPermLauncher.launch(Manifest.permission.CAMERA)
            }
        }

        view.findViewById<Button>(R.id.btn_photo_retry).setOnClickListener {
            currentBitmap?.let { runOcr(it) }
        }

        view.findViewById<Button>(R.id.btn_photo_hold_orig).setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> overlayView.setOverlayVisible(false)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> overlayView.setOverlayVisible(true)
            }
            true
        }

        view.findViewById<Button>(R.id.btn_photo_copy).setOnClickListener {
            if (lastFullTranslated.isNotBlank()) {
                val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ÇeviriPro Fotoğraf", lastFullTranslated))
                Toast.makeText(requireContext(), "Türkçe metin kopyalandı", Toast.LENGTH_SHORT).show()
            }
        }

        pendingSharedUri?.let {
            decodeAndTranslateUri(it)
            pendingSharedUri = null
        }
    }

    fun loadSharedImage(uri: Uri) {
        if (view == null) pendingSharedUri = uri
        else decodeAndTranslateUri(uri)
    }

    private fun launchCamera() {
        val file = File(requireContext().cacheDir, "ceviripro_cam_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(requireContext(), "${requireContext().packageName}.fileprovider", file)
        cameraPhotoUri = uri
        cameraLauncher.launch(uri)
    }

    private fun decodeAndTranslateUri(uri: Uri) {
        photoStage.visibility = View.VISIBLE
        pbPhoto.visibility = View.VISIBLE
        overlayView.setData(emptyList())

        viewLifecycleOwner.lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) { decodeScaledBitmap(uri, 1800) }
            if (bmp == null) {
                pbPhoto.visibility = View.GONE
                Toast.makeText(requireContext(), "Fotoğraf açılamadı", Toast.LENGTH_SHORT).show()
                return@launch
            }
            currentBitmap?.recycle()
            currentBitmap = bmp
            ivPreview.setImageBitmap(bmp)
            runOcr(bmp)
        }
    }

    private fun decodeScaledBitmap(uri: Uri, maxDim: Int): Bitmap? {
        return try {
            val cr = requireContext().contentResolver
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, boundsOpts) }
            val maxOrig = maxOf(boundsOpts.outWidth, boundsOpts.outHeight).coerceAtLeast(1)
            var sample = 1
            while (maxOrig / sample > maxDim * 2) sample *= 2
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
        } catch (_: Exception) {
            null
        }
    }

    private fun runOcr(bmp: Bitmap) {
        pbPhoto.visibility = View.VISIBLE
        photoControls.visibility = View.GONE
        tvMeta.visibility = View.GONE
        tvTextResult.visibility = View.GONE
        overlayView.setData(emptyList())

        val selectedLangCode = AppSettings.OCR_LANGUAGES.getOrNull(spLang.selectedItemPosition)?.code ?: "auto"

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val res = OcrEngine.recognizeAndTranslate(bmp, settings, selectedLangCode)
                pbPhoto.visibility = View.GONE
                lastFullTranslated = res.fullTranslated
                photoControls.visibility = View.VISIBLE
                tvMeta.visibility = View.VISIBLE
                tvTextResult.visibility = View.VISIBLE

                val engineName = when (res.ocrEngineUsed) {
                    "gemini-vision" -> "Gemini AI Vision"
                    "ocrspace" -> "Bulut OCR"
                    else -> "Cihaz İçi ML Kit (Sınırsız)"
                }
                tvMeta.text = "${res.detectedLangName} → Türkçe · ${res.blocks.size} blok · $engineName"

                if (res.blocks.isEmpty()) {
                    tvTextResult.text = "Bu fotoğrafta okunabilir metin bulunamadı. Farklı alfabe ise (Japonca, Rusça, Arapça vb.) yukarıdan dili seçip '↻ Oku'ya basın."
                } else {
                    tvTextResult.text = res.fullTranslated
                    ivPreview.post {
                        val mappedBounds = computeDisplayedImageRect(ivPreview, bmp)
                        overlayView.setData(res.blocks, mappedBounds)
                    }
                }
            } catch (e: Exception) {
                pbPhoto.visibility = View.GONE
                Toast.makeText(requireContext(), "Fotoğraf çeviri hatası: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun computeDisplayedImageRect(iv: ImageView, bmp: Bitmap): RectF {
        val values = FloatArray(9)
        iv.imageMatrix.getValues(values)
        val scaleX = values[Matrix.MSCALE_X]
        val scaleY = values[Matrix.MSCALE_Y]
        val transX = values[Matrix.MTRANS_X]
        val transY = values[Matrix.MTRANS_Y]
        val w = bmp.width * scaleX
        val h = bmp.height * scaleY
        return RectF(transX, transY, transX + w, transY + h)
    }

    override fun onDestroyView() {
        currentBitmap?.recycle()
        currentBitmap = null
        super.onDestroyView()
    }
}
