package com.deepassist.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CreditWatchTest {

    @Test
    fun paymentRequiredIsCredit() {
        assertTrue(CreditWatch.looksLikeCredit(402, null))
        assertTrue(CreditWatch.looksLikeCredit(402, "anything"))
    }

    @Test
    fun billingWordsAreCredit() {
        // DeepSeek, OpenAI and Gemini style answers
        assertTrue(CreditWatch.looksLikeCredit(400, """{"error":{"message":"Insufficient Balance"}}"""))
        assertTrue(CreditWatch.looksLikeCredit(429, """{"error":{"code":"insufficient_quota"}}"""))
        assertTrue(CreditWatch.looksLikeCredit(null, "credit_balance_exhausted"))
        assertTrue(CreditWatch.looksLikeCredit(403, "Your prepayment credits are depleted."))
        assertTrue(CreditWatch.looksLikeCredit(null, "BILLING_ERROR Payment required"))
    }

    @Test
    fun rateLimitsAndOtherErrorsAreNot() {
        assertFalse(CreditWatch.looksLikeCredit(429, "Rate limit reached for requests per minute"))
        assertFalse(CreditWatch.looksLikeCredit(429, """{"error":{"code":"rate_limit_exceeded"}}"""))
        assertFalse(CreditWatch.looksLikeCredit(500, "Internal server error"))
        assertFalse(CreditWatch.looksLikeCredit(401, "Invalid API key"))
        assertFalse(CreditWatch.looksLikeCredit(null, null))
    }

    @Test
    fun reportsAreRecentForTenMinutes() {
        val now = 1_000_000_000L
        CreditWatch.report(CreditWatch.Account.DEEPSEEK, now)
        assertTrue(CreditWatch.isOut(CreditWatch.Account.DEEPSEEK, now + 9 * 60_000))
        assertFalse(CreditWatch.isOut(CreditWatch.Account.DEEPSEEK, now + 11 * 60_000))
    }

    @Test
    fun reportReachesTheListener() {
        val heard = ArrayList<CreditWatch.Account>()
        CreditWatch.listener = { heard += it }
        try {
            CreditWatch.report(CreditWatch.Account.META)
        } finally {
            CreditWatch.listener = null
        }
        assertEquals(listOf(CreditWatch.Account.META), heard)
    }

    @Test
    fun aWarningIsRepeatedAtMostEverySixHours() {
        val now = 100L * CreditWatch.WARN_EVERY_MS
        assertTrue(CreditWatch.warningDue(0L, now))
        assertFalse(CreditWatch.warningDue(now - 60_000, now))
        assertTrue(CreditWatch.warningDue(now - CreditWatch.WARN_EVERY_MS, now))
    }

    @Test
    fun warningsSayCreditIsShort() {
        CreditWatch.Account.values().forEach { assertTrue(CreditWatch.warning(it).startsWith("Kredi yetersiz.")) }
        assertTrue(CreditWatch.NO_ANSWER.startsWith("Kredi yetersiz."))
    }
}
