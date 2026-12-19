package com.deepassist.util

/**
 * Notices when a paid service has run out of credit, so the assistant can say so out loud
 * instead of a generic "bir sorun oluştu" (or silently falling back).
 *
 * The services report what came back from their APIs; [looksLikeCredit] decides whether that is
 * a billing problem. Meta documents no credit error, so this goes by HTTP 402 (Payment Required)
 * and billing words in the error, never by rate limits (429 "rate limit"), which pass on their own.
 *
 * Pure Kotlin so it is unit-tested on the JVM.
 */
object CreditWatch {

    /** A paid account. Meta STT and Muse Ember share one Meta account. */
    enum class Account { META, DEEPSEEK }

    @Volatile var listener: ((Account) -> Unit)? = null

    private val lastReport = java.util.concurrent.ConcurrentHashMap<Account, Long>()

    fun report(account: Account, now: Long = System.currentTimeMillis()) {
        lastReport[account] = now
        listener?.invoke(account)
    }

    /** True when [account] reported running out of credit within [withinMs]. */
    fun isOut(account: Account, now: Long = System.currentTimeMillis(), withinMs: Long = RECENT_MS): Boolean =
        lastReport[account]?.let { now - it <= withinMs } == true

    private val CREDIT = listOf(
        "insufficient", "credit", "balance", "billing", "payment required", "prepayment", "out of funds"
    )
    private val NOT_CREDIT = listOf("rate limit", "rate_limit", "ratelimit", "too many requests", "per minute")

    /** Whether an API answer means the account has no credit left. */
    fun looksLikeCredit(httpCode: Int?, text: String?): Boolean {
        if (httpCode == 402) return true
        val t = text?.lowercase() ?: return false
        if (NOT_CREDIT.any { it in t }) return false
        return CREDIT.any { it in t }
    }

    /** A warning that fell back to another service is spoken at most once per [WARN_EVERY_MS]. */
    fun warningDue(lastWarnedAt: Long, now: Long = System.currentTimeMillis()): Boolean =
        now - lastWarnedAt >= WARN_EVERY_MS

    const val WARN_EVERY_MS = 6 * 60 * 60 * 1000L
    private const val RECENT_MS = 10 * 60 * 1000L

    /** Spoken after the answer when this account ran out but the assistant still works. */
    fun warning(account: Account): String = when (account) {
        Account.META -> "Kredi yetersiz. Meta hesabının bakiyesi bitmiş, yedek sistemlerle devam ediyorum. " +
            "Bakiye yüklenmesi gerekiyor."
        Account.DEEPSEEK -> "Kredi yetersiz. DeepSeek hesabının bakiyesi bitmiş, yedek yapay zekâ çalışmıyor. " +
            "Bakiye yüklenmesi gerekiyor."
    }

    /** Spoken instead of "bir sorun oluştu" when no language model has credit left. */
    const val NO_ANSWER = "Kredi yetersiz. Yapay zekâ hesaplarının bakiyesi bitmiş, şu an cevap veremiyorum. " +
        "Bakiye yüklenmesi gerekiyor."
}
