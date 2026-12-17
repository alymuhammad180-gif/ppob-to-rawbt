package com.kedailampung.pos

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val prefsName = "pos_webview_prefs"
    private val keyServerUrl = "server_url"
    private val defaultServerUrl = "http://192.168.100.38:5000"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        webView = WebView(this)
        setContentView(webView)

        setupWebView()
        webView.loadUrl(getSavedServerUrl())
    }

    private fun getSavedServerUrl(): String {
        val prefs = getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val saved = prefs.getString(keyServerUrl, defaultServerUrl)?.trim().orEmpty()
        return if (saved.isBlank()) defaultServerUrl else normalizeUrl(saved)
    }

    private fun saveServerUrl(rawUrl: String): String {
        val normalized = normalizeUrl(rawUrl)
        getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit()
            .putString(keyServerUrl, normalized)
            .apply()
        return normalized
    }

    private fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        webView.addJavascriptInterface(RawBtBridge(), "AndroidRawBT")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                return handleCustomScheme(url)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url.isNullOrBlank()) return false
                return handleCustomScheme(url)
            }
        }
    }

    private fun handleCustomScheme(url: String): Boolean {
        return when {
            url.startsWith("rawbt:", ignoreCase = true) -> {
                openRawBtIntent(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                true
            }
            url.startsWith("intent:", ignoreCase = true) -> {
                try {
                    val intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                    openRawBtIntent(intent)
                } catch (e: Exception) {
                    Toast.makeText(this, "Intent tidak valid: ${e.message}", Toast.LENGTH_SHORT).show()
                }
                true
            }
            else -> false
        }
    }

    private fun openRawBtIntent(intent: Intent) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "RawBT belum terpasang", Toast.LENGTH_SHORT).show()
        }
    }

    fun showServerUrlDialog() {
        val input = EditText(this).apply {
            setText(getSavedServerUrl())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSelection(text.length)
        }

        AlertDialog.Builder(this)
            .setTitle("Alamat Server POS (:5000)")
            .setMessage("Contoh: http://192.168.1.10:5000")
            .setView(input)
            .setPositiveButton("Simpan & Muat") { _, _ ->
                val newUrl = saveServerUrl(input.text.toString())
                webView.loadUrl(newUrl)
            }
            .setNeutralButton("Muat Ulang") { _, _ ->
                webView.reload()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            showServerUrlDialog()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    inner class RawBtBridge {
        @JavascriptInterface
        fun printBase64(base64Data: String) {
            runOnUiThread {
                val cleanBase64 = base64Data.removePrefix("rawbt:base64,")
                val uri = Uri.parse("rawbt:base64,$cleanBase64")
                openRawBtIntent(Intent(Intent.ACTION_VIEW, uri))
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }
}
