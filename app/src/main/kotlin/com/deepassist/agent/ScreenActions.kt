package com.deepassist.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The agent's hands. Accessibility actions first (they hit the right view even
 * when something overlaps it), a finger on web pages and where those don't work ([TapWay]).
 * Every function reports what really happened — the agent never assumes.
 */
class ScreenActions(private val service: AccessibilityService, private val overlay: AgentOverlay) {

    /** [done]: the gesture went out; [moved]: the content really did; [after]: the screen as it is now. */
    class Scrolled(val done: Boolean, val moved: Boolean, val after: ScreenReader.Screen?)

    private val way = TapWay()

    /** Presses [element] of [screen] the way [TapWay] picks. */
    suspend fun tap(screen: ScreenReader.Screen, element: ScreenReader.Element): Boolean {
        val covered = element.web && TapWay.covered(
            element.bounds.box(),
            screen.elements.filter { it.id > element.id && it.clickable }.map { it.bounds.box() }
        )
        if (way.finger(screen.signature(), "${element.role} ${element.label} ${element.viewId}", element.web, covered)) {
            return press(element)
        }
        overlay.tap(element.bounds)
        delay(SHOW_BEFORE_TAP_MS) // the tap often changes the screen; let the mark be seen on this one
        val node = element.node.also { runCatching { it.refresh() } }
        clickableSelfOrAncestor(node)?.let { target ->
            if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        return finger(element.bounds)
    }

    /** A real touch in the middle of [element], where it is now: pages move while they load. */
    private suspend fun press(element: ScreenReader.Element): Boolean {
        val node = element.node
        fun now() = Rect(element.bounds).also { if (runCatching { node.refresh() }.getOrDefault(false)) node.getBoundsInScreen(it) }
        var bounds = now()
        if (!reachable(bounds)) {
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
            PanelControl.awaitQuiet()
            bounds = now()
            // Out of the finger's reach: the click needs no place on the screen
            if (!reachable(bounds)) return clickableSelfOrAncestor(node)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        overlay.tap(bounds)
        delay(SHOW_BEFORE_TAP_MS)
        return finger(bounds)
    }

    private suspend fun finger(b: Rect) =
        gesture(Path().apply { moveTo(b.exactCenterX(), b.exactCenterY()) }, durationMs = 80)

    /** Whether the middle of [b] is on the screen and not under the keyboard. */
    private fun reachable(b: Rect): Boolean {
        val metrics = service.resources.displayMetrics
        if (b.isEmpty || !Rect(0, 0, metrics.widthPixels, metrics.heightPixels).contains(b.centerX(), b.centerY())) return false
        val keyboard = runCatching { service.windows }.getOrDefault(emptyList())
            .firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } ?: return true
        return !Rect().also { keyboard.getBoundsInScreen(it) }.contains(b.centerX(), b.centerY())
    }

    private fun Rect.box() = TapWay.Box(left, top, right, bottom)

    /** Types [text] into a field and reads it back; false when the field didn't take it. */
    suspend fun type(element: ScreenReader.Element, text: String): Boolean {
        overlay.tap(element.bounds)
        val node = element.node.also { runCatching { it.refresh() } }
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!node.isFocused) node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) && readBack(node, text)) return true

        // Web views and some custom fields ignore SET_TEXT: paste instead, then
        // clear the clipboard so the message doesn't linger there
        val clipboard = service.getSystemService(ClipboardManager::class.java) ?: return false
        return withContext(Dispatchers.Main) {
            runCatching { clipboard.setPrimaryClip(ClipData.newPlainText("deepAssist", text)) }
            val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            if (Build.VERSION.SDK_INT >= 28) runCatching { clipboard.clearPrimaryClip() }
            pasted && readBack(node, text)
        }
    }

    /** The keyboard's enter / search key in the focused field (Android 11+). */
    fun submit(element: ScreenReader.Element): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val node = element.node.also { runCatching { it.refresh() } }
        return node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    /**
     * Scrolls [element] (or the biggest list on screen) by a page towards [direction].
     *
     * Up and down go through the list's own action, with a swipe as the last resort.
     * Left and right are a real swipe unless the view names that direction: "forward"
     * means down in most lists, and on the home screen a vertical move opens the app
     * drawer instead of turning the page.
     */
    suspend fun scroll(screen: ScreenReader.Screen, element: ScreenReader.Element?, direction: ScrollDirection): Scrolled {
        val metrics = service.resources.displayMetrics
        val target = element?.takeIf { it.scrollable }
            ?: if (direction.horizontal) null
            else screen.elements.filter { it.scrollable && !sideways(it.node) }.maxByOrNull { it.bounds.width().toLong() * it.bounds.height() }

        // A page indicator is "scrollable" too, but far too small to swipe on
        val area = target?.bounds?.takeIf {
            it.width() >= metrics.widthPixels * 0.5 && it.height() >= metrics.heightPixels * 0.06
        } ?: Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        val line = SwipeLine.within(area.left, area.top, area.right, area.bottom, direction)
        overlay.swipe(line)

        if (target != null) {
            runCatching { target.node.refresh() }
            val action = nodeScrollAction(target.node, direction)
            if (action != null && target.node.performAction(action)) {
                // Nested lists (HyperOS Settings, YouTube): the outer one accepts the action and nothing moves
                val after = PanelControl.awaitSettled(service, screen, expectChange = false)
                if (after?.scrolledSince(screen) == true) return Scrolled(done = true, moved = true, after = after)
            }
        }
        val done = gesture(
            Path().apply {
                moveTo(line.fromX, line.fromY)
                lineTo(line.toX, line.toY)
            },
            durationMs = 350
        )
        val after = PanelControl.awaitSettled(service, screen, expectChange = false)
        // A swipe at the last page "succeeds" too
        return Scrolled(done, moved = done && after?.scrolledSince(screen) == true, after = after)
    }

    /**
     * Moves a setting bar to [percent]. The bar's own action first; a home-made bar gets the
     * finger, from the knob at [from] when that is known. Whether it moved is for the caller
     * to read off the screen: apps accept both without doing anything.
     */
    suspend fun slide(element: ScreenReader.Element, percent: Int, from: Int?): Boolean {
        val node = element.node.also { runCatching { it.refresh() } }
        val b = element.bounds
        val line = Sliders.drag(b.left, b.top, b.right, b.bottom, from, percent)
        overlay.swipe(line)
        val range = node.rangeInfo
        if (range != null && range.max > range.min && AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS in node.actionList) {
            val value = Sliders.valueAt(percent, range.min, range.max)
            val args = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value) }
            if (node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args)) return true
        }
        val path = Path().apply {
            moveTo(line.fromX, line.fromY)
            if (line.toX != line.fromX) lineTo(line.toX, line.toY)
        }
        return gesture(path, durationMs = if (line.toX != line.fromX) 600 else 80)
    }

    /** The node's own action for [direction], or null when only a swipe is sure to go that way. */
    private fun nodeScrollAction(node: AccessibilityNodeInfo, direction: ScrollDirection): Int? {
        val offered = node.actionList.map { it.id }
        val named = when (direction) {
            ScrollDirection.DOWN -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
            ScrollDirection.UP -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
            ScrollDirection.RIGHT -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
            ScrollDirection.LEFT -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT
        }.id
        if (named in offered) return named
        if (direction.horizontal) return null
        if (sideways(node)) return null
        return if (direction.forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
    }

    /** Tab pagers and carousels: "forward" there means the next tab, not further down. */
    private fun sideways(node: AccessibilityNodeInfo): Boolean {
        val offered = node.actionList.map { it.id }
        val upOrDown = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id in offered ||
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id in offered
        if (upOrDown) return false
        val cls = node.className?.toString().orEmpty()
        return cls.contains("ViewPager") || cls.contains("HorizontalScrollView") ||
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id in offered ||
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id in offered ||
            node.collectionInfo?.let { it.rowCount == 1 && it.columnCount > 1 } == true
    }

    fun back() = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)

    fun home() = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)

    fun notifications() = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)

    private fun clickableSelfOrAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isClickable && current.isEnabled) return current
            current = current.parent
            depth++
        }
        return null
    }

    private fun readBack(node: AccessibilityNodeInfo, expected: String): Boolean {
        runCatching { node.refresh() }
        val now = node.text?.toString().orEmpty()
        return now.contains(expected.trim()) || expected.trim().contains(now.trim()) && now.isNotBlank()
    }

    /** dispatchGesture with a timeout — its callback is not guaranteed to arrive. */
    private suspend fun gesture(path: Path, durationMs: Long): Boolean {
        val area = RectF().also { path.computeBounds(it, true) }
        area.inset(-1f, -1f) // a tap is a single point, and those intersect nothing
        return overlay.letThrough(area) { dispatch(path, durationMs) }
    }

    private suspend fun dispatch(path: Path, durationMs: Long): Boolean = withTimeoutOrNull(durationMs + 1_500L) {
        suspendCancellableCoroutine { cont ->
            val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
            val ok = service.dispatchGesture(
                GestureDescription.Builder().addStroke(stroke).build(),
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!ok && cont.isActive) cont.resume(false)
        }
    } ?: false

    private companion object {
        const val SHOW_BEFORE_TAP_MS = 180L
    }
}
