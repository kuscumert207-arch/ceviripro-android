package com.ceviripro.android.overlay

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.ceviripro.android.R
import com.ceviripro.android.data.AppSettings
import com.ceviripro.android.engine.OcrEngine
import com.ceviripro.android.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * ÇeviriPro Yüzen Ekran Çevirisi Servisi (Android 14/15/16 + Samsung One UI Uyumlu)
 *
 * Brave, X, Instagram, Reddit, YouTube ve oyunlar dahil TÜM uygulamaların üzerinde çalışır:
 * - Kenarda sürüklenebilir "Ç" baloncuğu
 * - Tek dokunuşla "⚡ Ekranı Çevir" (doğrudan metinlerin üzerine Türkçe yerleştirir)
 * - "✂️ Alan Seç" ile ekrandaki herhangi bir fotoğrafı/bölgeyi kırpıp çevirir
 */
class FloatingTranslateService : Service() {

    companion object {
        const val ACTION_START = "com.ceviripro.android.ACTION_START_FLOATING"
        const val ACTION_STOP = "com.ceviripro.android.ACTION_STOP_FLOATING"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "ceviripro_floating_channel"
        private const val NOTIF_ID = 7001

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var windowManager: WindowManager
    private lateinit var settings: AppSettings

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var screenW = 1080
    private var screenH = 2340
    private var screenDpi = 420

    private val capturePending = AtomicBoolean(false)
    @Volatile
    private var onFrameCaptured: ((Bitmap) -> Unit)? = null
    @Volatile
    private var cachedFrame: Bitmap? = null

    private var bubbleRoot: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var menuExpanded = false

    private var regionView: RegionSelectView? = null
    private var resultOverlayView: View? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        settings = AppSettings(this)
        updateScreenMetrics()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        // Android 14/15/16 zorunluluğu: getMediaProjection() çağrılmadan ÖNCE startForeground çağrılmalıdır!
        startAsForeground()

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        isRunning = true
        setupMediaProjection(resultCode, resultData)
        showFloatingBubble()
        Toast.makeText(this, "ÇeviriPro Yüzen Baloncuk aktif! Brave veya herhangi bir uygulamaya geçebilirsiniz.", Toast.LENGTH_LONG).show()
        return START_STICKY
    }

    private fun startAsForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "ÇeviriPro Ekran Çevirisi",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Yüzen çeviri baloncuğu aktifken gösterilir"
        }
        nm.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, FloatingTranslateService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_browser)
            .setContentTitle("ÇeviriPro Yüzen Çeviri Aktif")
            .setContentText("Herhangi bir uygulamada 'Ç' baloncuğuna dokunarak ekranı çevirin")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Durdur", stopIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateScreenMetrics() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            screenW = bounds.width().coerceAtLeast(480)
            screenH = bounds.height().coerceAtLeast(800)
            screenDpi = resources.displayMetrics.densityDpi
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            screenW = dm.widthPixels.coerceAtLeast(480)
            screenH = dm.heightPixels.coerceAtLeast(800)
            screenDpi = dm.densityDpi
        }
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent) {
        releaseProjection()
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mgr.getMediaProjection(resultCode, data) ?: run {
            stopSelf()
            return
        }
        mediaProjection = projection

        // Android 14+ zorunlu callback kaydı (createVirtualDisplay'den önce!)
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post { stopSelf() }
            }
        }, mainHandler)

        val reader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                if (capturePending.compareAndSet(true, false)) {
                    val bmp = imageToBitmap(img)
                    cachedFrame?.recycle()
                    cachedFrame = bmp.copy(Bitmap.Config.ARGB_8888, false)
                    val cb = onFrameCaptured
                    onFrameCaptured = null
                    mainHandler.post { cb?.invoke(bmp) }
                }
            } catch (_: Exception) {
            } finally {
                img.close()
            }
        }, mainHandler)
        imageReader = reader

        virtualDisplay = projection.createVirtualDisplay(
            "CeviriProScreen",
            screenW,
            screenH,
            screenDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler
        )
    }

    private fun imageToBitmap(image: android.media.Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * screenW
        val fullBmp = Bitmap.createBitmap(
            screenW + rowPadding / pixelStride,
            screenH,
            Bitmap.Config.ARGB_8888
        )
        fullBmp.copyPixelsFromBuffer(buffer)
        return if (rowPadding == 0) {
            fullBmp
        } else {
            val cropped = Bitmap.createBitmap(fullBmp, 0, 0, screenW, screenH)
            fullBmp.recycle()
            cropped
        }
    }

    private fun requestFreshScreenshot(onReady: (Bitmap?) -> Unit) {
        // Baloncuğu geçici gizle (temiz ekran görüntüsü için!)
        bubbleRoot?.visibility = View.INVISIBLE
        menuExpanded = false
        bubbleRoot?.findViewById<View>(R.id.bubble_menu)?.visibility = View.GONE

        mainHandler.postDelayed({
            var delivered = false
            onFrameCaptured = { bmp ->
                if (!delivered) {
                    delivered = true
                    bubbleRoot?.visibility = View.VISIBLE
                    onReady(bmp)
                }
            }
            capturePending.set(true)

            // Ekran tamamen statikse (yeni frame gelmezse) 1px görünmez dokunuşla SurfaceFlinger'ı uyandır
            bubbleRoot?.invalidate()

            // 320ms içinde yeni frame gelmezse mevcut son frame'i veya acquireLatestImage'i kullan
            mainHandler.postDelayed({
                if (!delivered) {
                    delivered = true
                    capturePending.set(false)
                    onFrameCaptured = null
                    val latest = try {
                        imageReader?.acquireLatestImage()?.use { imageToBitmap(it) }
                    } catch (_: Exception) {
                        null
                    }
                    val fallback = latest ?: cachedFrame?.copy(Bitmap.Config.ARGB_8888, false)
                    bubbleRoot?.visibility = View.VISIBLE
                    onReady(fallback)
                }
            }, 340)
        }, 95)
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun showFloatingBubble() {
        if (bubbleRoot != null) return
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_bubble, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = screenH / 3
        }

        val btnBubble = view.findViewById<TextView>(R.id.btn_bubble)
        val menu = view.findViewById<LinearLayout>(R.id.bubble_menu)

        var downX = 0f
        var downY = 0f
        var initX = 0
        var initY = 0
        var moved = false

        btnBubble.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    initX = params.x
                    initY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    params.x = (initX + dx).coerceIn(0, screenW - 140)
                    params.y = (initY + dy).coerceIn(80, screenH - 220)
                    windowManager.updateViewLayout(view, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        menuExpanded = !menuExpanded
                        menu.visibility = if (menuExpanded) View.VISIBLE else View.GONE
                    } else {
                        // Ekran kenarına mıknatıs gibi yasla
                        params.x = if (params.x + 70 < screenW / 2) 18 else (screenW - 160).coerceAtLeast(18)
                        windowManager.updateViewLayout(view, params)
                    }
                    true
                }
                else -> false
            }
        }

        view.findViewById<View>(R.id.btn_menu_full).setOnClickListener {
            menuExpanded = false
            menu.visibility = View.GONE
            translateFullScreen()
        }

        view.findViewById<View>(R.id.btn_menu_region).setOnClickListener {
            menuExpanded = false
            menu.visibility = View.GONE
            openRegionSelector()
        }

        view.findViewById<View>(R.id.btn_menu_stop).setOnClickListener {
            stopSelf()
        }

        windowManager.addView(view, params)
        bubbleRoot = view
        bubbleParams = params
    }

    private fun translateFullScreen() {
        removeResultOverlay()
        requestFreshScreenshot { bmp ->
            if (bmp == null) {
                Toast.makeText(this, "Ekran görüntüsü alınamadı, lütfen tekrar dokunun", Toast.LENGTH_SHORT).show()
                return@requestFreshScreenshot
            }
            runOcrAndShowOverlay(bmp, null)
        }
    }

    private fun openRegionSelector() {
        removeResultOverlay()
        removeRegionSelector()
        bubbleRoot?.visibility = View.INVISIBLE

        val selector = RegionSelectView(
            context = this,
            onRegionSelected = { rect ->
                removeRegionSelector()
                requestFreshScreenshot { fullBmp ->
                    if (fullBmp == null) {
                        Toast.makeText(this, "Ekran görüntüsü alınamadı", Toast.LENGTH_SHORT).show()
                        return@requestFreshScreenshot
                    }
                    val safeLeft = rect.left.coerceIn(0, fullBmp.width - 2)
                    val safeTop = rect.top.coerceIn(0, fullBmp.height - 2)
                    val safeW = rect.width().coerceIn(2, fullBmp.width - safeLeft)
                    val safeH = rect.height().coerceIn(2, fullBmp.height - safeTop)
                    val cropped = Bitmap.createBitmap(fullBmp, safeLeft, safeTop, safeW, safeH)
                    fullBmp.recycle()
                    runOcrAndShowOverlay(cropped, RectF(safeLeft.toFloat(), safeTop.toFloat(), (safeLeft + safeW).toFloat(), (safeTop + safeH).toFloat()))
                }
            },
            onCancel = {
                removeRegionSelector()
                bubbleRoot?.visibility = View.VISIBLE
            }
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        windowManager.addView(selector, params)
        regionView = selector
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun runOcrAndShowOverlay(bitmap: Bitmap, targetBounds: RectF?) {
        val overlay = LayoutInflater.from(this).inflate(R.layout.overlay_screen_result, null)
        val canvasView = overlay.findViewById<ScreenTranslationOverlayView>(R.id.overlay_canvas)
        val loadingPill = overlay.findViewById<View>(R.id.overlay_loading_pill)
        val topBar = overlay.findViewById<View>(R.id.overlay_top_bar)
        val tvStatus = overlay.findViewById<TextView>(R.id.tv_overlay_status)
        val btnHold = overlay.findViewById<View>(R.id.btn_overlay_hold_orig)
        val btnCopy = overlay.findViewById<View>(R.id.btn_overlay_copy)
        val btnClose = overlay.findViewById<View>(R.id.btn_overlay_close)

        topBar.visibility = View.GONE
        loadingPill.visibility = View.VISIBLE

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        windowManager.addView(overlay, params)
        resultOverlayView = overlay

        var fullTranslatedText = ""

        btnClose.setOnClickListener { removeResultOverlay() }
        canvasView.setOnClickListener { removeResultOverlay() }

        btnHold.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> canvasView.setOverlayVisible(false)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> canvasView.setOverlayVisible(true)
            }
            true
        }

        btnCopy.setOnClickListener {
            if (fullTranslatedText.isNotBlank()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ÇeviriPro", fullTranslatedText))
                Toast.makeText(this, "Türkçe çeviri kopyalandı", Toast.LENGTH_SHORT).show()
            }
        }

        scope.launch {
            try {
                val res = OcrEngine.recognizeAndTranslate(bitmap, settings)
                withContext(Dispatchers.Main) {
                    if (resultOverlayView != overlay) return@withContext
                    loadingPill.visibility = View.GONE
                    topBar.visibility = View.VISIBLE
                    fullTranslatedText = res.fullTranslated
                    if (res.blocks.isEmpty()) {
                        tvStatus.text = "Metin bulunamadı"
                        Toast.makeText(this@FloatingTranslateService, "Ekranda çevrilecek yabancı metin bulunamadı", Toast.LENGTH_SHORT).show()
                    } else {
                        tvStatus.text = "${res.detectedLangName} → TR (${res.blocks.size})"
                        canvasView.setData(res.blocks, targetBounds)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    removeResultOverlay()
                    Toast.makeText(this@FloatingTranslateService, "Çeviri hatası: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun removeRegionSelector() {
        regionView?.let {
            runCatching { windowManager.removeView(it) }
            regionView = null
        }
    }

    private fun removeResultOverlay() {
        resultOverlayView?.let {
            runCatching { windowManager.removeView(it) }
            resultOverlayView = null
        }
    }

    private fun releaseProjection() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.stop()
        mediaProjection = null
        cachedFrame?.recycle()
        cachedFrame = null
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        scope.cancel()
        removeRegionSelector()
        removeResultOverlay()
        bubbleRoot?.let {
            runCatching { windowManager.removeView(it) }
            bubbleRoot = null
        }
        releaseProjection()
    }
}
