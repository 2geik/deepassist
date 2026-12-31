package com.deepassist.speech

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler

/** 16 kHz mono PCM16 in frames of 40 ms, what the recognizer takes. */
interface Microphone {
    /** The next frame; null once there is no more. */
    fun read(): ShortArray?

    fun stop()
    fun release()
}

/** The phone's microphone, echo cancelling when the phone has it. */
class Mic private constructor(private val recorder: AudioRecord) : Microphone {

    private var started = false

    override fun read(): ShortArray? {
        if (!started) {
            recorder.startRecording()
            started = true
        }
        val frame = ShortArray(FRAME)
        var filled = 0
        while (filled < FRAME) {
            val n = recorder.read(frame, filled, FRAME - filled)
            if (n <= 0) return null
            filled += n
        }
        return frame
    }

    override fun stop() {
        runCatching { recorder.stop() }
    }

    override fun release() {
        runCatching { recorder.release() }
    }

    companion object {
        const val RATE = 16_000
        const val FRAME = RATE * ListenPlan.FRAME_MS / 1000

        /** Null when the microphone can't be had. */
        @SuppressLint("MissingPermission")
        fun open(): Microphone? {
            val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) return null
            val rec = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    // A second: the phone may be busy speaking when it should be reading
                    maxOf(minBuf * 2, RATE * 2)
                )
            } catch (e: Exception) {
                return null
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return null
            }
            runCatching {
                if (AcousticEchoCanceler.isAvailable()) {
                    AcousticEchoCanceler.create(rec.audioSessionId)?.enabled = true
                }
            }
            return Mic(rec)
        }

        fun peak(buf: ShortArray, read: Int): Int {
            var peak = 0
            for (i in 0 until read) {
                val a = kotlin.math.abs(buf[i].toInt())
                if (a > peak) peak = a
            }
            return peak
        }
    }
}
