package com.ceviripro.android.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.ceviripro.android.R
import com.google.android.material.bottomnavigation.BottomNavigationView

class MainActivity : AppCompatActivity() {

    private lateinit var bottomNav: BottomNavigationView

    private val homeFragment = HomeFragment()
    private val browserFragment = BrowserFragment()
    private val photoFragment = PhotoFragment()
    private val settingsFragment = SettingsFragment()
    private var activeFragment: Fragment = homeFragment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bottomNav = findViewById(R.id.bottom_nav)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .add(R.id.fragment_container, settingsFragment, "settings").hide(settingsFragment)
                .add(R.id.fragment_container, photoFragment, "photo").hide(photoFragment)
                .add(R.id.fragment_container, browserFragment, "browser").hide(browserFragment)
                .add(R.id.fragment_container, homeFragment, "home")
                .commit()
        }

        bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> switchTo(homeFragment)
                R.id.nav_browser -> switchTo(browserFragment)
                R.id.nav_photo -> switchTo(photoFragment)
                R.id.nav_settings -> switchTo(settingsFragment)
            }
            true
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (activeFragment === browserFragment && browserFragment.handleBack()) {
                    return
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun switchTo(target: Fragment) {
        if (target === activeFragment) return
        supportFragmentManager.beginTransaction()
            .hide(activeFragment)
            .show(target)
            .commit()
        activeFragment = target
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val mime = intent.type ?: return

        if (mime.startsWith("image/")) {
            val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (uri != null) {
                bottomNav.selectedItemId = R.id.nav_photo
                switchTo(photoFragment)
                photoFragment.loadSharedImage(uri)
            }
        } else if (mime == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim() ?: return
            val urlMatch = Regex("https?://\\S+").find(sharedText)?.value
            if (urlMatch != null) {
                // Brave veya başka uygulamadan paylaşılan web sayfasını doğrudan Tam Sayfa Çevirili Tarayıcıda aç!
                bottomNav.selectedItemId = R.id.nav_browser
                switchTo(browserFragment)
                browserFragment.openUrlAndTranslate(urlMatch)
            } else {
                bottomNav.selectedItemId = R.id.nav_home
                switchTo(homeFragment)
                homeFragment.translateIncomingText(sharedText)
            }
        }
    }
}
