package com.rexxal.phonedetector

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.ceil

class FinderActivity : AppCompatActivity(), SensorEventListener {

    companion object { const val MIC_SPACING_M = 0.155 }  // top↔bottom mic distance, Realme P4x ≈ 15.5 cm

    private lateinit var overlay: PinOverlay
    private lateinit var status: TextView
    private lateinit var swap: CheckBox
    private lateinit var link: Link
    private lateinit var sensors: SensorManager
    private val rot = FloatArray(9).also { it[0] = 1f; it[4] = 1f; it[8] = 1f }
    private val scans = mutableListOf<Scan>()
    @Volatile private var pending: CompletableDeferred<String>? = null
    private var scanning = false
    @Volatile private var live = false
    private var lastDist = 0.0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this)
        val preview = PreviewView(this)
        overlay = PinOverlay(this)
        root.addView(preview, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(0x99000000.toInt()); setPadding(24, 16, 24, 24)
        }
        status = TextView(this).apply { setTextColor(-1); textSize = 15f; text = "Connecting…" }
        swap = CheckBox(this).apply { text = "Swap mics (if pin is mirrored)"; setTextColor(-1) }
        val row = LinearLayout(this)
        row.addView(Button(this).apply { text = "SCAN"; setOnClickListener { scan() } },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f))
        row.addView(Button(this).apply { text = "Reset"; setOnClickListener { reset() } },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(Button(this).apply {
            text = "LIVE"
            setOnClickListener {
                live = !live
                text = if (live) "STOP" else "LIVE"
                if (live) liveLoop()
            }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        panel.addView(status); panel.addView(swap); panel.addView(row)
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)

        startCamera(preview)
        sensors = getSystemService(SENSOR_SERVICE) as SensorManager
        AudioIO.maxVolume(this)
        link = Link(this, intent.getStringExtra("code") ?: "", hidden = false,
            onState = { s -> runOnUiThread { status.text = s } },
            onMessage = { m -> pending?.complete(m) })
        link.start()
    }

    private fun startCamera(view: PreviewView) {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            val provider = f.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview)
        }, ContextCompat.getMainExecutor(this))
    }

    /** Repeats distance measurements so you can walk toward the phone (hot / cold). */
    private fun liveLoop() {
        lifecycleScope.launch {
            while (live) {
                if (!scanning && link.connected) {
                    scanning = true
                    val msg = withContext(Dispatchers.Default) { measure() }
                    status.text = msg
                    scanning = false
                }
                kotlinx.coroutines.delay(200)
            }
        }
    }

    private fun reset() {
        scans.clear(); overlay.fix = null; overlay.invalidate()
        status.text = "Reset. Stand still, hold phone UPRIGHT (portrait) and tap SCAN."
    }

    private fun scan() {
        if (scanning) return
        if (!link.connected) { status.text = "Not connected to hidden phone yet."; return }
        scanning = true
        status.text = "Scanning… hold still"
        lifecycleScope.launch {
            val msg = withContext(Dispatchers.Default) { measure() }
            status.text = msg
            scanning = false
        }
    }

    /** One BeepBeep two-way ranging round + top/bottom mic time difference. */
    private suspend fun measure(): String {
        val reply = CompletableDeferred<String>()
        pending = reply
        val axis = floatArrayOf(rot[1], rot[4], rot[7])   // phone's top axis in world coords
        val rec = AudioIO.session(this, totalMs = 2500, playAtMs = 700, up = true, stereo = true) {
            link.send("START")
        }
        val r = withTimeoutOrNull(5000) { reply.await() } ?: return "No reply from hidden phone. Try again."
        if (r.startsWith("ERR:")) return "Hidden phone: ${r.removePrefix("ERR:")}"
        val parts = r.split(":")
        val deltaB = parts[1].toInt()
        val qB = parts[2].toFloat()

        // Own chirp is played at 700 ms (+ output latency); hidden phone's chirp always comes later.
        val a = Dsp.detectIn(rec.mono, Dsp.chirp(true), Dsp.ms(650), Dsp.ms(1250))
            ?: return "Finder could not hear its own beep. Raise volume."
        val b = Dsp.detectIn(rec.mono, Dsp.chirp(false), a.index + Dsp.ms(150), rec.mono.size)
            ?: return "Could not hear the hidden phone. Move closer / quieter room."
        val deltaA = b.index - a.index
        val dist = Dsp.SOUND_SPEED / 2.0 * (deltaA - deltaB) / Dsp.FS
        if (dist < 0 || dist > 30) return "Bad measurement (%.1f m). Scan again.\n[dA=%d dB=%d a=%d b=%d qA=%.0f qB=%.0f v2]"
            .format(dist, deltaA, deltaB, a.index, b.index, a.quality, b.quality)

        val right = rec.right ?: return "Stereo mic not available on this phone."
        val maxLag = ceil(MIC_SPACING_M / Dsp.SOUND_SPEED * Dsp.FS).toInt() + 3
        var tau = Dsp.channelDelay(rec.left, right, b.index, maxLag)
        if (swap.isChecked) tau = -tau
        // left = bottom mic, right = top mic: left later → target toward the top.
        val cosA = (Dsp.SOUND_SPEED * tau / Dsp.FS / MIC_SPACING_M).coerceIn(-1.0, 1.0)

        lastDist = dist
        if (live) return "LIVE distance: %.2f m  (walk toward smaller number)".format(dist)
        scans += Scan(axis, cosA, dist, minOf(b.quality, qB))
        while (scans.size > 3) scans.removeAt(0)   // old scans from another spot spoil the fix
        val fix = Locator.solve(scans)
        withContext(Dispatchers.Main) { overlay.fix = fix; overlay.invalidate() }

        val head = "Distance: %.2f m · signal %.0fx · scans %d\n[mic delay %.2f smp · cos %.2f · L/R corr ok]"
            .format(dist, minOf(b.quality, qB), scans.size, tau, cosA)
        val tip = when (scans.size) {
            1 -> "Now hold the phone SIDEWAYS (landscape) and SCAN again."
            2 -> "Turn your body ~45°, keep it sideways, SCAN once more."
            else -> "Pin placed. More scans from different angles = more precise."
        }
        return "$head\n$tip"
    }

    override fun onResume() {
        super.onResume()
        sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun onPause() { sensors.unregisterListener(this); super.onPause() }

    override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rot, e.values)
        overlay.rot = rot
        overlay.invalidate()
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    override fun onDestroy() { link.stop(); super.onDestroy() }
}
