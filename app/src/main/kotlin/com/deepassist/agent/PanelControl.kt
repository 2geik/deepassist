package com.deepassist.agent

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import com.deepassist.SessionActivity
import com.deepassist.service.AccessibilitySvc
import com.deepassist.ui.PanelExit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Moves the session panel out of the way of the app being read or used. */
object PanelControl {

    /**
     * Shrinks the panel away (the [AgentOverlay] takes its place at the side) and keeps
     * later status updates from bringing it back until [restore]. Returns once the app behind it is on top and quiet.
     */
    suspend fun stepAside() {
        SessionActivity.relaunchSuppressed = true
        withContext(Dispatchers.Main) { SessionActivity.close(PanelExit.TO_PILL) }
        withTimeoutOrNull(1_500L) {
            while (SessionActivity.instance != null) delay(50)
        }
        awaitQuiet()
    }

    /** Lets the next status update show the panel again. */
    fun restore() {
        SessionActivity.relaunchSuppressed = false
    }

    /**
     * Waits until the screen has settled after a step ([Settling]) and returns it as read then,
     * so that it need not be read again. [before] is the screen the step was taken on.
     */
    suspend fun awaitSettled(
        service: AccessibilityService, before: ScreenReader.Screen?, expectChange: Boolean
    ): ScreenReader.Screen? {
        val start = SystemClock.elapsedRealtime()
        val settling = Settling(before?.look(), expectChange)
        delay(150)
        while (true) {
            val screen = ScreenReader.read(service)
            val now = SystemClock.elapsedRealtime()
            // Nothing readable is a window on its way in
            if (screen == null && now - start >= Settling.MAX_MS) return null
            if (screen != null && settling.settled(screen.look(), now - AccessibilitySvc.lastUiEventAt, now - start)) return screen
            delay(120)
        }
    }

    /** Waits until no window or content change arrived for [quietMs] (at most [maxMs]). */
    suspend fun awaitQuiet(quietMs: Long = 400L, maxMs: Long = 2_500L) {
        val deadline = SystemClock.elapsedRealtime() + maxMs
        delay(150)
        while (SystemClock.elapsedRealtime() < deadline) {
            if (SystemClock.elapsedRealtime() - AccessibilitySvc.lastUiEventAt >= quietMs) return
            delay(80)
        }
    }
}
