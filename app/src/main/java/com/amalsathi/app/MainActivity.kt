package com.amalsathi.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

/** Shows the Amal Sathi page (assets/index.html) and gives it phone features through AmalNative. */
class MainActivity : Activity() {
    private lateinit var web: WebView

    @Volatile
    private var sheetOpen = false
    private var pendingGoto: String? = null
    private var loaded = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Reminders.ensureChannel(this)

        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#060A1C"))
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.settings.allowFileAccess = true
        web.addJavascriptInterface(Bridge(), "AmalNative")
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (u.scheme == "file") return false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, u))
                } catch (e: Exception) {
                    // No app to open the link.
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                loaded = true
                pendingGoto?.let { goto(it) }
                pendingGoto = null
            }
        }
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")

        handle(intent)
        askNotifFirstTime()
        Reminders.scheduleAll(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent?) {
        val g = i?.getStringExtra("goto") ?: return
        i.removeExtra("goto")
        if (loaded) goto(g) else pendingGoto = g
    }

    private fun goto(slot: String) {
        val safe = slot.filter { it.isLetter() }
        web.evaluateJavascript("window.amalGoto&&amalGoto('$safe')", null)
    }

    private fun refreshPage() {
        if (loaded) web.evaluateJavascript("window.amalResume&&amalResume()", null)
    }

    override fun onResume() {
        super.onResume()
        refreshPage()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshPage()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (sheetOpen) {
            sheetOpen = false
            web.evaluateJavascript("window.amalCloseSheet&&amalCloseSheet()", null)
        } else {
            super.onBackPressed()
        }
    }

    private fun askNotifFirstTime() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val p = getSharedPreferences("amal", Context.MODE_PRIVATE)
        if (p.getBoolean("askedNotif", false)) return
        p.edit().putBoolean("askedNotif", true).apply()
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
    }

    private fun openNotifSettings() {
        val i = if (Build.VERSION.SDK_INT >= 26) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        }
        try {
            startActivity(i)
        } catch (e: Exception) {
            openAppSettings()
        }
    }

    private fun openAppSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            // Nothing else to try.
        }
    }

    /** Called from the page's JavaScript as window.AmalNative. */
    inner class Bridge {
        @JavascriptInterface
        fun sync(json: String) {
            Reminders.save(applicationContext, json)
        }

        @JavascriptInterface
        fun test() {
            Reminders.notify(applicationContext, "test")
        }

        @JavascriptInterface
        fun status(): String = JSONObject()
            .put("notif", Reminders.canNotify(applicationContext))
            .put("exact", Reminders.canExact(applicationContext))
            .toString()

        @JavascriptInterface
        fun setSheet(open: Boolean) {
            sheetOpen = open
        }

        @JavascriptInterface
        fun askNotif() {
            runOnUiThread {
                val p = getSharedPreferences("amal", Context.MODE_PRIVATE)
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                    p.getInt("notifAsks", 0) < 1
                ) {
                    p.edit().putInt("notifAsks", 1).apply()
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
                } else {
                    openNotifSettings()
                }
            }
        }

        @JavascriptInterface
        fun openExact() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= 31) {
                    try {
                        startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
                    } catch (e: Exception) {
                        openAppSettings()
                    }
                }
            }
        }

        @JavascriptInterface
        fun openApp() {
            runOnUiThread { openAppSettings() }
        }

        @JavascriptInterface
        fun vib(pattern: String) {
            val parts = pattern.split(",").mapNotNull { it.trim().toLongOrNull() }
            if (parts.isEmpty()) return
            val wave = (listOf(0L) + parts).toLongArray()
            @Suppress("DEPRECATION")
            val v = getSystemService(Vibrator::class.java) ?: return
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createWaveform(wave, -1))
            } else {
                v.vibrate(wave, -1)
            }
        }
    }
}
