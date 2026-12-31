package com.deepassist.speech

import com.deepassist.speech.ListenPlan.Kind
import com.deepassist.speech.ListenPlan.News
import com.deepassist.speech.ListenPlan.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenPlanTest {

    /** Words said at given times (s); a decode "hears" those that end inside its stretch. */
    private class Speech(vararg said: Triple<Double, Double, String>) {
        val words = said.map { (a, b, w) -> HeardWord(w, (a * 25).toLong(), (b * 25).toLong()) }
        fun at(f: Long) = words.any { f in it.from until it.to }
    }

    private class Outcome(val result: Step, val at: Double, val decodes: List<Step.Decode>, val bargeInAt: Double?, val texts: List<String>)

    /**
     * Runs a whole listen frame by frame. [slow]: a decode takes this share of the audio it covers.
     * [noise]: seconds in which the speech detector fires without any word.
     */
    private fun run(
        speech: Speech,
        slow: Double = 0.3,
        echo: EchoFilter? = null,
        noise: ClosedFloatingPointRange<Double>? = null,
        peak: (Long) -> Int = { 8_000 },
        seconds: Double = 70.0
    ): Outcome {
        val plan = ListenPlan(echo)
        val decodes = ArrayList<Step.Decode>()
        val texts = ArrayList<String>()
        var running: Step.Decode? = null
        var askedAt = 0L
        var ready = 0L
        var bargeInAt: Double? = null
        for (f in 0 until (seconds * 25).toLong()) {
            plan.onFrame(speech.at(f) || noise != null && f / 25.0 in noise, peak(f))
            running?.let { step ->
                if (plan.frames < ready) return@let
                val news = plan.onDecoded(step, speech.words.filter { it.from >= step.from && it.to <= step.to }, askedAt)
                if (news == News.BARGE_IN) bargeInAt = plan.frames / 25.0
                if (!plan.gated && plan.text.isNotEmpty()) texts += plan.text
                running = null
            }
            if (running == null) when (val step = plan.next()) {
                is Step.Decode -> {
                    assertTrue("nothing is decoded twice over dropped audio", step.from >= plan.keepFrom || plan.gated)
                    decodes += step
                    running = step
                    askedAt = plan.frames
                    ready = plan.frames + ((step.to - step.from) * slow).toLong() + 1
                }
                is Step.Done, Step.NoSpeech -> return Outcome(step, plan.frames / 25.0, decodes, bargeInAt, texts)
                Step.Wait -> Unit
            }
        }
        return Outcome(Step.Wait, seconds, decodes, bargeInAt, texts)
    }

    private fun words(start: Double, vararg w: String, each: Double = 0.4) =
        w.mapIndexed { i, s -> Triple(start + i * each, start + (i + 1) * each, s) }.toTypedArray()

    private fun Outcome.text() = (result as Step.Done).text

    @Test
    fun aShortRequestEndsSoonAfterIt() {
        val o = run(Speech(*words(1.0, "Saat", "kaç?")))
        assertEquals("Saat kaç?", o.text())
        assertEquals(1.8 + 1.0, o.at, 0.1)
    }

    @Test
    fun aPauseInTheMiddleOfASentenceDoesNotCutIt() {
        for (pause in listOf(0.5, 1.0, 1.5, 2.2)) {
            val o = run(Speech(*words(1.0, "Murat'a"), *words(1.4 + pause, "akşam", "geliyorum", "diye"), *words(2.6 + 2 * pause, "mesaj", "yaz.")))
            assertEquals("pause $pause", "Murat'a akşam geliyorum diye mesaj yaz.", o.text())
        }
    }

    @Test
    fun aSecondSentenceSoonAfterTheFirstBelongsToTheRequest() {
        val o = run(Speech(*words(1.0, "Murat'a", "mesaj", "yaz."), *words(3.0, "Akşam", "geliyorum.")))
        assertEquals("Murat'a mesaj yaz. Akşam geliyorum.", o.text())
    }

    @Test
    fun aSlowPhoneNeverCutsTheUserOff() {
        val speech = Speech(*words(1.0, "Murat'a", "mesaj", "yaz."), *words(3.0, "Akşam", "geliyorum."), *words(4.6, "Beklemesinler."))
        assertEquals("Murat'a mesaj yaz. Akşam geliyorum. Beklemesinler.", run(speech, slow = 1.5).text())
    }

    @Test
    fun aLongDictationIsKeptWholeAndNotDecodedAgainAndAgain() {
        val sentences = (0 until 6).flatMap { i -> words(1.0 + i * 5.0, "bir$i", "iki$i", "üç$i", "dört$i", "beş$i", "geliyorum.", each = 0.7).toList() }
        val o = run(Speech(*sentences.toTypedArray()))
        assertEquals(sentences.joinToString(" ") { it.third }, o.text())
        assertTrue("stretches stay short", o.decodes.all { it.to - it.from < 20 * 25 })
    }

    @Test
    fun speechWithoutAnyPauseIsSplitBetweenWords() {
        val all = (0 until 60).map { "kelime$it" }
        val o = run(Speech(*words(1.0, *all.toTypedArray(), "yaz.", each = 0.5)))
        assertEquals((all + "yaz.").joinToString(" "), o.text())
        assertTrue(o.decodes.any { it.kind == Kind.SPLIT })
    }

    @Test
    fun theLongestListenStillGivesItsText() {
        val all = (0 until 150).map { "kelime$it" }
        val o = run(Speech(*words(1.0, *all.toTypedArray(), each = 0.4)))
        assertEquals("${o.decodes}", ListenPlan.LONGEST / 25.0, o.at, 13.0)
        assertTrue(o.text().startsWith("kelime0 kelime1 "))
        assertTrue("the last words are there too", o.text().split(' ').size >= 90)
    }

    @Test
    fun silenceEndsWithoutADecode() {
        val o = run(Speech())
        assertEquals(Step.NoSpeech, o.result)
        assertEquals(6.0, o.at, 0.1)
        assertEquals(emptyList<Step.Decode>(), o.decodes)
    }

    @Test
    fun aCoughIsNotTheRequest() {
        val o = run(Speech(*words(3.0, "Feneri", "aç.")), noise = 0.5..0.8)
        assertEquals("Feneri aç.", o.text())
    }

    @Test
    fun noiseWithoutWordsEnds() {
        val o = run(Speech(), noise = 0.5..60.0)
        assertEquals(Step.NoSpeech, o.result)
        assertEquals(12.0, o.at, 4.0)
    }

    @Test
    fun musicAfterTheRequestDoesNotKeepItOpen() {
        val o = run(Speech(*words(1.0, "Müziği", "kapat.")), noise = 1.8..60.0)
        assertEquals("Müziği kapat.", o.text())
        assertTrue("ended at ${o.at}", o.at < 9)
    }

    @Test
    fun aFaintTelevisionDoesNotKeepTheRequestOpen() {
        val tv = words(2.4, *Array(60) { "haber$it" })
        val o = run(Speech(*words(1.0, "Saat", "kaç?"), *tv), peak = { f -> if (f < 2.0 * 25) 9_000 else 400 }, slow = 0.1)
        assertTrue(o.text(), o.text().startsWith("Saat kaç?"))
        assertTrue("ended at ${o.at}", o.at < 4.5)
    }

    @Test
    fun decodingTakesASmallShareOfTheTimeOnASlowPhone() {
        val all = (0 until 40).map { "kelime$it" }
        val slow = 0.5
        val o = run(Speech(*words(1.0, *all.toTypedArray(), "yaz.", each = 0.4)), slow = slow)
        val busy = o.decodes.sumOf { (it.to - it.from) * slow } / 25
        val needed = (o.at - 1) * slow // every second once
        assertTrue("busy $busy s, needed $needed s", busy < needed + o.at * 0.25)
    }

    private val answer = "Ankara Türkiye'nin başkentidir ve nüfusu beş milyonu geçer. Şehirde birçok müze ve üniversite bulunur."
    private fun spoken(start: Double) = words(start, *answer.split(' ').toTypedArray())

    @Test
    fun theAnswersOwnVoiceIsNotTheUser() {
        val o = run(Speech(*spoken(0.2), *spoken(6.5)), echo = EchoFilter(answer), seconds = 20.0)
        assertEquals(null, o.bargeInAt)
        assertEquals("the listen goes on without a time limit", Step.Wait, o.result)
    }

    @Test
    fun theUserCutsInWithOneWord() {
        val o = run(Speech(*spoken(0.2).take(8).toTypedArray(), *words(3.8, "Dur.")), echo = EchoFilter(answer))
        assertTrue("barge-in at ${o.bargeInAt}", o.bargeInAt!! < 5.6)
        assertEquals("Dur.", o.text())
    }

    @Test
    fun onlyTheUsersWordsAreLeftOfABargeIn() {
        val o = run(
            Speech(*spoken(0.2).take(6).toTypedArray(), *words(2.7, "bunu", "boşver", "Murat'ı"), *words(5.0, "ara.")),
            echo = EchoFilter(answer)
        )
        assertEquals("bunu boşver Murat'ı ara.", o.text())
    }

    @Test
    fun aSlowPhoneKeepsTheStartOfABargeIn() {
        val o = run(Speech(*words(4.0, "bunu", "boşver", "Murat'ı", "ara.")), slow = 1.2, echo = EchoFilter(answer))
        assertEquals("bunu boşver Murat'ı ara.", o.text())
    }

    @Test
    fun aRecognizerThatHearsNothingInRealSpeechIsAskedOnceMore() {
        val plan = ListenPlan()
        repeat(40) { plan.onFrame(it in 5..24, 8_000) }
        val first = plan.next() as Step.Decode
        assertEquals(Kind.PAUSE, first.kind)
        plan.onDecoded(first, emptyList(), plan.frames)
        val second = plan.next() as Step.Decode
        assertEquals(Kind.RETRY, second.kind)
        assertEquals(News.TEXT, plan.onDecoded(second, listOf(HeardWord("Evet.", 6, 20)), plan.frames))
        assertEquals("Evet.", plan.text)
        assertFalse(plan.gated)
    }
}
