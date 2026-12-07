package com.amalsathi.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Online updates. Only the app's own GitHub repository is ever contacted:
 *  - text (update data, latest release info) for the page, and
 *  - the new APK, which is handed to Android's installer.
 */
object Updater {
    private const val REPO = "iamlukman8/AmalSathi"
    private val ALLOWED = listOf(
        "https://raw.githubusercontent.com/$REPO/",
        "https://api.github.com/repos/$REPO/",
        "https://github.com/$REPO/"
    )

    fun allowed(url: String) = ALLOWED.any { url.startsWith(it, ignoreCase = true) }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "AmalSathi-App")
        c.setRequestProperty("Cache-Control", "no-cache")
        return c
    }

    /** Small text download (max 2 MB). Throws on any failure. */
    fun getText(url: String): String {
        if (!allowed(url)) throw IllegalArgumentException("blocked url")
        val c = open(url)
        try {
            val code = c.responseCode
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            val bytes = c.inputStream.use { it.readBytes() }
            if (bytes.size > 2_000_000) throw RuntimeException("too large")
            return String(bytes, Charsets.UTF_8)
        } finally {
            c.disconnect()
        }
    }

    /** Downloads the APK into the app's cache, reporting progress 0..100. */
    fun download(ctx: Context, url: String, progress: (Int) -> Unit): File {
        if (!allowed(url)) throw IllegalArgumentException("blocked url")
        val f = File(ctx.cacheDir, "update.apk")
        val c = open(url)
        try {
            val code = c.responseCode
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            val total = c.contentLengthLong
            var done = 0L
            var last = -1
            c.inputStream.use { inp ->
                f.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val p = (done * 100 / total).toInt()
                            if (p != last) {
                                last = p
                                progress(p)
                            }
                        }
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        return f
    }

    /** Hands the APK to Android's installer; the result arrives in InstallReceiver. */
    fun install(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val sid = pi.createSession(params)
        val session = pi.openSession(sid)
        try {
            session.openWrite("amal.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = if (Build.VERSION.SDK_INT >= 31) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val cb = PendingIntent.getBroadcast(ctx, 77, Intent(ctx, InstallReceiver::class.java), flags)
            session.commit(cb.intentSender)
        } finally {
            session.close()
        }
    }
}

/** Receives the installer's answer: asks the user to confirm, or reports success / failure to the page. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = confirmIntent(intent)
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        ctx.startActivity(confirm)
                    } catch (e: Exception) {
                        MainActivity.report("fail", e.message ?: "", status)
                        return
                    }
                }
                MainActivity.report("confirm", "", status)
            }
            PackageInstaller.STATUS_SUCCESS -> MainActivity.report("done", "", status)
            else -> MainActivity.report(
                "fail",
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "",
                status
            )
        }
    }

    private fun confirmIntent(i: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        else legacyIntent(i)

    @Suppress("DEPRECATION")
    private fun legacyIntent(i: Intent): Intent? = i.getParcelableExtra(Intent.EXTRA_INTENT)
}
