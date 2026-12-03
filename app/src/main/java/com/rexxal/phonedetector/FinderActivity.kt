package com.rexxal.phonedetector

import android.graphics.Color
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.atan2
import kotlin.math.sqrt

class FinderActivity : AppCompatActivity(), SensorEventListener {

    companion object {
        const val SPIN_BEEPS = 16
        const val LIVE_BEEPS = 4
    }

    private lateinit var overlay: PinOverlay
    private lateinit var status: TextView
    private lateinit var big: TextView
    private lateinit var liveBtn: Button
    private lateinit var link: Link
    private lateinit var sensors: SensorManager
    private val rot = FloatArray(9).also { it[0] = 1f; it[4] = 1f; it[8] = 1f }
    private val history = ArrayList<Pair<Long, FloatArray>>()      // (timestamp ns, rotation)
    @Volatile private var pending: CompletableDeferred<String>? = null
    @Volatile private var busy = false
    @Volatile private var live = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this)
        val preview = PreviewView(this)
        overlay = PinOverlay(this)
        root.addView(preview, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        big = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 64f; gravity = Gravity.CENTER
            setShadowLayer(8f, 0f, 0f, Color.BLACK)
        }
        root.addView(big, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP).apply { topMargin = 120 })

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(0xAA000000.toInt()); setPadding(24, 16, 24, 24)
        }
        status = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15f; text = "Connecting…" }
        val row = LinearLayout(this)
        row.addView(Button(this).apply { text = "SPIN SCAN"; setOnClickListener { spin() } },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f))
        liveBtn = Button(this).apply { text = "LIVE"; setOnClickListener { toggleLive() } }
        row.addView(liveBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.3f))
        row.addView(Button(this).apply { text = "Reset"; setOnClickListener { reset() } },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.2f))
        panel.addView(status); panel.addView(row)
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)

        startCamera(preview)
        sensors = getSystemService(SENSOR_SERVICE) as SensorManager
        AudioIO.maxVolume(this)
        link = Link(this, intent.getStringExtra("code") ?: "", hidden = false,
            onState = { s -> runOnUiThread { status.text = "$s\n\n" + HOWTO } },
            onMessage = { m -> pending?.complete(m) })
        link.start()
    }

    private val HOWTO = "SPIN SCAN: hold phone with BOTH hands in front of your chest, camera forward. " +
        "Stand on one spot and turn slowly one full circle (~15 s), tilting a little up and down.\n" +
        "Then walk to the pin and use LIVE: touch the phone to each drawer — smallest number wins."

    private fun startCamera(view: PreviewView) {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            val provider = f.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun reset() {
        live = false; liveBtn.text = "LIVE"
        overlay.fix = null; overlay.invalidate(); big.text = ""
        status.text = HOWTO
    }

    // ---------------- spin scan ----------------
    private fun spin() {
        if (busy) return
        if (!link.connected) { status.text = "Not connected to hidden phone yet."; return }
        live = false; liveBtn.text = "LIVE"
        busy = true
        lifecycleScope.launch {
            for (i in 3 downTo 1) { big.text = "$i"; delay(700) }
            big.text = "TURN ↻"
            status.text = "Turn slowly one full circle… (~15 s)"
            val msg = withContext(Dispatchers.Default) { spinMeasure() }
            big.text = ""
            status.text = msg
            busy = false
        }
    }

    private suspend fun spinMeasure(): String {
        val res = exchange(SPIN_BEEPS) ?: return lastError
        val (rec, ranges) = res
        if (ranges.size < 6) return "Only ${ranges.size} beeps matched. Move closer / open the drawer a bit and scan again."
        val snapshot = synchronized(history) { ArrayList(history) }
        val dirs = ranges.map { r ->
            val tNs = rec.startNanos + (r.finderSample / Dsp.FS * 1e9).toLong()
            val m = snapshot.minByOrNull { kotlin.math.abs(it.first - tNs) }?.second ?: rot
            val v = doubleArrayOf(-m[2].toDouble(), -m[5].toDouble(), -m[8].toDouble())
            val n = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]); DoubleArray(3) { v[it] / n }
        }
        // heading coverage check
        val heads = dirs.map { Math.toDegrees(atan2(it[0], it[1])) }.map { (it + 360) % 360 }.sorted()
        var maxGap = 360 - heads.last() + heads.first()
        for (i in 1 until heads.size) maxGap = maxOf(maxGap, heads[i] - heads[i - 1])
        val fix = Locator.solve(dirs, ranges.map { it.distance })
            ?: return "Could not solve. Scan again turning a full circle."
        withContext(Dispatchers.Main) { overlay.fix = fix; overlay.invalidate() }
        val dist = sqrt(fix.target.sumOf { it * it })
        val conf = when {
            maxGap > 150 -> "⚠ You didn't turn far enough — turn a FULL circle for a reliable pin."
            fix.rmsCm > 12 -> "⚠ Noisy fit (±%.0f cm). Scan again, turning smoothly.".format(fix.rmsCm)
            else -> "Good fit (±%.0f cm).".format(fix.rmsCm)
        }
        return "Pin placed · %.2f m away · %d/%d beeps used\n%s\nTip: walk 1 m from the pin and spin again for more precision, then use LIVE."
            .format(dist, fix.used, SPIN_BEEPS, conf)
    }

    // ---------------- live distance ----------------
    private fun toggleLive() {
        if (live) { live = false; liveBtn.text = "LIVE"; return }
        if (!link.connected) { status.text = "Not connected to hidden phone yet."; return }
        live = true; liveBtn.text = "STOP"
        lifecycleScope.launch {
            while (live) {
                if (!busy) {
                    busy = true
                    val r = withContext(Dispatchers.Default) { exchange(LIVE_BEEPS) }
                    if (r != null && r.second.isNotEmpty()) {
                        val ds = r.second.map { it.distance }.sorted()
                        big.text = "%.2f m".format(ds[ds.size / 2])
                        status.text = "LIVE: touch the phone to each drawer / shelf. Smallest number = the phone is there."
                    } else status.text = lastError
                    busy = false
                }
                delay(150)
            }
        }
    }

    // ---------------- one ranging exchange ----------------
    @Volatile private var lastError = ""

    private suspend fun exchange(n: Int): Pair<Recording, List<Dsp.Range>>? {
        val reply = CompletableDeferred<String>()
        pending = reply
        val rec = AudioIO.session(this, finder = true, n = n, totalMs = Dsp.finderTotalMs(n)) {
            link.send("START:$n")
        }
        val r = withTimeoutOrNull(25000) { reply.await() }
        if (r == null) { lastError = "No reply from hidden phone. Is its app open (v3)?"; return null }
        if (r.startsWith("ERR:")) { lastError = "Hidden phone: ${r.removePrefix("ERR:")}"; return null }
        val h = Dsp.decode(r.removePrefix("RES:"))
        val f = Dsp.analyse(rec.samples, ownIsFinder = true, n = n)
        if (f.own.size < n / 2) { lastError = "Finder can't hear its own beeps. Turn volume up."; return null }
        if (h.own.size < n / 2) { lastError = "Hidden phone can't hear its own beeps. Its volume must be up."; return null }
        if (f.other.isEmpty() || h.other.isEmpty()) {
            lastError = "Phones can't hear each other (finder heard ${f.other.size}, hidden heard ${h.other.size}). Move closer."
            return null
        }
        val ranges = Dsp.pair(f, h, n)
        if (ranges.isEmpty()) { lastError = "Beeps heard but could not be matched. Try again."; return null }
        return rec to ranges
    }

    // ---------------- sensors ----------------
    override fun onResume() {
        super.onResume()
        val s = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        s?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun onPause() { sensors.unregisterListener(this); live = false; super.onPause() }

    override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rot, e.values)
        synchronized(history) {
            history.add(e.timestamp to rot.copyOf())
            while (history.size > 4000) history.removeAt(0)
        }
        overlay.rot = rot
        overlay.invalidate()
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    override fun onDestroy() { live = false; link.stop(); super.onDestroy() }
}
