package com.amalsathi.app

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.roundToLong

/**
 * Real phone reminders. The page sends its settings (city + reminder times) with sync();
 * we keep them and always schedule the next ring of each reminder with AlarmManager.
 * After every ring, and after a reboot or update, the next ring is scheduled again,
 * with that day's prayer times worked out fresh.
 */
object Reminders {
    const val CH = "amal_reminders_v1"
    const val CH_PRAYER = "amal_prayer_v1"

    // New ids go at the end: the position is part of each alarm's request code.
    val IDS = listOf("morning", "salah", "evening", "sleep", "daily", "prayer")
    private val PRAYERS = linkedMapOf(
        "fajr" to "ফজরের", "dhuhr" to "যোহরের", "asr" to "আসরের", "maghrib" to "মাগরিবের", "isha" to "এশার"
    )

    private const val DEF = """{"lat":23.8103,"lng":90.4125,"rem":{"morning":{"on":true,"base":"fajr","off":15},"salah":{"on":false,"off":10},"evening":{"on":true,"base":"maghrib","off":10},"sleep":{"on":true,"at":"22:30"},"daily":{"on":false,"at":"14:00"}}}"""

    private val TEXT = mapOf(
        "morning" to Pair("সকালের আমলের সময় হয়েছে", "ফজরের পরের দোয়াগুলো পড়ে নিন। খুলতে চাপুন।"),
        "salah" to Pair("নামাজের পরের যিকির", "ইস্তিগফার, তাসবিহ ও আয়াতুল কুরসি পড়ে নিন। খুলতে চাপুন।"),
        "prayer" to Pair("নামাজের সময় হয়েছে", "স্থানীয় মসজিদের সময় মেনে নামাজ পড়ুন।"),
        "evening" to Pair("সন্ধ্যার আমলের সময় হয়েছে", "সন্ধ্যার দোয়াগুলো পড়ে নিন। খুলতে চাপুন।"),
        "sleep" to Pair("ঘুমের আগের আমল", "আয়াতুল কুরসি, তিন কুল ও ঘুমের দোয়া পড়ে নিন। খুলতে চাপুন।"),
        "daily" to Pair("আজকের জিকির", "ইস্তেগফার, দরুদ ও জিকির পূর্ণ করুন।"),
        "test" to Pair("পরীক্ষা: রিমাইন্ডার কাজ করছে", "নির্দিষ্ট সময়ে এভাবেই মনে করিয়ে দেওয়া হবে।")
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("amal", Context.MODE_PRIVATE)

    private fun cfg(ctx: Context): JSONObject =
        try {
            JSONObject(prefs(ctx).getString("cfg", null) ?: DEF)
        } catch (e: Exception) {
            JSONObject(DEF)
        }

    fun save(ctx: Context, json: String) {
        try {
            JSONObject(json)
        } catch (e: Exception) {
            return
        }
        prefs(ctx).edit().putString("cfg", json).apply()
        scheduleAll(ctx)
    }

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CH_PRAYER) == null) {
            val p = NotificationChannel(CH_PRAYER, "নামাজের সময়", NotificationManager.IMPORTANCE_HIGH)
            p.description = "পাঁচ ওয়াক্ত নামাজের সময় জানায়"
            p.enableVibration(true)
            nm.createNotificationChannel(p)
        }
        if (nm.getNotificationChannel(CH) != null) return
        val ch = NotificationChannel(CH, "আমলের রিমাইন্ডার", NotificationManager.IMPORTANCE_HIGH)
        ch.description = "সকাল, সন্ধ্যা, নামাজের পর ও ঘুমের আগের আমল মনে করিয়ে দেয়"
        ch.enableVibration(true)
        ch.vibrationPattern = longArrayOf(0, 400, 200, 400, 200, 400)
        val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        ch.setSound(sound, attrs)
        nm.createNotificationChannel(ch)
    }

    fun canNotify(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return false
        return nm.areNotificationsEnabled()
    }

    fun canExact(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return false
        return am.canScheduleExactAlarms()
    }

    fun notify(ctx: Context, id: String) {
        ensureChannel(ctx)
        if (!canNotify(ctx)) return
        var text = TEXT[id] ?: return
        if (id == "prayer") nearestPrayer(cfg(ctx))?.let { text = Pair("$it ওয়াক্ত শুরু হয়েছে", text.second) }
        val slot = when (id) {
            "test" -> "morning"
            "prayer" -> "salah"
            else -> id
        }
        val idx = IDS.indexOf(id).let { if (it < 0) 9 else it }

        val open = Intent(ctx, MainActivity::class.java)
            .putExtra("goto", slot)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val tap = PendingIntent.getActivity(
            ctx, 200 + idx, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val b: Notification.Builder =
            if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(ctx, if (id == "prayer") CH_PRAYER else CH)
            } else {
                Notification.Builder(ctx)
                    .setPriority(Notification.PRIORITY_HIGH)
                    .setDefaults(Notification.DEFAULT_ALL)
            }
        b.setSmallIcon(R.drawable.ic_stat_amal)
            .setContentTitle(text.first)
            .setContentText(text.second)
            .setStyle(Notification.BigTextStyle().bigText(text.second))
            .setAutoCancel(true)
            .setContentIntent(tap)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setColor(0xFF1B3F8F.toInt())

        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        try {
            nm.notify(100 + idx, b.build())
        } catch (e: SecurityException) {
            // Permission was taken away; nothing to show.
        }
    }

    private fun pending(ctx: Context, id: String): PendingIntent {
        val i = Intent(ctx, ReminderReceiver::class.java)
            .setAction("com.amalsathi.app.REMIND.$id")
            .putExtra("id", id)
        return PendingIntent.getBroadcast(
            ctx, 300 + IDS.indexOf(id), i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun scheduleAll(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val c = cfg(ctx)
        for (id in IDS) {
            val pi = pending(ctx, id)
            am.cancel(pi)
            val t = next(c, id) ?: continue
            try {
                if (canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
                else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            } catch (e: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            }
        }
    }

    private fun midnight(day: Calendar): Long = (day.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun prayerTimes(c: JSONObject, day: Calendar): Map<String, Double> {
        val tz = TimeZone.getDefault().getOffset(midnight(day) + 12 * 3_600_000L) / 3_600_000.0
        return Prayer.times(
            day.get(Calendar.YEAR), day.get(Calendar.MONTH) + 1, day.get(Calendar.DAY_OF_MONTH),
            c.optDouble("lat", 23.8103), c.optDouble("lng", 90.4125), tz, c.optInt("asr", 1).coerceIn(1, 2)
        )
    }

    /** Name of the prayer whose reminder is ringing now (an inexact alarm may be some minutes late). */
    private fun nearestPrayer(c: JSONObject): String? {
        val day = Calendar.getInstance()
        val off = (c.optJSONObject("rem")?.optJSONObject("prayer")?.optDouble("off", 0.0) ?: 0.0) / 60.0
        val now = (System.currentTimeMillis() - midnight(day)) / 3_600_000.0
        val pt = prayerTimes(c, day)
        return PRAYERS.entries.filter { now >= (pt[it.key] ?: 99.0) + off - 0.05 }
            .maxByOrNull { pt[it.key] ?: 0.0 }
            ?.takeIf { now - (pt[it.key] ?: 0.0) - off < 1.0 }?.value
    }

    private fun hm(s: String): Double {
        val p = s.split(":")
        val h = p.getOrNull(0)?.trim()?.toIntOrNull() ?: 0
        val m = p.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        return h + m / 60.0
    }

    private fun candidates(c: JSONObject, id: String, day: Calendar): List<Long> {
        val r = c.optJSONObject("rem")?.optJSONObject(id) ?: return emptyList()
        if (!r.optBoolean("on", false)) return emptyList()
        val midnight = midnight(day)

        val at = r.optString("at", "")
        val hours: List<Double> =
            if (at.isNotEmpty()) {
                listOf(hm(at))
            } else {
                val pt = prayerTimes(c, day)
                val off = r.optDouble("off", 0.0) / 60.0
                if (id == "salah" || id == "prayer") {
                    listOf("fajr", "dhuhr", "asr", "maghrib", "isha").map { (pt[it] ?: 0.0) + off }
                } else {
                    listOf((pt[r.optString("base", "fajr")] ?: pt["fajr"] ?: 5.0) + off)
                }
            }
        return hours.map { midnight + (it * 3_600_000.0).roundToLong() }
    }

    private fun next(c: JSONObject, id: String): Long? {
        val now = System.currentTimeMillis()
        for (d in 0..2) {
            val day = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, d) }
            val t = candidates(c, id, day).filter { it > now + 20_000 }.minOrNull()
            if (t != null) return t
        }
        return null
    }
}

/** Rings: shows the reminder, then books the next one. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        Reminders.notify(ctx, id)
        Reminders.scheduleAll(ctx)
    }
}

/** After a restart, an app update or a clock change, books every reminder again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Reminders.scheduleAll(ctx)
    }
}
