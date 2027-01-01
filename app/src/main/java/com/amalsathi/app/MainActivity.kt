package com.amalsathi.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.util.Locale

/** Shows the Amal Sathi page (assets/index.html) and gives it phone features through AmalNative. */
class MainActivity : Activity() {
    private lateinit var web: WebView

    @Volatile
    private var sheetOpen = false
    private var pendingGoto: String? = null
    private var loaded = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSay: Pair<String, String>? = null

    companion object {
        @Volatile
        private var current: WeakReference<MainActivity>? = null

        /** Installer results go back to the page's update screen. */
        fun report(state: String, msg: String, code: Int) {
            current?.get()?.js(
                "window.amalDl&&amalDl({state:${JSONObject.quote(state)},code:$code,msg:${JSONObject.quote(msg)}})"
            )
        }
    }

    fun js(code: String) {
        runOnUiThread { if (::web.isInitialized) web.evaluateJavascript(code, null) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = WeakReference(this)
        File(cacheDir, "update.apk").delete()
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

    override fun onDestroy() {
        if (current?.get() === this) current = null
        tts?.shutdown()
        tts = null
        super.onDestroy()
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

    override fun onPause() {
        tts?.stop()
        js("window.amalTts&&amalTts('done')")
        super.onPause()
    }

    // ---- reading aloud with the phone's own text-to-speech
    private fun say(text: String, lang: String) {
        val t = tts
        if (t == null) {
            pendingSay = Pair(text, lang)
            tts = TextToSpeech(this) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                val p = pendingSay
                pendingSay = null
                if (!ttsReady) {
                    tts?.shutdown()
                    tts = null
                    js("window.amalTts&&amalTts('fail')")
                } else if (p != null) {
                    say(p.first, p.second)
                }
            }
            return
        }
        if (!ttsReady) {
            pendingSay = Pair(text, lang)
            return
        }
        val want = if (lang == "ar") listOf(Locale("ar"), Locale("ar", "SA"), Locale("ar", "EG"))
        else listOf(Locale("bn", "BD"), Locale("bn", "IN"), Locale("bn"))
        if (want.none { t.setLanguage(it) >= TextToSpeech.LANG_AVAILABLE }) {
            js("window.amalTts&&amalTts('nolang')")
            return
        }
        t.setSpeechRate(0.8f)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = js("window.amalTts&&amalTts('done')")

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = js("window.amalTts&&amalTts('fail')")
        })
        val max = TextToSpeech.getMaxSpeechInputLength() - 1
        if (t.speak(text.take(max), TextToSpeech.QUEUE_FLUSH, null, "amal") == TextToSpeech.ERROR) {
            js("window.amalTts&&amalTts('fail')")
        }
    }

    // ---- approximate location, only when the button in settings is pressed
    private fun place(l: Location?) {
        js(if (l == null) "window.amalPlace&&amalPlace(null)" else "window.amalPlace&&amalPlace(${l.latitude},${l.longitude})")
    }

    @SuppressLint("MissingPermission")
    private fun findPlace() {
        val lm = getSystemService(LocationManager::class.java)
        if (lm == null) {
            place(null)
            return
        }
        try {
            val names = lm.getProviders(true)
            val last = names.mapNotNull {
                try {
                    lm.getLastKnownLocation(it)
                } catch (e: SecurityException) {
                    null
                }
            }.maxByOrNull { it.time }
            if (last != null && System.currentTimeMillis() - last.time < 6 * 3_600_000L) {
                place(last)
                return
            }
            val p = listOf("fused", LocationManager.NETWORK_PROVIDER).firstOrNull { it in names }
            if (p == null) {
                place(last)
                return
            }
            val h = Handler(Looper.getMainLooper())
            var done = false
            val l = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (done) return
                    done = true
                    lm.removeUpdates(this)
                    place(location)
                }

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit
            }
            lm.requestLocationUpdates(p, 0L, 0f, l, Looper.getMainLooper())
            h.postDelayed({
                if (!done) {
                    done = true
                    lm.removeUpdates(l)
                    place(last)
                }
            }, 15_000)
        } catch (e: Exception) {
            place(null)
        }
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
        if (requestCode == 8) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) findPlace() else place(null)
            return
        }
        refreshPage()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // The page goes back one step (sheet, sub-page, home tab); at home the app closes.
        web.evaluateJavascript("window.amalBack?amalBack():false") { r -> if (r != "true") finish() }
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

    @Suppress("DEPRECATION")
    private fun legacyCode(info: android.content.pm.PackageInfo): Long = info.versionCode.toLong()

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
        fun speak(text: String, lang: String) {
            runOnUiThread { say(text, lang) }
        }

        @JavascriptInterface
        fun hush() {
            runOnUiThread {
                pendingSay = null
                tts?.stop()
            }
        }

        @JavascriptInterface
        fun locate() {
            runOnUiThread {
                if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    findPlace()
                } else {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), 8)
                }
            }
        }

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
        fun appInfo(): String {
            val info = packageManager.getPackageInfo(packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else legacyCode(info)
            return JSONObject().put("code", code).put("name", info.versionName ?: "").toString()
        }

        /** Fetches text from the app's own repository; answers through window.amalFetched(id, ok, text). */
        @JavascriptInterface
        fun fetch(url: String, id: String) {
            Thread {
                val (ok, body) = try {
                    Pair(true, Updater.getText(url))
                } catch (e: Exception) {
                    Pair(false, e.message ?: "network")
                }
                js("window.amalFetched&&amalFetched(${JSONObject.quote(id)},$ok,${JSONObject.quote(body)})")
            }.start()
        }

        /** Downloads a new APK from the repository's releases and starts installing it. */
        @JavascriptInterface
        fun downloadUpdate(url: String) {
            if (!Updater.allowed(url)) return
            if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                runOnUiThread {
                    try {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                        )
                    } catch (e: Exception) {
                        openAppSettings()
                    }
                }
                report("perm", "", 0)
                return
            }
            Thread {
                try {
                    val apk = Updater.download(applicationContext, url) { p ->
                        js("window.amalDl&&amalDl({state:'progress',p:$p})")
                    }
                    report("install", "", 0)
                    Updater.install(applicationContext, apk)
                } catch (e: Exception) {
                    report("fail", e.message ?: "", -1)
                }
            }.start()
        }

        @JavascriptInterface
        fun openUrl(url: String) {
            if (!url.startsWith("https://") && !url.startsWith("tel:")) return
            runOnUiThread {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (e: Exception) {
                    // No app to open it.
                }
            }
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
