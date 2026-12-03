package com.rexxal.phonedetector

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var code: EditText
    private var next: Class<*>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(pad, pad, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "Advance Phone Detector"; textSize = 26f; gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "Use the same secret code on both phones."; gravity = Gravity.CENTER
            setPadding(0, pad / 2, 0, pad)
        })
        code = EditText(this).apply {
            hint = "Secret code"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        root.addView(code)
        root.addView(Button(this).apply {
            text = "This is the HIDDEN phone"
            setOnClickListener { go(HiddenActivity::class.java) }
        })
        root.addView(Button(this).apply {
            text = "This is the FINDER phone (camera)"
            setOnClickListener { go(FinderActivity::class.java) }
        })
        setContentView(root)
    }

    private fun perms(): Array<String> {
        val p = mutableListOf(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 31) p += listOf(
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT
        )
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.NEARBY_WIFI_DEVICES
        return p.toTypedArray()
    }

    private fun go(target: Class<*>) {
        if (code.text.isBlank()) { Toast.makeText(this, "Enter a secret code", Toast.LENGTH_SHORT).show(); return }
        next = target
        val missing = perms().filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) launch() else requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(rc, p, r)
        if (r.all { it == PackageManager.PERMISSION_GRANTED }) launch()
        else Toast.makeText(this, "All permissions are needed", Toast.LENGTH_LONG).show()
    }

    private fun launch() {
        startActivity(Intent(this, next!!).putExtra("code", code.text.toString()))
    }
}
