package com.rexxal.phonedetector

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import kotlin.concurrent.thread

/** Mono recording plus the clock time (elapsedRealtimeNanos) of sample 0. */
class Recording(val samples: FloatArray, val startNanos: Long)

object AudioIO {

    fun maxVolume(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
    }

    /**
     * Records [totalMs] while playing this phone's chirp train. Each phone records its
     * own chirps too, so speaker latency and clock offsets cancel (BeepBeep).
     */
    @SuppressLint("MissingPermission")
    fun session(ctx: Context, finder: Boolean, n: Int, totalMs: Int, onStarted: () -> Unit = {}): Recording {
        val fs = Dsp.FS
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val unprocessed = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val source = if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED
                     else MediaRecorder.AudioSource.VOICE_RECOGNITION   // least processing otherwise
        val minBuf = AudioRecord.getMinBufferSize(fs, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(source, fs, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, fs * 2))

        val pcm = Dsp.train(finder, n)
        val trackBuf = maxOf(AudioTrack.getMinBufferSize(fs, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), fs)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(fs).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(trackBuf)
            .build()

        val frames = fs * totalMs / 1000
        val buf = ShortArray(frames)
        var startNanos = 0L
        var player: Thread? = null
        try {
            rec.startRecording()
            startNanos = SystemClock.elapsedRealtimeNanos()
            onStarted()
            track.play()
            // one continuous stream -> chirp spacing is exact (DAC clock)
            player = thread { var off = 0; while (off < pcm.size) { val w = track.write(pcm, off, pcm.size - off); if (w <= 0) break; off += w } }
            var read = 0
            while (read < buf.size) {
                val r = rec.read(buf, read, minOf(4096, buf.size - read))
                if (r <= 0) break
                read += r
            }
        } finally {
            rec.stop(); rec.release()
            player?.join(2000)
            track.stop(); track.release()
        }
        val scale = 1f / Short.MAX_VALUE
        return Recording(FloatArray(frames) { buf[it] * scale }, startNanos)
    }
}
