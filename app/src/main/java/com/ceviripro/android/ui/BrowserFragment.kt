package com.ceviripro.android.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.ceviripro.android.R
import com.ceviripro.android.data.AppSettings
import com.ceviripro.android.engine.BatchItem
import com.ceviripro.android.engine.TranslationEngine
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class BrowserFragment : Fragment() {

    private lateinit var settings: AppSettings
    private lateinit var webView: WebView
    private lateinit var etUrl: EditText
    private lateinit var pbWeb: ProgressBar
    private lateinit var btnTranslate: Button
    private lateinit var btnMode: Button

    private var domEngineJs: String = ""
    private var translateActive = false
    private var bilingualMode = false
    private var autoTranslateOnFinish = false
    private var pendingUrl: String? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_browser, container, false)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        settings = AppSettings(requireContext())
        bilingualMode = settings.displayMode == "bilingual"

        domEngineJs = requireContext().assets.open("ceviri_dom_engine.js").bufferedReader().use { it.readText() }

        webView = view.findViewById(R.id.web_view)
        etUrl = view.findViewById(R.id.et_url)
        pbWeb = view.findViewById(R.id.pb_web)
        btnTranslate = view.findViewById(R.id.btn_web_translate)
        btnMode = view.findViewById(R.id.btn_web_mode)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
        }

        webView.addJavascriptInterface(CeviriJsBridge(), "CeviriAndroidBridge")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                pbWeb.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                pbWeb.progress = newProgress
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(v: WebView?, url: String?) {
                if (!url.isNullOrBlank()) etUrl.setText(url)
                translateActive = false
                updateTranslateBtn()
                injectDomEngine {
                    if (autoTranslateOnFinish) {
                        autoTranslateOnFinish = false
                        toggleTranslate()
                    }
                }
            }
        }

        etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                navigateTo(etUrl.text.toString())
                true
            } else false
        }

        view.findViewById<View>(R.id.btn_web_back).setOnClickListener {
            if (webView.canGoBack()) webView.goBack()
        }

        view.findViewById<View>(R.id.btn_web_reload).setOnClickListener {
            webView.reload()
        }

        btnTranslate.setOnClickListener { toggleTranslate() }

        btnMode.setOnClickListener {
            bilingualMode = !bilingualMode
            val modeStr = if (bilingualMode) "bilingual" else "replace"
            settings.displayMode = modeStr
            updateModeBtn()
            webView.evaluateJavascript("window.__CeviriMobileDOM && window.__CeviriMobileDOM.setMode('$modeStr');", null)
        }

        updateModeBtn()
        updateTranslateBtn()

        val initialUrl = pendingUrl ?: "https://en.wikipedia.org/wiki/Main_Page"
        pendingUrl = null
        webView.loadUrl(initialUrl)
    }

    fun openUrlAndTranslate(url: String) {
        autoTranslateOnFinish = true
        if (view == null) {
            pendingUrl = url
        } else {
            etUrl.setText(url)
            webView.loadUrl(url)
        }
    }

    fun handleBack(): Boolean {
        return if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
            true
        } else false
    }

    private fun navigateTo(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val url = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${java.net.URLEncoder.encode(trimmed, "UTF-8")}"
        }
        webView.loadUrl(url)
    }

    private fun injectDomEngine(onDone: () -> Unit = {}) {
        webView.evaluateJavascript(domEngineJs) { onDone() }
    }

    private fun toggleTranslate() {
        val modeStr = if (bilingualMode) "bilingual" else "replace"
        injectDomEngine {
            webView.evaluateJavascript("window.__CeviriMobileDOM && window.__CeviriMobileDOM.start('$modeStr');") { res ->
                translateActive = res == "true"
                updateTranslateBtn()
            }
        }
    }

    private fun updateTranslateBtn() {
        if (!isAdded) return
        if (translateActive) {
            btnTranslate.text = "✓ Orijinal Sayfaya Dön"
            btnTranslate.backgroundTintList =
                ContextCompat.getColorStateList(requireContext(), R.color.accent_green)
        } else {
            btnTranslate.text = "✨ Sayfayı Türkçeye Çevir"
            btnTranslate.backgroundTintList =
                ContextCompat.getColorStateList(requireContext(), R.color.primary_blue)
        }
    }

    private fun updateModeBtn() {
        btnMode.text = if (bilingualMode) "Tam Mod" else "Çift Dilli"
    }

    inner class CeviriJsBridge {
        @JavascriptInterface
        fun translateBatch(reqId: Int, itemsJson: String) {
            lifecycleScope.launch {
                try {
                    val arr = JSONArray(itemsJson)
                    val items = buildList {
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            add(BatchItem(obj.optString("text"), obj.optBoolean("isHtml", false)))
                        }
                    }
                    val results = TranslationEngine.translateBatch(items, settings)
                    val outArr = JSONArray()
                    for (r in results) {
                        outArr.put(JSONObject().apply {
                            put("translated", r.translated)
                            put("detectedLang", r.detectedLang)
                            put("skipped", r.skipped)
                        })
                    }
                    val quoted = JSONObject.quote(outArr.toString())
                    webView.post {
                        webView.evaluateJavascript("window.__CeviriNativeCallback($reqId, true, $quoted, '');", null)
                    }
                } catch (e: Exception) {
                    val errQuoted = JSONObject.quote(e.message ?: "Çeviri hatası")
                    webView.post {
                        webView.evaluateJavascript("window.__CeviriNativeCallback($reqId, false, '[]', $errQuoted);", null)
                    }
                }
            }
        }
    }
}
