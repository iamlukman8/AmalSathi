package com.amalsathi.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/**
 * Prayer times, same formula as the app page: Karachi method (Fajr and Isha at 18°).
 * Asr begins when a shadow is [asrFactor] times the object (1, or 2 for the Hanafi view). Results are hours of the local day (e.g. 5.12 = 5:07).
 */
object Prayer {
    private const val RD = PI / 180.0

    private fun sn(d: Double) = sin(d * RD)
    private fun cs(d: Double) = cos(d * RD)
    private fun tn(d: Double) = tan(d * RD)
    private fun asinD(x: Double) = asin(x) / RD
    private fun acosD(x: Double) = acos(x.coerceIn(-1.0, 1.0)) / RD
    private fun atan2D(y: Double, x: Double) = atan2(y, x) / RD
    private fun acotD(x: Double) = atan(1.0 / x) / RD

    private fun fix(a: Double, b: Double): Double {
        val r = a - b * floor(a / b)
        return if (r < 0) r + b else r
    }

    private fun julian(year: Int, month: Int, day: Int): Double {
        var y = year
        var m = month
        if (m <= 2) {
            y -= 1
            m += 12
        }
        val a = floor(y / 100.0)
        val b = 2 - a + floor(a / 4.0)
        return floor(365.25 * (y + 4716)) + floor(30.6001 * (m + 1)) + day + b - 1524.5
    }

    private class Sun(val dec: Double, val eqt: Double)

    private fun sun(jd: Double): Sun {
        val d = jd - 2451545.0
        val g = fix(357.529 + 0.98560028 * d, 360.0)
        val q = fix(280.459 + 0.98564736 * d, 360.0)
        val l = fix(q + 1.915 * sn(g) + 0.020 * sn(2 * g), 360.0)
        val e = 23.439 - 0.00000036 * d
        val ra = fix(atan2D(cs(e) * sn(l), cs(l)) / 15.0, 24.0)
        return Sun(asinD(sn(e) * sn(l)), q / 15.0 - ra)
    }

    fun times(year: Int, month: Int, day: Int, lat: Double, lng: Double, tz: Double, asrFactor: Int = 1): Map<String, Double> {
        val jd = julian(year, month, day) - lng / 360.0

        fun mid(t: Double) = fix(12 - sun(jd + t).eqt, 24.0)

        fun ang(a: Double, t: Double, ccw: Boolean): Double {
            val p = sun(jd + t)
            val noon = mid(t)
            val span = acosD((-sn(a) - sn(p.dec) * sn(lat)) / (cs(p.dec) * cs(lat))) / 15.0
            return if (ccw) noon - span else noon + span
        }

        fun asr(t: Double): Double {
            val dec = sun(jd + t).dec
            return ang(-acotD(asrFactor + tn(abs(lat - dec))), t, false)
        }

        val first = mapOf(
            "fajr" to ang(18.0, 5 / 24.0, true),
            "sunrise" to ang(0.833, 6 / 24.0, true),
            "dhuhr" to mid(0.5),
            "asr" to asr(13 / 24.0),
            "maghrib" to ang(0.833, 0.75, false),
            "isha" to ang(18.0, 0.75, false)
        )

        fun frac(k: String) = ((first[k] ?: 12.0) - lng / 15.0) / 24.0

        val second = mapOf(
            "fajr" to ang(18.0, frac("fajr"), true),
            "sunrise" to ang(0.833, frac("sunrise"), true),
            "dhuhr" to mid(frac("dhuhr")),
            "asr" to asr(frac("asr")),
            "maghrib" to ang(0.833, frac("maghrib"), false),
            "isha" to ang(18.0, frac("isha"), false)
        )

        val out = HashMap<String, Double>()
        for ((k, v) in second) out[k] = v + tz - lng / 15.0
        out["dhuhr"] = (out["dhuhr"] ?: 12.0) + 1 / 60.0
        out["maghrib"] = (out["maghrib"] ?: 18.0) + 2 / 60.0
        return out
    }
}
