package com.ceviripro.android.overlay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * Android 14/15/16 MediaProjection (ekran görüntüsü okuma) iznini kullanıcıdan tek adımda alır
 * ve Yüzen Çeviri Servisini güvenli şekilde başlatır.
 */
class ProjectionCaptureActivity : AppCompatActivity() {

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                val svcIntent = Intent(this, FloatingTranslateService::class.java).apply {
                    action = FloatingTranslateService.ACTION_START
                    putExtra(FloatingTranslateService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(FloatingTranslateService.EXTRA_RESULT_DATA, result.data)
                }
                ContextCompat.startForegroundService(this, svcIntent)
            } else {
                Toast.makeText(this, "Ekran çevirisi izni iptal edildi", Toast.LENGTH_SHORT).show()
            }
            finish()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mgr.createScreenCaptureIntent())
    }
}
