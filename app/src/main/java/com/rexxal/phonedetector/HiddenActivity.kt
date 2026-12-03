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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status = TextView(this).apply { textSize = 20f; gravity = Gravity.CENTER; text = "Starting…" }
        setContentView(status)
        AudioIO.maxVolume(this)
        link = Link(this, intent.getStringExtra("code") ?: "", hidden = true,
            onState = { s -> runOnUiThread { status.text = "HIDDEN phone\n\n$s" } },
            onMessage = { m -> if (m == "START") respond() })
        link.start()
    }

    private fun respond() {
        if (busy) return
        busy = true
        thread {
            try {
                val rec = AudioIO.session(this, totalMs = 2000, playAtMs = 1200, up = false, stereo = false)
                val b = Dsp.detect(rec.mono, Dsp.chirp(false))   // our own chirp (loud)
                val a = b?.let { Dsp.detect(Dsp.blank(rec.mono, it.index), Dsp.chirp(true)) } // finder's chirp
                if (a != null && b != null) link.send("RES:${b.index - a.index}:${minOf(a.quality, b.quality)}")
                else link.send("ERR:${if (a == null) "hidden phone could not hear finder" else "hidden phone could not hear itself"}")
            } catch (e: Exception) {
                link.send("ERR:${e.message}")
            } finally { busy = false }
        }
    }

    override fun onDestroy() { link.stop(); super.onDestroy() }
}
