package com.deepassist.debug

import android.os.SystemClock
import com.deepassist.speech.Mic
import com.deepassist.speech.Microphone
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A recording in place of the microphone, at the pace of real speech: [delayMs] of silence, the
 * recording, then silence for as long as somebody listens. With [under] it is added to the real one.
 */
class WavMicrophone(file: File, delayMs: Long, private val under: Microphone?) : Microphone {

    private val pcm: ShortArray = run {
        val bytes = file.readBytes()
        // The samples start after the "data" header
        var at = 12
        while (at + 8 < bytes.size && String(bytes, at, 4, Charsets.US_ASCII) != "data") {
            at += 8 + ByteBuffer.wrap(bytes, at + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        }
        ShortArray((bytes.size - at - 8).coerceAtLeast(0) / 2).also {
            ByteBuffer.wrap(bytes, at + 8, it.size * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it)
        }
    }
    private var at = -(delayMs * Mic.RATE / 1000).toInt()
    private var startedAt = 0L
    private var frames = 0L

    override fun read(): ShortArray? {
        if (startedAt == 0L) startedAt = SystemClock.elapsedRealtime()
        val frame = if (under != null) under.read() ?: return null else ShortArray(Mic.FRAME)
        for (i in frame.indices) {
            val sample = pcm.getOrElse(at + i) { 0 }
            frame[i] = (frame[i] + sample).coerceIn(-32768, 32767).toShort()
        }
        at += Mic.FRAME
        frames++
        if (under == null) {
            // The frame is there once it has been said
            val wait = startedAt + frames * Mic.FRAME * 1000L / Mic.RATE - SystemClock.elapsedRealtime()
            if (wait > 0) Thread.sleep(wait)
        }
        return frame
    }

    override fun stop() {
        under?.stop()
    }

    override fun release() {
        under?.release()
    }
}
