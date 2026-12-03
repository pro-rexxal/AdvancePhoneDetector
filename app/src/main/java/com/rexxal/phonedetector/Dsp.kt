package com.rexxal.phonedetector

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Signal processing for chirp-train ranging (validated in sim/sim.py).
 *
 * - Finder and hidden phone use SEPARATE bands, so each phone's own (very loud)
 *   chirp does not swamp the quiet chirp from the other phone.
 * - Different periods (800 / 900 ms) so the two trains can't overlap systematically.
 * - Matched filter envelope (analytic signal) via block FFT.
 */
object Dsp {
    const val FS = 48000
    const val SOUND_SPEED = 343.0
    const val CHIRP_LEN = 4096                       // 85 ms
    const val FINDER_AT_MS = 700
    const val HIDDEN_AT_MS = 1000
    const val FINDER_PERIOD_MS = 800
    const val HIDDEN_PERIOD_MS = 900

    fun ms(m: Double) = (FS * m / 1000.0).toInt()
    fun ms(m: Int) = FS * m / 1000

    fun band(finder: Boolean) = if (finder) 15500.0 to 17500.0 else 18000.0 to 20000.0
    fun firstAt(finder: Boolean) = if (finder) FINDER_AT_MS else HIDDEN_AT_MS
    fun period(finder: Boolean) = if (finder) FINDER_PERIOD_MS else HIDDEN_PERIOD_MS

    fun finderTotalMs(n: Int) = HIDDEN_AT_MS + HIDDEN_PERIOD_MS * (n - 1) + 1200
    fun hiddenTotalMs(n: Int) = HIDDEN_AT_MS + HIDDEN_PERIOD_MS * (n - 1) + 600

    fun chirp(finder: Boolean): FloatArray {
        val (f0, f1) = band(finder)
        val n = CHIRP_LEN
        val dur = n.toDouble() / FS
        val k = (f1 - f0) / dur
        return FloatArray(n) { i ->
            val t = i.toDouble() / FS
            val w = 0.5 - 0.5 * cos(2 * PI * i / (n - 1))
            (w * sin(2 * PI * (f0 * t + 0.5 * k * t * t))).toFloat()
        }
    }

    /** Full chirp train as 16-bit PCM: n chirps, first at firstAt, then every period. */
    fun train(finder: Boolean, n: Int): ShortArray {
        val c = chirp(finder)
        val first = ms(firstAt(finder)); val per = ms(period(finder))
        val out = ShortArray(first + per * (n - 1) + c.size + ms(100))
        for (k in 0 until n) {
            val s = first + k * per
            for (i in c.indices) out[s + i] = (c[i] * 0.95f * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    // ---------- FFT ----------
    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = 2 * PI / len * (if (inverse) 1 else -1)
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val xr = re[b] * cr - im[b] * ci
                    val xi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                    val ncr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) { val inv = 1.0 / n; for (i in 0 until n) { re[i] = re[i] * inv; im[i] = im[i] * inv } }
    }

    // Matched-filter envelope: magnitude of the analytic correlation of the signal with the template.
    fun envelope(sig: FloatArray, tmpl: FloatArray): FloatArray {
        val nfft = 65536
        val step = nfft - tmpl.size
        val tr = DoubleArray(nfft); val ti = DoubleArray(nfft)
        for (i in tmpl.indices) tr[i] = tmpl[i].toDouble()
        fft(tr, ti, false)
        val outLen = maxOf(0, sig.size - tmpl.size)
        val out = FloatArray(outLen)
        val re = DoubleArray(nfft); val im = DoubleArray(nfft)
        var start = 0
        while (start < outLen) {
            re.fill(0.0); im.fill(0.0)
            for (i in 0 until minOf(nfft, sig.size - start)) re[i] = sig[start + i].toDouble()
            fft(re, im, false)
            for (k in 0 until nfft) {
                // S * conj(T), then analytic mask (keep positive freqs, doubled)
                val r = re[k] * tr[k] + im[k] * ti[k]
                val m = im[k] * tr[k] - re[k] * ti[k]
                val g = when { k == 0 || k == nfft / 2 -> 1.0; k < nfft / 2 -> 2.0; else -> 0.0 }
                re[k] = r * g; im[k] = m * g
            }
            fft(re, im, true)
            for (i in 0 until minOf(step, outLen - start)) {
                out[start + i] = sqrt(re[i] * re[i] + im[i] * im[i]).toFloat()
            }
            start += step
        }
        return out
    }

    fun median(c: FloatArray): Float {
        if (c.isEmpty()) return 1e-9f
        val s = FloatArray((c.size + 6) / 7) { c[it * 7] }
        s.sort()
        return s[s.size / 2].coerceAtLeast(1e-9f)
    }

    data class Peak(val t: Double, val quality: Float)

    /** Direct-path arrival in [a, b): earliest local max >= 50% of the strongest, sub-sample refined. */
    fun peakIn(c: FloatArray, a0: Int, b0: Int, noise: Float, thr: Float): Peak? {
        val a = a0.coerceIn(0, c.size); val b = b0.coerceIn(a, c.size)
        if (b - a < 10) return null
        var i = a
        for (k in a until b) if (c[k] > c[i]) i = k
        val m = c[i]
        if (m / noise < thr) return null
        var j = maxOf(a + 1, i - ms(5))
        while (j < i) {
            if (c[j] >= 0.5f * m && c[j] >= c[j - 1] && c[j] >= c[j + 1]) break
            j++
        }
        var frac = 0.0
        if (j > 0 && j < c.size - 1) {
            val y0 = c[j - 1].toDouble(); val y1 = c[j].toDouble(); val y2 = c[j + 1].toDouble()
            val den = y0 - 2 * y1 + y2
            if (den != 0.0) frac = (0.5 * (y0 - y2) / den).coerceIn(-1.0, 1.0)
        }
        return Peak(j + frac, m / noise)
    }

    /** Detected chirps in one recording: own chirps by index k, other phone's chirps by slot m. */
    class Analysis(val own: Map<Int, Double>, val other: Map<Int, Double>, val otherQuality: Float)

    fun analyse(sig: FloatArray, ownIsFinder: Boolean, n: Int): Analysis {
        val co = envelope(sig, chirp(ownIsFinder))
        val cx = envelope(sig, chirp(!ownIsFinder))
        val no = median(co); val nx = median(cx)
        val own = HashMap<Int, Double>()
        for (k in 0 until n) {
            val s = ms(firstAt(ownIsFinder) + k * period(ownIsFinder))
            peakIn(co, s - ms(20), s + ms(400), no, 8f)?.let { own[k] = it.t }
        }
        // Bands are separate, so only blank where our own chirp is so loud it clips the mic
        // (clipping smears energy into every band).
        for (t in own.values) {
            val i0 = t.toInt().coerceIn(0, sig.size - 1); val i1 = minOf(sig.size, i0 + CHIRP_LEN)
            var clipped = 0
            for (i in i0 until i1) if (abs(sig[i]) > 0.98f) clipped++
            if (clipped < 20) continue
            val from = maxOf(0, t.toInt() - CHIRP_LEN - ms(3))
            val to = minOf(cx.size, t.toInt() + CHIRP_LEN + ms(3))
            for (i in from until to) cx[i] = 0f
        }
        // Comb: sum all slots one period apart -> strong timing lock even for weak chirps.
        val p = ms(period(!ownIsFinder))
        val comb = DoubleArray(p)
        var m0 = 0
        while ((m0 + 1) * p <= cx.size) { for (i in 0 until p) comb[i] += cx[m0 * p + i].toDouble(); m0++ }
        var phase = 0
        for (i in 0 until p) if (comb[i] > comb[phase]) phase = i
        val slots = cx.size / p + 1
        val other = HashMap<Int, Double>()
        var qSum = 0f
        for (m in 0 until slots) {                     // pass 1: confident chirps
            val s = phase + m * p
            peakIn(cx, s - ms(6), s + ms(6), nx, 5f)?.let { other[m] = it.t; qSum += it.quality }
        }
        repeat(2) {                                    // pass 2: weak chirps guided by neighbours
            for (m in 0 until slots) {
                if (other.containsKey(m)) continue
                val nb = other.keys.filter { abs(it - m) <= 2 }.minByOrNull { abs(it - m) } ?: continue
                val pred = other[nb]!! + (m - nb) * p
                peakIn(cx, pred.toInt() - ms(2.5), pred.toInt() + ms(2.5), nx, 3.5f)?.let { other[m] = it.t }
            }
        }
        return Analysis(own, other, if (other.isEmpty()) 0f else qSum / other.size)
    }

    /** One ranging result: chirp index k, distance (m), finder-recording sample time. */
    data class Range(val k: Int, val distance: Double, val finderSample: Double)

    /**
     * BeepBeep pairing: d = c/2 * (dA - dB) holds for ANY finder chirp + hidden chirp pair.
     * While you spin, the phone moves, so each finder chirp is paired with the hidden chirp
     * that is NEAREST IN TIME (< 0.5 s apart). The slot offsets a, b (unknown network delay)
     * are found by trying all small offsets and keeping the physically sensible one.
     */
    fun pair(f: Analysis, h: Analysis, n: Int): List<Range> {
        var best: List<Range> = emptyList(); var bestScore = Double.MAX_VALUE
        val maxGap = ms(500).toDouble()
        for (a in -3..3) for (b in -3..3) {
            val out = ArrayList<Range>()
            for (k in 0 until n) {
                val ownF = f.own[k] ?: continue
                val finH = h.other[k + a] ?: continue
                var bestJ = -1; var bestGap = maxGap
                for (j in h.own.keys) {
                    val hidF = f.other[j + b] ?: continue
                    val gap = abs(hidF - ownF)
                    if (gap < bestGap) { bestGap = gap; bestJ = j }
                }
                if (bestJ < 0) continue
                val hidF = f.other[bestJ + b]!!; val ownH = h.own[bestJ]!!
                val dA = hidF - ownF; val dB = ownH - finH
                out += Range(k, SOUND_SPEED / 2 * (dA - dB) / FS, (ownF + hidF) / 2)
            }
            if (out.size < (if (n <= 4) 2 else 3)) continue
            val ds = out.map { it.distance }.sorted()
            val med = ds[ds.size / 2]
            if (med !in 0.03..8.5) continue
            val mad = ds.map { abs(it - med) }.sorted()[ds.size / 2]
            val score = mad - out.size * 1e-3
            if (score < bestScore) { bestScore = score; best = out }
        }
        return best
    }

    fun encode(a: Analysis): String =
        a.own.entries.joinToString(",") { "${it.key}=${"%.2f".format(java.util.Locale.US, it.value)}" } + "|" +
            a.other.entries.joinToString(",") { "${it.key}=${"%.2f".format(java.util.Locale.US, it.value)}" } + "|" +
            "%.1f".format(java.util.Locale.US, a.otherQuality)

    fun decode(s: String): Analysis {
        val parts = s.split("|")
        fun map(p: String) = if (p.isBlank()) emptyMap() else
            p.split(",").associate { val (k, v) = it.split("="); k.toInt() to v.toDouble() }
        return Analysis(map(parts[0]), map(parts[1]), parts.getOrNull(2)?.toFloatOrNull() ?: 0f)
    }

    @Suppress("unused")
    fun round(x: Double) = x.roundToInt()
}
