package com.deepassist.speech

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/**
 * The whole listening path with the real recognizer over recordings, on this computer. Skipped unless
 * asked for:
 *
 *     tools/tinyasr/build.sh --host
 *     STT_AUDIO=/path/to/wavs ./gradlew testDebugUnitTest --rerun --tests '*LocalSttAudioTest*'
 *
 * STT_AUDIO: a folder of 16 kHz mono WAV files. Writes heard.tsv there: file, text, when the listen
 * ended after the last sound (s), decodes. STT_SPEED (default 8) plays them that much faster than real,
 * and STT_SLOW (default 0.3) makes a decode take that share of its audio, as on a slow phone.
 */
class LocalSttAudioTest {

    private val dir = System.getenv("STT_AUDIO")?.let(::File)
    private val speed = System.getenv("STT_SPEED")?.toDouble() ?: 8.0
    private val slow = System.getenv("STT_SLOW")?.toDouble() ?: 0.3
    private val native = File("../tools/tinyasr/build/host").listFiles()?.firstOrNull { it.extension == "dylib" || it.extension == "so" }

    @Before
    fun setUp() {
        assumeTrue(dir != null && native != null)
        System.load(native!!.absolutePath)
    }

    private inner class Playback(file: File) : Microphone {
        val pcm = samples(file)
        var frames = 0
        private val start = System.nanoTime()
        override fun read(): ShortArray {
            val at = frames * Mic.FRAME - LEAD
            frames++
            val due = start + (frames * 40_000_000L / speed).toLong()
            while (true) {
                val left = due - System.nanoTime()
                if (left <= 0) break
                Thread.sleep(left / 1_000_000, (left % 1_000_000).toInt())
            }
            return ShortArray(Mic.FRAME) { pcm.getOrElse(at + it) { ((Math.random() - 0.5) * 30).toInt().toShort() } }
        }
        override fun stop() = Unit
        override fun release() = Unit
    }

    private inner class Real : Recognizer {
        private val assets = File("src/main/assets/tinyasr")
        private val engine = File(assets, "tr-az.tzf").let { m ->
            val v = File(assets, "silero_vad.onnx")
            TinyAsrNative.load(m.path, 0, m.length(), v.path, 0, v.length())
        }
        var decodes = 0

        override suspend fun open(): Recognizer.Ear {
            val ear = TinyAsrNative.ear(engine)
            return object : Recognizer.Ear {
                override fun push(frame: ShortArray) = TinyAsrNative.push(ear, frame, frame.size) == 1
                override suspend fun decode(from: Long, to: Long, draft: Boolean, tail: Boolean, beside: Boolean): List<HeardWord> {
                    decodes++
                    val began = System.nanoTime()
                    val lines = CompletableDeferred<String?>()
                    worker.execute { lines.complete(TinyAsrNative.decode(ear, from, to, if (draft) 1 else 4, tail, 0)) }
                    val words = TinyAsr.parse(lines.await()!!)
                    delay((((to - from) * 40 * slow) / speed - (System.nanoTime() - began) / 1e6).toLong().coerceAtLeast(0))
                    return words
                }
                override fun dropBefore(frame: Long) = TinyAsrNative.dropBefore(ear, frame)
                override fun close() = Unit
            }
        }
    }

    private val worker = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }

    @Test
    fun recordings() = runBlocking {
        val real = Real()
        val out = StringBuilder()
        for (file in dir!!.listFiles()!!.filter { it.extension == "wav" }.sorted()) {
            real.decodes = 0
            val mic = Playback(file)
            val result = LocalStt(real) { mic }.listen({ }, { })
            val after = (mic.frames * Mic.FRAME - LEAD - mic.pcm.size) / 16_000.0
            val text = (result as? SttResult.Final)?.text ?: "(${result.javaClass.simpleName})"
            out.append("${file.name}\t$text\t${"%.2f".format(java.util.Locale.ROOT, after)}\t${real.decodes}\n")
        }
        File(dir, "heard.tsv").writeText(out.toString())
    }

    private companion object {
        const val LEAD = 8_000

        fun samples(file: File): ShortArray {
            val b = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            var at = 12
            var bits = 16
            while (true) {
                val id = String(b.array(), at, 4, Charsets.US_ASCII)
                val size = b.getInt(at + 4)
                if (id == "fmt ") bits = b.getShort(at + 22).toInt()
                if (id == "data") {
                    val n = minOf(size, b.capacity() - at - 8)
                    return if (bits == 32) ShortArray(n / 4) { (b.getFloat(at + 8 + it * 4) * 32767).toInt().toShort() }
                    else ShortArray(n / 2) { b.getShort(at + 8 + it * 2) }
                }
                at += 8 + size + (size and 1)
            }
        }
    }
}
