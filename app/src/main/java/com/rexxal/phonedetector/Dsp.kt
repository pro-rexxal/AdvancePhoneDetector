package com.rexxal.phonedetector

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Signal processing: near-ultrasonic chirps and matched-filter detection. */
object Dsp {
    const val FS = 48000
    const val SOUND_SPEED = 343.0          // m/s at ~20 °C
    const val F_LOW = 17000.0              // Hz
    const val F_HIGH = 20000.0             // Hz
    const val CHIRP_LEN = 960              // 20 ms

    fun ms(m: Int) = FS * m / 1000

    /** Hann-windowed linear chirp. up = 17→20 kHz (finder), down = 20→17 kHz (hidden). */
    fun chirp(up: Boolean): FloatArray {
        val n = CHIRP_LEN
        val dur = n.toDouble() / FS
        val f0 = if (up) F_LOW else F_HIGH
        val f1 = if (up) F_HIGH else F_LOW
        val k = (f1 - f0) / dur
        return FloatArray(n) { i ->
            val t = i.toDouble() / FS
            val w = 0.5 - 0.5 * cos(2 * PI * i / (n - 1))
            (w * sin(2 * PI * (f0 * t + 0.5 * k * t * t))).toFloat()
        }
    }

    /** |cross-correlation| of signal with template at every lag. */
    fun correlate(sig: FloatArray, tmpl: FloatArray): FloatArray {
        val out = FloatArray(maxOf(0, sig.size - tmpl.size))
        for (i in out.indices) {
            var s = 0f
            for (j in tmpl.indices) s += sig[i + j] * tmpl[j]
            out[i] = abs(s)
        }
        return out
    }

    data class Peak(val index: Int, val quality: Float)

    /**
     * Finds the chirp arrival. Takes the EARLIEST strong peak (direct path)
     * rather than the strongest one, because reflections off walls/cabinets can be louder.
     */
    fun detect(sig: FloatArray, tmpl: FloatArray): Peak? = detectIn(sig, tmpl, 0, sig.size)

    /** Same as [detect] but only searches between sample [from] and [to]. */
    fun detectIn(sig: FloatArray, tmpl: FloatArray, from: Int, to: Int): Peak? {
        val a = from.coerceIn(0, sig.size)
        val b = (to + tmpl.size).coerceIn(a, sig.size)
        val off = a
        val c = correlate(sig.copyOfRange(a, b), tmpl)
        if (c.isEmpty()) return null
        var maxI = 0
        for (i in c.indices) if (c[i] > c[maxI]) maxI = i
        val maxV = c[maxI]
        val mean = c.average().toFloat().coerceAtLeast(1e-9f)
        val quality = maxV / mean
        if (quality < 6f) return null      // nothing heard above noise
        val start = maxOf(0, maxI - FS * 5 / 1000)
        var j = start
        while (j < maxI && c[j] < 0.5f * maxV) j++
        var best = j
        for (k in j until minOf(c.size, j + 12)) if (c[k] > c[best]) best = k
        return Peak(best + off, quality)
    }

    /**
     * Silences the phone's OWN loud chirp (and its echoes) so the much quieter chirp
     * from the other phone can be found. Without this the own chirp leaks into the
     * other template's correlation and gets picked by mistake.
     */
    fun blank(sig: FloatArray, at: Int, beforeMs: Int = 30, afterMs: Int = 180): FloatArray {
        val out = sig.copyOf()
        val from = maxOf(0, at - FS * beforeMs / 1000)
        val to = minOf(out.size, at + CHIRP_LEN + FS * afterMs / 1000)
        for (i in from until to) out[i] = 0f
        return out
    }

    /**
     * Time difference (in samples, sub-sample precision) between left and right channels
     * around a detected arrival. Positive = left channel hears it later.
     */
    fun channelDelay(left: FloatArray, right: FloatArray, at: Int, maxLag: Int): Double {
        val from = maxOf(maxLag, at - 48)
        val to = minOf(left.size - maxLag, at + CHIRP_LEN + 48)
        if (to <= from) return 0.0
        val scores = DoubleArray(2 * maxLag + 1)
        for (lag in -maxLag..maxLag) {
            var s = 0.0
            for (i in from until to) s += left[i + lag] * right[i]
            scores[lag + maxLag] = s
        }
        var b = 0
        for (i in scores.indices) if (scores[i] > scores[b]) b = i
        var frac = 0.0
        if (b in 1 until scores.size - 1) {
            val y0 = scores[b - 1]; val y1 = scores[b]; val y2 = scores[b + 1]
            val den = y0 - 2 * y1 + y2
            if (den != 0.0) frac = 0.5 * (y0 - y2) / den
        }
        return (b - maxLag) + frac
    }
}
