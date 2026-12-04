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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * ÇeviriPro Yüzen Ekran Çevirisi Servisi (v1.1.0 — Samsung One UI / Android 15-16 Optimize)
 *
 * - Tek dokunuşla (Ç) ANINDA taze ekran görüntüsü alır (eski kare bug'ı yok!)
 * - Display cutout (kamera deliği) hizalaması ile 0 piksel kayma
 * - Arka plan rengine birebir uyumlu çerçevesiz Türkçe yerleştirme
 * - Uzun basma (Ç) ile menü: ✂️ Alan Seç / ✕ Kapat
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

    private var bubbleRoot: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var menuExpanded = false

    private var pulseView: View? = null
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
        Toast.makeText(
            this,
            "Aktif! 'Ç'ye tek dokunuş = Ekranı Çevir · Uzun basış = Alan Seç / Kapat",
            Toast.LENGTH_LONG
        ).show()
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
            .setContentText("'Ç'ye tek dokunun: Anında ekran çevirisi · Uzun basın: Alan seç")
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

    /**
     * Samsung S25 FE dahil statik ekranlarda bile %100 TAZE, anlık kare yakalar (ASLA eski kare kullanmaz!).
     * 1) Eski kuyruk karesini temizler
     * 2) capturePending'i ÖNCE açar
     * 3) Baloncuğu gizleyip 1x1 şeffaf yüzey darbesi (pulse) göndererek SurfaceFlinger'dan anlık yeni kare tetikler (~25ms!)
     */
    private fun requestFreshScreenshot(onReady: (Bitmap?) -> Unit) {
        menuExpanded = false
        bubbleRoot?.findViewById<View>(R.id.bubble_menu)?.visibility = View.GONE
        bubbleRoot?.visibility = View.INVISIBLE

        // Baloncuğun ekrandan silinmesi için 45ms bekle, sonra eski kuyruğu boşaltıp TAZE kareyi tetikle!
        mainHandler.postDelayed({
            try {
                imageReader?.acquireLatestImage()?.close()
            } catch (_: Exception) {}

            var delivered = false
            onFrameCaptured = { bmp ->
                if (!delivered) {
                    delivered = true
                    removePulseView()
                    bubbleRoot?.visibility = View.VISIBLE
                    onReady(bmp)
                }
            }

            capturePending.set(true)
            triggerCompositorPulse()

            // Güvenlik zaman aşımı (500ms)
            mainHandler.postDelayed({
                if (!delivered) {
                    delivered = true
                    capturePending.set(false)
                    onFrameCaptured = null
                    removePulseView()
                    val latest = try {
                        imageReader?.acquireLatestImage()?.use { imageToBitmap(it) }
                    } catch (_: Exception) {
                        null
                    }
                    bubbleRoot?.visibility = View.VISIBLE
                    onReady(latest)
                }
            }, 500)
        }, 45)
    }

    /**
     * Ekran tamamen hareketsizken bile Android SurfaceFlinger'ın anında 1 yeni kare üretmesini sağlar.
     */
    private fun triggerCompositorPulse() {
        removePulseView()
        try {
            val pv = View(this).apply {
                setBackgroundColor(0x01000000) // İnsan gözüyle görünmez %0.4 alfa 1x1 piksel
            }
            val p = WindowManager.LayoutParams(
                2, 2,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }
            windowManager.addView(pv, p)
            pulseView = pv
            mainHandler.postDelayed({ removePulseView() }, 60)
        } catch (_: Exception) {}
    }

    private fun removePulseView() {
        pulseView?.let {
            runCatching { windowManager.removeView(it) }
            pulseView = null
        }
    }

    private fun buildFullscreenOverlayParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            // KRİTİK: Samsung S25 FE kamera deliği / durum çubuğu kaymasını sıfırlar (0px hizalama!)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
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
            x = 18
            y = screenH / 2
        }

        val btnBubble = view.findViewById<TextView>(R.id.btn_bubble)
        val menu = view.findViewById<LinearLayout>(R.id.bubble_menu)

        var downX = 0f
        var downY = 0f
        var initX = 0
        var initY = 0
        var moved = false
        var longPressTriggered = false
        val longPressRunnable = Runnable {
            if (!moved) {
                longPressTriggered = true
                menuExpanded = !menuExpanded
                menu.visibility = if (menuExpanded) View.VISIBLE else View.GONE
            }
        }

        btnBubble.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    initX = params.x
                    initY = params.y
                    moved = false
                    longPressTriggered = false
                    mainHandler.postDelayed(longPressRunnable, 360)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (abs(dx) > 12 || abs(dy) > 12) {
                        moved = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    params.x = (initX + dx).coerceIn(0, screenW - 140)
                    params.y = (initY + dy).coerceIn(80, screenH - 220)
                    windowManager.updateViewLayout(view, params)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (!moved && !longPressTriggered && ev.actionMasked == MotionEvent.ACTION_UP) {
                        if (menuExpanded) {
                            menuExpanded = false
                            menu.visibility = View.GONE
                        } else if (resultOverlayView != null) {
                            // Çeviri zaten ekrandaysa tek dokunuşla kapat!
                            removeResultOverlay()
                        } else {
                            // TEK DOKUNUŞLA ANINDA EKRANI ÇEVİR!
                            translateFullScreen()
                        }
                    } else if (moved) {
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
            runOcrAndShowOverlay(bmp, null, isFullScreen = true)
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
                    runOcrAndShowOverlay(
                        cropped,
                        RectF(safeLeft.toFloat(), safeTop.toFloat(), (safeLeft + safeW).toFloat(), (safeTop + safeH).toFloat()),
                        isFullScreen = false
                    )
                }
            },
            onCancel = {
                removeRegionSelector()
                bubbleRoot?.visibility = View.VISIBLE
            }
        )

        windowManager.addView(selector, buildFullscreenOverlayParams())
        regionView = selector
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun runOcrAndShowOverlay(bitmap: Bitmap, targetBounds: RectF?, isFullScreen: Boolean) {
        val overlay = LayoutInflater.from(this).inflate(R.layout.overlay_screen_result, null)
        val canvasView = overlay.findViewById<ScreenTranslationOverlayView>(R.id.overlay_canvas)
        val loadingPill = overlay.findViewById<View>(R.id.overlay_loading_pill)
        val topBar = overlay.findViewById<View>(R.id.overlay_top_bar)
        val tvStatus = overlay.findViewById<TextView>(R.id.tv_overlay_status)
        val btnRegion = overlay.findViewById<View>(R.id.btn_overlay_region)
        val btnHold = overlay.findViewById<View>(R.id.btn_overlay_hold_orig)
        val btnCopy = overlay.findViewById<View>(R.id.btn_overlay_copy)
        val btnClose = overlay.findViewById<View>(R.id.btn_overlay_close)

        topBar.visibility = View.GONE
        loadingPill.visibility = View.VISIBLE

        windowManager.addView(overlay, buildFullscreenOverlayParams())
        resultOverlayView = overlay

        var fullTranslatedText = ""

        btnClose.setOnClickListener { removeResultOverlay() }
        canvasView.setOnClickListener { removeResultOverlay() }
        btnRegion.setOnClickListener { openRegionSelector() }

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
                val res = OcrEngine.recognizeAndTranslate(
                    bitmap = bitmap,
                    settings = settings,
                    isFullScreenCapture = isFullScreen
                )
                withContext(Dispatchers.Main) {
                    if (resultOverlayView != overlay) return@withContext
                    loadingPill.visibility = View.GONE
                    topBar.visibility = View.VISIBLE
                    fullTranslatedText = res.fullTranslated
                    if (res.blocks.isEmpty()) {
                        tvStatus.text = "Yabancı metin yok"
                        Toast.makeText(this@FloatingTranslateService, "Ekranda çevrilecek yabancı metin bulunamadı", Toast.LENGTH_SHORT).show()
                    } else {
                        tvStatus.text = "${res.detectedLangName} → TR"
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
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        scope.cancel()
        removePulseView()
        removeRegionSelector()
        removeResultOverlay()
        bubbleRoot?.let {
            runCatching { windowManager.removeView(it) }
            bubbleRoot = null
        }
        releaseProjection()
    }
}
