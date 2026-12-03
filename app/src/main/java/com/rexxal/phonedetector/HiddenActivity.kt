package com.rexxal.phonedetector

import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

/** The phone being searched for. Keep this screen open (it can be in a drawer). */
class HiddenActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var link: Link
    @Volatile private var busy = false
    private var state = "Starting…"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status = TextView(this).apply { textSize = 20f; gravity = Gravity.CENTER }
        setContentView(status)
        show("Starting…")
        AudioIO.maxVolume(this)
        link = Link(this, intent.getStringExtra("code") ?: "", hidden = true,
            onState = { s -> show(s) },
            onMessage = { m -> if (m.startsWith("START:")) respond(m.removePrefix("START:").toInt()) })
        link.start()
    }

    private fun show(s: String) { state = s; runOnUiThread { status.text = "HIDDEN phone (v3)\n\n$s" } }

    private fun respond(n: Int) {
        if (busy) return
        busy = true
        thread {
            try {
                show("Beeping…")
                val rec = AudioIO.session(this, finder = false, n = n, totalMs = Dsp.hiddenTotalMs(n))
                val a = Dsp.analyse(rec.samples, ownIsFinder = false, n = n)
                link.send("RES:" + Dsp.encode(a))
                show("Connected · heard ${a.other.size}/$n finder beeps")
            } catch (e: Exception) {
                link.send("ERR:${e.message}")
            } finally { busy = false }
        }
    }

    override fun onDestroy() { link.stop(); super.onDestroy() }
}
