package com.rexxal.phonedetector

import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Spin-scan solver (validated in sim/sim.py).
 * You stand still holding the finder with both hands in front of your chest and turn
 * slowly around. The finder phone moves on a circle of radius r around you, pointing
 * along f_k. Each beep k gives a centimetre-accurate distance d_k = |T - r f_k|.
 * We fit the hidden phone position T (relative to your body) and r.
 */
data class Fix(val target: DoubleArray, val arm: Double, val rmsCm: Double, val used: Int)

object Locator {
    private const val SCALE = 0.05          // Cauchy loss scale: 5 cm

    fun solve(dirs: List<DoubleArray>, d: List<Double>): Fix? {
        if (d.size < 6) return null
        var keep = BooleanArray(d.size) { true }
        var x = fit(dirs, d, keep)
        repeat(3) {
            val r = d.indices.map { kotlin.math.abs(model(x, dirs[it]) - d[it]) }
            val kept = r.filterIndexed { i, _ -> keep[i] }.sorted()
            val lim = maxOf(0.05, 3 * kept[kept.size / 2])
            val nk = BooleanArray(d.size) { r[it] < lim }
            if (nk.count { it } < 6 || nk.contentEquals(keep)) return@repeat
            keep = nk; x = fit(dirs, d, keep)
        }
        val res = d.indices.filter { keep[it] }.map { model(x, dirs[it]) - d[it] }
        val rms = sqrt(res.sumOf { it * it } / res.size) * 100
        return Fix(doubleArrayOf(x[0], x[1], x[2]), x[3], rms, res.size)
    }

    private fun model(x: DoubleArray, f: DoubleArray): Double {
        val dx = x[0] - x[3] * f[0]; val dy = x[1] - x[3] * f[1]; val dz = x[2] - x[3] * f[2]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun residuals(x: DoubleArray, dirs: List<DoubleArray>, d: List<Double>, keep: BooleanArray): DoubleArray {
        val out = ArrayList<Double>()
        for (i in d.indices) if (keep[i]) out += model(x, dirs[i]) - d[i]
        out += 0.5 * (x[3] - 0.5)          // soft prior: arm radius ~0.5 m
        return out.toDoubleArray()
    }

    private fun cost(r: DoubleArray) = r.sumOf { ln(1 + (it / SCALE) * (it / SCALE)) }

    private fun fit(dirs: List<DoubleArray>, d: List<Double>, keep: BooleanArray): DoubleArray {
        val r0 = d.filterIndexed { i, _ -> keep[i] }.sorted().let { it[it.size / 2] }
        var best = DoubleArray(4); var bestCost = Double.MAX_VALUE
        for (azDeg in 0 until 360 step 45) for (elDeg in intArrayOf(-50, -20, 0, 25)) {
            val az = Math.toRadians(azDeg.toDouble()); val el = Math.toRadians(elDeg.toDouble())
            var x = doubleArrayOf(r0 * cos(el) * sin(az), r0 * cos(el) * cos(az), r0 * sin(el), 0.5)
            var lam = 1e-2
            repeat(40) {
                val res = residuals(x, dirs, d, keep)
                val w = DoubleArray(res.size) { sqrt(1 / (1 + (res[it] / SCALE) * (res[it] / SCALE))) }
                val jac = Array(res.size) { DoubleArray(4) }
                for (p in 0 until 4) {
                    val xp = x.copyOf(); xp[p] += 1e-5
                    val rp = residuals(xp, dirs, d, keep)
                    for (i in res.indices) jac[i][p] = (rp[i] - res[i]) / 1e-5
                }
                val a = Array(4) { DoubleArray(4) }; val g = DoubleArray(4)
                for (i in res.indices) for (p in 0 until 4) {
                    g[p] += jac[i][p] * w[i] * res[i] * w[i]
                    for (q in 0 until 4) a[p][q] += jac[i][p] * w[i] * jac[i][q] * w[i]
                }
                for (p in 0 until 4) a[p][p] += lam * (a[p][p] + 1e-9)
                val step = solve4(a, DoubleArray(4) { -g[it] }) ?: return@repeat
                val xn = DoubleArray(4) { x[it] + step[it] }
                if (cost(residuals(xn, dirs, d, keep)) < cost(res)) { x = xn; lam *= 0.5 } else lam *= 4
            }
            val c = cost(residuals(x, dirs, d, keep))
            if (c < bestCost) { bestCost = c; best = x }
        }
        return best
    }

    /** Gaussian elimination with partial pivoting. */
    private fun solve4(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = b.size
        val m = Array(n) { i -> DoubleArray(n + 1) { j -> if (j < n) a[i][j] else b[i] } }
        for (c in 0 until n) {
            var p = c
            for (r in c + 1 until n) if (kotlin.math.abs(m[r][c]) > kotlin.math.abs(m[p][c])) p = r
            if (kotlin.math.abs(m[p][c]) < 1e-15) return null
            val t = m[c]; m[c] = m[p]; m[p] = t
            for (r in 0 until n) if (r != c) {
                val f = m[r][c] / m[c][c]
                for (j in c..n) m[r][j] -= f * m[c][j]
            }
        }
        return DoubleArray(n) { m[it][n] / m[it][it] }
    }
}
