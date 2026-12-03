package com.rexxal.phonedetector

import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Runs the app's real Dsp + Locator code on simulated recordings of both phones.
 * Each case lists the real-world problems it includes. Results go to build/sim-report.txt.
 */
class SimulationTest {

    data class Case(
        val name: String,
        val target: DoubleArray,              // hidden phone position relative to your body (m)
        val spin: Boolean = true,             // spin scan (16 beeps) or LIVE (3 beeps, still)
        val gain: Double = 0.03,              // loudness of the other phone at 1 m (open air ≈ 0.03)
        val noise: Double = 0.002,            // room noise level
        val netDelayMs: Double = 150.0,       // Nearby message delay
        val latF: Double = 120.0, val latH: Double = 200.0,   // speaker output latency (ms)
        val ppm: Double = 40.0,               // clock rate difference between phones
        val echoes: Boolean = true,
        val hfRolloff: Boolean = false,       // cheap speaker/mic: -12 dB at 20 kHz
        val glitch: Boolean = false,          // 10 ms of audio dropped in the finder recording
        val offCentre: Double = 0.05,         // how far off your body centre you hold the phone (m)
        val arm: Double = 0.45,
        val wobble: Double = 0.02,            // hand shake (m)
        val sensorNoiseDeg: Double = 2.0,
        val spinSeconds: Double = 13.0,
        val unevenSpin: Boolean = false,
        val selfPath: Double = 0.03,          // own speaker -> own mic distance (m)
    )

    private val c = Dsp.SOUND_SPEED
    private val fs = Dsp.FS.toDouble()

    /** Exact chirp sample (finder or hidden band) at time t (s) after chirp start, with HF rolloff. */
    private fun chirpAt(finder: Boolean, t: Double, rolloff: Boolean): Double {
        val dur = Dsp.CHIRP_LEN / fs
        if (t < 0 || t >= dur) return 0.0
        val (f0, f1) = Dsp.band(finder)
        val k = (f1 - f0) / dur
        val w = 0.5 - 0.5 * cos(2 * PI * t / dur)
        var a = w * sin(2 * PI * (f0 * t + 0.5 * k * t * t))
        if (rolloff) {                         // amplitude falls 12 dB from 15 kHz to 20 kHz
            val f = f0 + k * t
            a *= Math.pow(10.0, -12.0 * ((f - 15000) / 5000).coerceIn(0.0, 1.0) / 20)
        }
        return a
    }

    private fun add(sig: FloatArray, startSec: Double, finder: Boolean, amp: Double, rolloff: Boolean, rate: Double = fs) {
        val i0 = max(0, (startSec * rate).toInt() - 1)
        val i1 = minOf(sig.size, i0 + Dsp.CHIRP_LEN + 3)
        for (i in i0 until i1) sig[i] = (sig[i] + amp * chirpAt(finder, i / rate - startSec, rolloff)).toFloat()
    }

    private fun norm(v: DoubleArray): DoubleArray { val n = sqrt(v.sumOf { it * it }); return DoubleArray(3) { v[it] / n } }

    class Result(val err: Double?, val distErr: Double?, val beeps: Int, val note: String)

    private fun run(cs: Case, rnd: Random): Result {
        val n = if (cs.spin) FinderActivity.SPIN_BEEPS else FinderActivity.LIVE_BEEPS
        val F = FloatArray(Dsp.FS * Dsp.finderTotalMs(n) / 1000)
        val hiddenRate = fs * (1 + cs.ppm * 1e-6)
        val H = FloatArray(Dsp.FS * Dsp.hiddenTotalMs(n) / 1000)
        val tH0 = cs.netDelayMs / 1000          // hidden starts recording this much later (true time)

        // finder pose over time (true time t, finder clock = true time)
        val spinStart = Dsp.FINDER_AT_MS / 1000.0 - 0.3
        fun pose(t: Double): DoubleArray {
            if (!cs.spin) return doubleArrayOf(0.0, 1.0, 0.0)
            var u = ((t - spinStart) / cs.spinSeconds).coerceIn(0.0, 1.0)
            if (cs.unevenSpin) u = (u + 0.12 * sin(2 * PI * u * 2)).coerceIn(0.0, 1.0)
            val th = 2 * PI * u
            val ph = Math.toRadians(20 * sin(3 * th))
            return doubleArrayOf(cos(ph) * sin(th), cos(ph) * cos(th), sin(ph))
        }
        fun position(t: Double): DoubleArray {
            val f = pose(t)
            if (!cs.spin) return doubleArrayOf(0.0, 0.0, 0.0)
            val side = norm(doubleArrayOf(f[1], -f[0], 0.0))
            return DoubleArray(3) { cs.arm * f[it] + cs.offCentre * side[it] }
        }
        val wob = Array(n) { DoubleArray(3) { rnd.nextGaussian() * cs.wobble } }
        fun dist(t: Double, k: Int): Double {
            val p = position(t); var s = 0.0
            for (i in 0..2) { val d = cs.target[i] - p[i] - wob[k][i]; s += d * d }
            return sqrt(s)
        }
        val paths = if (cs.echoes) listOf(1.0 to 0.0, 0.7 to 0.9, 0.5 to 1.7, 0.4 to 2.6) else listOf(1.0 to 0.0)

        for (k in 0 until n) {
            // finder chirp k: emitted at finder time eF
            val eF = (Dsp.FINDER_AT_MS + k * Dsp.FINDER_PERIOD_MS + cs.latF) / 1000
            add(F, eF + cs.selfPath / c, true, 0.9, cs.hfRolloff)
            val dF = dist(eF, k)
            for ((a, extra) in paths) {
                val arrive = eF + (dF + extra) / c - tH0          // hidden-clock seconds
                add(H, arrive, true, cs.gain * a / max(dF, 0.2), cs.hfRolloff, hiddenRate)
            }
            // hidden chirp k: emitted at hidden time eH (hidden clock), true time eH + tH0
            val eHtrue = (Dsp.HIDDEN_AT_MS + k * Dsp.HIDDEN_PERIOD_MS + cs.latH) / 1000 / (1 + cs.ppm * 1e-6) + tH0
            add(H, eHtrue - tH0 + cs.selfPath / c, false, 0.9, cs.hfRolloff, hiddenRate)
            val dH = dist(eHtrue, k)
            for ((a, extra) in paths) add(F, eHtrue + (dH + extra) / c, false, cs.gain * a / max(dH, 0.2), cs.hfRolloff)
        }
        for (i in F.indices) F[i] = (F[i] + rnd.nextGaussian() * cs.noise).toFloat().coerceIn(-1f, 1f)
        for (i in H.indices) H[i] = (H[i] + rnd.nextGaussian() * cs.noise).toFloat().coerceIn(-1f, 1f)
        var Fin = F
        if (cs.glitch) {                                    // 10 ms of samples lost mid-recording
            val at = F.size / 2; val cut = Dsp.ms(10)
            Fin = F.copyOfRange(0, at) + F.copyOfRange(at + cut, F.size) + FloatArray(cut)
        }

        val fa = Dsp.analyse(Fin, ownIsFinder = true, n = n)
        val ha = Dsp.decode(Dsp.encode(Dsp.analyse(H, ownIsFinder = false, n = n)))   // via the wire format
        val ranges = Dsp.pair(fa, ha, n)
        if (ranges.isEmpty()) return Result(null, null, 0, "no match (finder heard ${fa.other.size}, hidden heard ${ha.other.size})")

        if (!cs.spin) {
            val ds = ranges.map { it.distance }.sorted()
            val truth = sqrt(cs.target.sumOf { it * it })
            return Result(null, ds[ds.size / 2] - truth, ranges.size, "")
        }
        val dirs = ranges.map { r ->
            val f = pose(r.finderSample / fs)
            val e = DoubleArray(3) { f[it] + rnd.nextGaussian() * Math.toRadians(cs.sensorNoiseDeg) }
            norm(e)
        }
        val fix = Locator.solve(dirs, ranges.map { it.distance })
            ?: return Result(null, null, ranges.size, "solver: too few beeps")
        val e = sqrt((0..2).sumOf { (fix.target[it] - cs.target[it]).let { d -> d * d } })
        return Result(e, null, ranges.size, "fit ±%.0f cm".format(fix.rmsCm))
    }

    private fun at(d: Double, azDeg: Double, elDeg: Double): DoubleArray {
        val a = Math.toRadians(azDeg); val e = Math.toRadians(elDeg)
        return doubleArrayOf(d * cos(e) * sin(a), d * cos(e) * cos(a), d * sin(e))
    }

    @Test
    fun simulateRealWorldCases() {
        val rnd = Random(7)
        val cases = mutableListOf<Case>()
        // LIVE distance (phones still)
        for (d in listOf(0.3, 1.0, 2.0, 4.0)) cases += Case("LIVE ${d} m open", at(d, 0.0, 0.0), spin = false)
        cases += Case("LIVE 2 m, cheap HF speaker/mic", at(2.0, 0.0, 0.0), spin = false, hfRolloff = true)
        cases += Case("LIVE 1.5 m, closed drawer (-20 dB)", at(1.5, 0.0, -20.0), spin = false, gain = 0.003)
        cases += Case("LIVE 1 m, slow network 600 ms", at(1.0, 0.0, 0.0), spin = false, netDelayMs = 600.0)
        cases += Case("LIVE 0.15 m (touch test)", at(0.15, 0.0, 0.0), spin = false)
        // SPIN scans
        for (az in listOf(0.0, 90.0, 200.0, 300.0)) cases += Case("SPIN 2.5 m az $az°", at(2.5, az, -15.0))
        cases += Case("SPIN 1 m below chest", at(1.0, 40.0, -45.0))
        cases += Case("SPIN 4 m far", at(4.0, 130.0, -10.0))
        cases += Case("SPIN 2 m, cheap HF speaker/mic", at(2.0, 60.0, -20.0), hfRolloff = true)
        cases += Case("SPIN 2 m, closed drawer (-20 dB)", at(2.0, 250.0, -25.0), gain = 0.003)
        cases += Case("SPIN 1.5 m, very muffled (-30 dB)", at(1.5, 10.0, -20.0), gain = 0.001)
        cases += Case("SPIN 2 m, noisy room", at(2.0, 170.0, 0.0), noise = 0.015)
        cases += Case("SPIN 2 m, audio glitch", at(2.0, 320.0, -10.0), glitch = true)
        cases += Case("SPIN 2 m, slow network 700 ms", at(2.0, 80.0, -10.0), netDelayMs = 700.0)
        cases += Case("SPIN 2 m, big clock drift 120 ppm", at(2.0, 140.0, -10.0), ppm = 120.0)
        cases += Case("SPIN 2 m, uneven spin speed", at(2.0, 30.0, -10.0), unevenSpin = true)
        cases += Case("SPIN 2 m, fast spin 8 s", at(2.0, 220.0, -10.0), spinSeconds = 8.0)
        cases += Case("SPIN 2 m, held 12 cm off-centre", at(2.0, 100.0, -10.0), offCentre = 0.12)
        cases += Case("SPIN 2 m, shaky hands 5 cm", at(2.0, 280.0, -10.0), wobble = 0.05)
        cases += Case("SPIN 2 m, everything bad", at(2.0, 190.0, -20.0), hfRolloff = true, gain = 0.006,
            noise = 0.008, netDelayMs = 400.0, ppm = 80.0, unevenSpin = true, wobble = 0.04)
        cases += Case("SPIN 1 m, second close scan", at(1.0, 50.0, -30.0))

        val sb = StringBuilder()
        for (cs in cases) {
            val t0 = System.currentTimeMillis()
            val r = run(cs, rnd)
            val ms = System.currentTimeMillis() - t0
            val res = when {
                r.distErr != null -> "distance error %+.1f cm".format(r.distErr * 100)
                r.err != null -> "pin error %.0f cm".format(r.err * 100)
                else -> "FAILED"
            }
            sb.append("%-40s | %-22s | beeps %2d | %s (%d ms)\n".format(cs.name, res, r.beeps, r.note, ms))
        }
        println(sb)
        File("build").mkdirs()
        File("build/sim-report.txt").writeText(sb.toString())
    }
}
