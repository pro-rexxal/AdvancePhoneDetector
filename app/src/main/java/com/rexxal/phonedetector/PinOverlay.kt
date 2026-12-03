package com.rexxal.phonedetector

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Draws the 3D pin over the camera view using the phone's rotation sensor. */
class PinOverlay(ctx: Context) : View(ctx) {
    var fix: Fix? = null
    var rot: FloatArray? = null          // device -> world rotation matrix (3x3)
    var verticalFovDeg = 66f

    private val pin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 64, 129) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 6f
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 56f; textAlign = Paint.Align.CENTER
        setShadowLayer(6f, 0f, 0f, Color.BLACK)
    }

    override fun onDraw(c: Canvas) {
        val f = fix ?: return
        val r = rot ?: return
        // where the finder is now: arm radius along the camera direction
        val cam = doubleArrayOf(-r[2].toDouble(), -r[5].toDouble(), -r[8].toDouble())
        val v0 = DoubleArray(3) { f.target[it] - f.arm * cam[it] }
        val dist = kotlin.math.sqrt(v0[0] * v0[0] + v0[1] * v0[1] + v0[2] * v0[2])
        val d = DoubleArray(3) { v0[it] / dist }
        // world -> device: v = R^T d
        val vx = r[0] * d[0] + r[3] * d[1] + r[6] * d[2]
        val vy = r[1] * d[0] + r[4] * d[1] + r[7] * d[2]
        val vz = r[2] * d[0] + r[5] * d[1] + r[8] * d[2]
        val cx = width / 2f; val cy = height / 2f
        val focal = (height / 2f) / tan(Math.toRadians(verticalFovDeg / 2.0)).toFloat()
        val label = "%.2f m".format(dist)

        if (vz < 0) {                    // in front of the back camera
            val x = cx + focal * (vx / -vz).toFloat()
            val y = cy - focal * (vy / -vz).toFloat()
            if (x in 0f..width.toFloat() && y in 0f..height.toFloat()) {
                val size = (90f / dist.toFloat().coerceAtLeast(0.3f)).coerceIn(30f, 140f)
                c.drawCircle(x, y, size, pin)
                c.drawCircle(x, y, size, ring)
                c.drawCircle(x, y, size * 0.3f, ring)
                c.drawText("📱 here · $label", x, y - size - 24f, text)
                return
            }
        }
        // Off screen: arrow toward it
        val ang = atan2(-vy, vx)
        val rad = minOf(cx, cy) * 0.75f
        val ax = cx + rad * cos(ang).toFloat()
        val ay = cy + rad * sin(ang).toFloat()
        c.drawLine(cx, cy, ax, ay, ring)
        c.drawCircle(ax, ay, 26f, pin)
        c.drawText(if (vz >= 0) "Turn around · $label" else "Turn this way · $label", cx, cy + rad + 90f, text)
    }
}
