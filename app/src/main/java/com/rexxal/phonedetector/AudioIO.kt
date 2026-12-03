package com.rexxal.phonedetector

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder

class Recording(val left: FloatArray, val right: FloatArray?) {
    val mono: FloatArray by lazy {
        if (right == null) left else FloatArray(left.size) { (left[it] + right[it]) * 0.5f }
    }
}

object AudioIO {

    fun maxVolume(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
    }

    /**
     * Records [totalMs] of audio and plays one chirp [playAtMs] after recording starts.
     * Each phone records its OWN chirp too (BeepBeep self-recording), so playback
     * latency and clock offsets cancel out.
     */
    @SuppressLint("MissingPermission")
    fun session(
        ctx: Context, totalMs: Int, playAtMs: Int, up: Boolean, stereo: Boolean,
        onStarted: () -> Unit = {}
    ): Recording {
        val fs = Dsp.FS
        val chIn = if (stereo) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val nCh = if (stereo) 2 else 1
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val unprocessed = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val source = when {
            stereo -> MediaRecorder.AudioSource.CAMCORDER       // usually gives two physical mics
            unprocessed -> MediaRecorder.AudioSource.UNPROCESSED
            else -> MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
        val minBuf = AudioRecord.getMinBufferSize(fs, chIn, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(source, fs, chIn, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, fs * 2))

        val chirp = Dsp.chirp(up)
        val pad = fs * playAtMs / 1000
        val out = ShortArray(pad + chirp.size + fs / 10)
        for (i in chirp.indices) out[pad + i] = (chirp[i] * 0.95f * Short.MAX_VALUE).toInt().toShort()
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(fs)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(out.size * 2)
            .build()
        track.write(out, 0, out.size)

        val frames = fs * totalMs / 1000
        val buf = ShortArray(frames * nCh)
        try {
            rec.startRecording()
            onStarted()
            track.play()
            var read = 0
            while (read < buf.size) {
                val n = rec.read(buf, read, minOf(4096, buf.size - read))
                if (n <= 0) break
                read += n
            }
        } finally {
            rec.stop(); rec.release()
            track.stop(); track.release()
        }
        val scale = 1f / Short.MAX_VALUE
        return if (stereo) {
            Recording(
                FloatArray(frames) { buf[2 * it] * scale },
                FloatArray(frames) { buf[2 * it + 1] * scale }
            )
        } else Recording(FloatArray(frames) { buf[it] * scale }, null)
    }
}
