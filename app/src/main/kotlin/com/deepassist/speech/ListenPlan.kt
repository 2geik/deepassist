package com.deepassist.speech

import java.util.BitSet

/**
 * Decides, frame by frame, what a listen does next: decode a stretch, stop because the user is done, or
 * go on. [LocalStt] feeds it the microphone's speech flags and the decoded words and carries out what
 * [next] says. All times are frames of 40 ms of audio, not the clock: on a phone busy with something
 * else a decode comes late, but the user is not cut off for it.
 *
 * Decoding is the expensive part, so it is done
 *  - at every pause (0.24 s of silence): the text that counts;
 *  - now and then while the user talks, for the text on the screen, at most a quarter of the time;
 *  - while the assistant itself speaks (barge-in, [echo]) only over the last seconds, until [echo]
 *    judges what is heard to be the user and not the answer coming back.
 *
 * In silence nothing is decoded at all.
 *
 * Pure Kotlin so it is unit-tested on the JVM.
 */
internal class ListenPlan(private val echo: EchoFilter? = null) {

    enum class Kind { PAUSE, DRAFT, RETRY, SPLIT, GATE, LAST }

    sealed interface Step {
        data object Wait : Step

        data class Decode(val from: Long, val to: Long, val kind: Kind, val speechEnd: Long) : Step

        data class Done(val text: String) : Step

        data object NoSpeech : Step
    }

    /** What the last decode told. */
    enum class News { NONE, TEXT, BARGE_IN }

    var frames = 0L
        private set

    /** Still only hearing the answer itself. */
    var gated = echo != null
        private set

    /** Frames since somebody last spoke. */
    val quiet: Long get() = frames - speechEnd

    /** The request so far. */
    val text: String get() = listOf(settled, current).filter { it.isNotEmpty() }.joinToString(" ")

    private var base = 0L // the request's time limits count from here
    private var from = NONE // first frame of the stretch being listened to
    private var floor = 0L // nothing before this frame is looked at again
    private var speechEnd = 0L // after the last frame of speech
    private val speech = BitSet() // every frame with speech in it
    private var loudest = 0

    private var settled = "" // earlier stretches of a long request, final
    private var current = "" // this stretch
    private var end = TurnEnd.OPEN
    private var coveredTo = NONE // the speechEnd that `current` was decoded for at a pause
    private var wordless = 0 // frames of "speech" since the last word that a decode has looked at
    private var lastTo = 0L // the last decode heard up to here
    private var decodedAt = 0L
    private var decodeTook = 0L
    private var blankAt = NONE // a pause whose text came out empty once
    private var closing = false // the time is up and the last words are being decoded

    /** One frame from the microphone: whether somebody speaks in it, and its loudest sample. */
    fun onFrame(speech: Boolean, peak: Int) {
        val f = frames++
        // A TV across the room must not keep the request open once the user, much louder, has finished
        if (!speech || (text.isNotEmpty() && peak * FAINT < loudest)) return
        if (from == NONE) from = maxOf(floor, f - LEAD)
        if (peak > loudest) loudest = peak
        this.speech.set(f.toInt())
        speechEnd = f + 1
    }

    /** Frames with speech from [a] until [b]. */
    private fun spoken(a: Long, b: Long): Int =
        if (b <= a) 0 else speech.get(a.toInt(), b.toInt()).cardinality()

    fun next(): Step {
        if (gated) return nextGated()

        // Long request: what was said before this pause is final, and only the rest is decoded from now on
        if (coveredTo != NONE && speechEnd > coveredTo && from != NONE) {
            val length = coveredTo - from
            if (current.isNotEmpty() && (length >= SETTLE_ANY || (length >= SETTLE_DONE && end == TurnEnd.DONE))) {
                settle(current, coveredTo + 1)
            }
        }

        val open = from != NONE
        if (open && quiet >= PAUSE && coveredTo != speechEnd) {
            // The audio stops shortly after the speech: more silence makes the last word worse
            val to = minOf(frames, speechEnd + PAUSE + 2)
            return Step.Decode(from, to, if (blankAt == speechEnd) Kind.RETRY else Kind.PAUSE, speechEnd)
        }
        if (frames - base >= LONGEST) {
            if (open && !closing) {
                closing = true
                return Step.Decode(from, frames, Kind.LAST, speechEnd)
            }
            return if (text.isEmpty()) Step.NoSpeech else Step.Done(text)
        }

        if (text.isNotEmpty() && (!open || coveredTo == speechEnd)) {
            if (quiet * FRAME_MS >= end.silenceMs) return Step.Done(text)
        } else if (text.isNotEmpty() && wordless >= NO_NEW_WORDS) {
            // Music or noise goes on, but nobody has said a word for a while
            return Step.Done(text)
        }
        if (text.isEmpty()) {
            val waited = frames - base
            if ((waited >= NO_SPEECH && !open) || waited >= NO_WORDS) return Step.NoSpeech
        }
        if (open && quiet < PAUSE) {
            if (frames - from >= SPLIT) return Step.Decode(from, frames, Kind.SPLIT, speechEnd)
            if (spoken(maxOf(from, lastTo), frames) >= DRAFT_VOICED && frames - decodedAt >= maxOf(DRAFT_EVERY, decodeTook * 3)) {
                return Step.Decode(from, frames, Kind.DRAFT, speechEnd)
            }
        }
        return Step.Wait
    }

    private fun nextGated(): Step {
        if (from == NONE) return Step.Wait
        val covered = coveredTo == speechEnd
        if (covered && quiet >= GATE_RESET) {
            forget(frames)
            return Step.Wait
        }
        val due = if (quiet >= PAUSE) !covered else spoken(maxOf(from, lastTo), frames) >= GATE_VOICED && frames - decodedAt >= maxOf(GATE_EVERY, decodeTook * 2)
        if (!due) return Step.Wait
        return Step.Decode(maxOf(from, frames - GATE_WINDOW), minOf(frames, speechEnd + PAUSE + 2), Kind.GATE, speechEnd)
    }

    /** The words of [step]; asks for them began at frame [askedAt]. */
    fun onDecoded(step: Step.Decode, words: List<HeardWord>, askedAt: Long): News {
        decodeTook = frames - askedAt
        decodedAt = frames
        val before = lastTo
        lastTo = step.to
        wordless = words.lastOrNull()?.let { spoken(it.to, step.to) } ?: (wordless + spoken(maxOf(before, step.from), step.to))
        val heard = words.joinToString(" ") { it.text }.trim()
        if (step.kind == Kind.GATE) return onGate(step, words)
        when (step.kind) {
            Kind.SPLIT -> {
                split(words)
                return if (heard.isEmpty()) News.NONE else News.TEXT
            }
            Kind.DRAFT, Kind.LAST -> {
                // Hearing nothing says nothing about the words before it
                if (heard.isEmpty()) return News.NONE
                current = heard
            }
            else -> {
                if (heard.isEmpty()) {
                    if (step.kind == Kind.PAUSE && spoken(step.from, step.to) >= RETRY_VOICED) {
                        blankAt = step.speechEnd
                    } else if (speechEnd == step.speechEnd) {
                        // A cough, a door: not a word. What was said before still stands
                        val before = current
                        forget(step.to)
                        settled = listOf(settled, before).filter { it.isNotEmpty() }.joinToString(" ")
                    } else {
                        coveredTo = step.speechEnd
                    }
                    return News.NONE
                }
                current = heard
                coveredTo = step.speechEnd
                end = TurnEnd.of(heard)
            }
        }
        return News.TEXT
    }

    private fun onGate(step: Step.Decode, words: List<HeardWord>): News {
        coveredTo = step.speechEnd
        // A window that starts inside a word makes up a new one there
        val whole = if (step.from > from && words.size > 1) words.drop(1) else words
        val heard = whole.joinToString(" ") { it.text }
        val verdict = echo!!.judge(heard)
        if (!verdict.isUser) return News.NONE
        gated = false
        base = frames
        // From here on only the user's own words are decoded: the end of the answer before them is left out
        val rest = echo.dropWords(heard, verdict.echoPrefix)
        val first = whole.getOrNull(whole.size - rest.split(' ').count { it.isNotBlank() }) ?: whole.first()
        from = maxOf(first.from - 2, step.from)
        floor = from
        loudest = 0 // so far it was the answer's own loudness
        current = rest
        end = TurnEnd.of(rest)
        // The text at a pause must be the careful kind, not the gate's quick guess
        coveredTo = NONE
        return News.BARGE_IN
    }

    /** Nobody paused for a long time: cut between two words, at the longest gap of its second half. */
    private fun split(words: List<HeardWord>) {
        val last = words.lastOrNull()?.to ?: return forget(frames)
        // In the second half, or little would be gained; the very end may still change
        val gaps = (1 until words.size).filter { words[it].from <= last - SPLIT_KEEP && words[it].from > (from + last) / 2 }
        val at = gaps.maxWithOrNull(compareBy({ words[it].from - words[it - 1].to }, { it }))
        if (at == null) {
            settle(words.joinToString(" ") { it.text }, frames)
        } else {
            val cut = (words[at - 1].to + words[at].from) / 2
            settle(words.take(at).joinToString(" ") { it.text }, cut)
            from = cut
            current = words.drop(at).joinToString(" ") { it.text }
        }
    }

    private fun settle(text: String, at: Long) {
        settled = listOf(settled, text.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        current = ""
        coveredTo = NONE
        from = at
        floor = at
    }

    /** The stretch so far held nothing: wait for the next sound. */
    private fun forget(at: Long) {
        from = NONE
        floor = at
        coveredTo = NONE
        current = ""
    }

    /** Audio before this frame is never decoded again. */
    val keepFrom: Long get() = when {
        gated -> maxOf(0, frames - 4 * GATE_WINDOW) // a slow decode may still find the user back there
        from == NONE -> maxOf(0, frames - LEAD)
        else -> from
    }

    companion object {
        const val FRAME_MS = 40

        private const val NONE = -1L
        private const val LEAD = 8L // 0.32 s before speech was noticed

        /** 0.24 s of silence: decode what was said. Whether that ends the request is [TurnEnd]'s to say. */
        const val PAUSE = 6L

        private const val DRAFT_VOICED = 12 // 0.5 s: from less the model guesses
        private const val DRAFT_EVERY = 20L // 0.8 s
        private const val RETRY_VOICED = 8

        const val NO_SPEECH = 150L // 6 s without a sound
        const val NO_WORDS = 300L // 12 s of noise without a word
        const val LONGEST = 1_000L // 40 s in all
        private const val NO_NEW_WORDS = 75 // 3 s

        private const val SETTLE_DONE = 150L // 6 s, at a sentence's end
        private const val SETTLE_ANY = 300L // 12 s, at any pause
        private const val SPLIT = 450L // 18 s without a pause
        private const val SPLIT_KEEP = 38L // 1.5 s

        /** Speech this many times fainter than the user's loudest is somebody else. */
        private const val FAINT = 12

        private const val GATE_VOICED = 8
        private const val GATE_EVERY = 15L // 0.6 s
        private const val GATE_WINDOW = 75L // 3 s
        private const val GATE_RESET = 15L
    }
}
