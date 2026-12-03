package com.rexxal.phonedetector

import kotlin.math.cos
import kotlin.math.sin

/**
 * One scan = distance + the angle between the target and the phone's long (top) axis,
 * measured with the top/bottom microphones, plus where that axis pointed in the world.
 */
data class Scan(val axisWorld: FloatArray, val cosAngle: Double, val distance: Double, val quality: Float)

data class Fix(val dir: DoubleArray, val distance: Double, val error: Double, val scans: Int)

object Locator {
    /**
     * Each scan only says "the target lies on a cone around the phone axis".
     * Scans with the phone held in different poses (portrait + landscape + turned)
     * intersect those cones; we search every direction and keep the best fit.
     */
    fun solve(scans: List<Scan>): Fix? {
        if (scans.isEmpty()) return null
        var best: DoubleArray? = null
        var bestErr = Double.MAX_VALUE
        var e = -85.0
        while (e <= 85.0) {
            val er = Math.toRadians(e)
            var b = 0.0
            while (b < 360.0) {
                val br = Math.toRadians(b)
                val d = doubleArrayOf(cos(er) * sin(br), cos(er) * cos(br), sin(er))
                var err = 0.0
                for (s in scans) {
                    val dot = d[0] * s.axisWorld[0] + d[1] * s.axisWorld[1] + d[2] * s.axisWorld[2]
                    val r = dot - s.cosAngle
                    err += r * r * s.quality
                }
                if (err < bestErr) { bestErr = err; best = d }
                b += 1.0
            }
            e += 1.0
        }
        val wSum = scans.sumOf { it.quality.toDouble() }
        val dist = scans.sumOf { it.distance * it.quality } / wSum
        return Fix(best!!, dist, bestErr / wSum, scans.size)
    }
}
