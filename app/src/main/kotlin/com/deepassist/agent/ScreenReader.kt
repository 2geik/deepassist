package com.deepassist.agent

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Turns the app on screen into a short numbered list the model can act on:
 *
 *   Uygulama: WhatsApp, klavye açık
 *   [3] Yazı alanı "Mesaj" değer="" (odakta)
 *   [4] Buton "Gönder"
 *
 * Text inside a tappable row is merged into that row, so each line is one
 * thing the user would perceive. Our own panel and the system bars are skipped.
 */
object ScreenReader {

    private const val MAX_ELEMENTS = 160
    private const val MAX_CHARS = 7_000
    private const val MAX_NODES = 2_000

    class Element(
        val id: Int,
        val role: String,
        val label: String,
        val value: String?,
        val clickable: Boolean,
        val editable: Boolean,
        val scrollable: Boolean,
        val checkable: Boolean,
        val checked: Boolean,
        val selected: Boolean,
        val focused: Boolean,
        val password: Boolean,
        val bounds: Rect,
        val viewId: String?,
        val node: AccessibilityNodeInfo,
        /** A setting bar; [value] is then its position ("%40"), or null when the app doesn't tell. */
        val slider: Boolean = false,
        /** Inside a web page. */
        val web: Boolean = false
    ) {
        /** A sheet that comes later in the page lies over it, as far as the list can tell. */
        var behind = false
        val actionable: Boolean get() = clickable || editable || scrollable || checkable || slider

        fun line(): String = buildString {
            append("[").append(id).append("] ").append(role)
            if (label.isNotBlank()) append(" \"").append(label).append('"')
            if (slider && value != null) append(" konum=").append(value)
            if (editable) append(" değer=\"").append(if (password) "••••" else value.orEmpty().take(80)).append('"')
            val flags = buildList {
                if (checkable) add(if (checked) "açık" else "kapalı")
                if (selected) add("seçili")
                if (behind) add("arkada olabilir")
                if (focused && editable) add("odakta")
                if (password) add("şifre alanı")
                if (scrollable) add("kaydırılabilir")
                if (slider) add(if (value != null) "slide ile oynatılır" else "slide ile oynatılır, konumu ekran görüntüsünde")
                if (clickable && !editable && !slider && role != "Buton") add("dokunulabilir")
            }
            if (flags.isNotEmpty()) append(" (").append(flags.joinToString(", ")).append(")")
        }
    }

    class Screen(
        val packageName: String,
        val appName: String,
        val elements: List<Element>,
        val truncated: Boolean,
        val keyboardOpen: Boolean,
        val webContent: Boolean
    ) {
        /** Too little structure to act on: a screenshot is needed. */
        val poor: Boolean
            get() = elements.count { it.label.isNotBlank() } < 3 || (webContent && elements.count { it.actionable } < 4)

        /** A bar whose position only the picture shows. */
        val hiddenSlider: Boolean get() = elements.any { it.slider && it.value == null }

        /** Boxes to tick whose names only the picture shows. */
        val unnamedBoxes: Boolean get() = elements.count { it.checkable && it.label.isBlank() } >= 2

        /** A list or a page that may hold more than what shows. */
        val goesOn: Boolean get() = truncated || elements.any { it.scrollable && it.bounds.height() > it.bounds.width() / 2 }

        fun find(id: Int): Element? = elements.firstOrNull { it.id == id }

        /** [old] from an earlier reading, as it is now. */
        fun again(old: Element): Element? =
            old.viewId?.let { id -> elements.singleOrNull { it.viewId == id } }
                ?: elements.firstOrNull { it.slider == old.slider && Rect.intersects(it.bounds, old.bounds) }

        fun describe(): String = buildString {
            append("Uygulama: ").append(appName)
            if (keyboardOpen) append(", klavye açık")
            append('\n')
            for (e in elements) append(e.line()).append('\n')
            if (truncated) append("(Ekranda daha fazla öğe var; kaydırınca görünür.)\n")
        }.take(MAX_CHARS)

        /** Changes whenever what the user would see changes — for loop detection. */
        fun signature(): String =
            packageName + "|" + elements.take(60).joinToString("|") { "${it.role}:${ScrollCheck.withoutClock(it.label)}:${it.value}:${it.checked}" }.hashCode()

        /** Whether the content really scrolled between [before] and this screen. */
        fun scrolledSince(before: Screen): Boolean =
            packageName != before.packageName || ScrollCheck.moved(before.placed(), placed())

        /** For [Settling]. */
        fun look() = Settling.Look(elements.map { "${it.label}@${it.bounds.left / 8},${it.bounds.top / 8}" }.toSet(), signature(), poor)

        private fun placed() = elements.map { ScrollCheck.Placed(it.label, it.bounds.left, it.bounds.top) }
    }

    fun read(service: AccessibilityService): Screen? {
        // Android keeps what it read before until the app reports a change. Home-made views don't:
        // the text size bar still said %145 after it was moved to %90, and the agent moved it again
        if (Build.VERSION.SDK_INT >= 33) runCatching { service.clearCache() }
        val own = service.packageName
        val screenHeight = service.resources.displayMetrics.heightPixels
        var keyboard = false
        var best: AccessibilityWindowInfo? = null
        var inUse: AccessibilityWindowInfo? = null
        for (window in runCatching { service.windows }.getOrDefault(emptyList())) {
            when (window.type) {
                AccessibilityWindowInfo.TYPE_INPUT_METHOD -> {
                    keyboard = true
                    continue
                }
                AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,
                AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> continue
            }
            val root = window.root ?: continue
            if (root.packageName?.toString() == own) continue
            val bounds = Rect().also { window.getBoundsInScreen(it) }
            // Status and navigation bars are system windows too; the shade and dialogs are big
            if (window.type == AccessibilityWindowInfo.TYPE_SYSTEM && bounds.height() < screenHeight * 0.3) continue
            if (best == null || window.layer > best.layer) best = window
            if (window.isFocused) inUse = window
        }
        val root = best?.root ?: service.rootInActiveWindow?.takeIf { it.packageName?.toString() != own } ?: return null
        val pkg = root.packageName?.toString().orEmpty()

        val builder = Builder(service.resources.displayMetrics.widthPixels, AgentSafety.isSettingsApp(pkg))
        builder.visit(root, depth = 0, mergedIntoParent = false)
        // A tip bubble floats over the app without taking it over: what is under it still works
        // (Chrome's hid a whole page). A dialog has the focus itself, and nothing below it counts
        inUse?.takeIf { it.id != best?.id && best?.isFocused == false }?.root?.takeIf { it.packageName?.toString() == pkg }
            ?.let { builder.visit(it, depth = 0, mergedIntoParent = false) }
        markBehind(builder.elements)
        return Screen(
            packageName = pkg,
            appName = appLabel(service, pkg),
            elements = builder.elements,
            truncated = builder.truncated,
            keyboardOpen = keyboard,
            webContent = builder.web
        )
    }

    /**
     * A page keeps what its open sheet covers in the list, looking as usable as the rest. The sheet is
     * told by a scrolling area over most of the page that comes after them.
     */
    private fun markBehind(elements: List<Element>) {
        val page = elements.firstOrNull { it.web } ?: return
        val area = page.bounds.width().toLong() * page.bounds.height()
        val sheet = elements.lastOrNull {
            it.web && it !== page && it.scrollable && it.bounds.width().toLong() * it.bounds.height() > area * 0.6
        } ?: return
        elements.takeWhile { it !== sheet }.forEach {
            if (it.web && !it.bounds.contains(sheet.bounds) && sheet.bounds.contains(it.bounds.centerX(), it.bounds.centerY())) it.behind = true
        }
    }

    private class Builder(private val screenWidth: Int, private val inSettings: Boolean) {
        val elements = mutableListOf<Element>()
        var truncated = false
        var web = false
        private var visited = 0
        private var addingInPage = false

        fun visit(node: AccessibilityNodeInfo, depth: Int, mergedIntoParent: Boolean, parentInPage: Boolean = false, said: String = "") {
            if (depth > 45 || ++visited > MAX_NODES) {
                truncated = true
                return
            }
            if (!node.isVisibleToUser) return
            val cls = node.className?.toString().orEmpty()
            if (Build.VERSION.SDK_INT < 33 && cls.contains("SeekBar")) runCatching { node.refresh() }
            val inPage = parentInPage || cls.contains("WebView")
            if (inPage) web = true
            addingInPage = inPage
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val hint = node.hintText?.toString()?.trim().orEmpty()
            val actionable = node.isClickable || node.isLongClickable || node.isEditable ||
                node.isScrollable || node.isCheckable

            var childrenMerged = mergedIntoParent
            var saidHere = said // the label this one stands in: its own text needn't be listed again
            val bar = sliderLabel(node, cls, text, desc)
            if (bar != null) {
                val position = node.rangeInfo?.let { Sliders.percentOf(it.current, it.min, it.max) }
                add(node, cls, bar.take(90), value = position?.let { "%$it" }, forcedRole = "Kaydırıcı", slider = true)
                childrenMerged = true
            } else if (actionable) {
                var label = when {
                    node.isEditable -> listOf(desc, hint).firstOrNull { it.isNotBlank() }.orEmpty()
                    else -> listOf(desc, text).filter { it.isNotBlank() }.distinct().joinToString(" – ")
                }
                if (label.isBlank() && !node.isEditable && !node.isScrollable) {
                    label = childText(node, limit = 4)
                    childrenMerged = label.isNotBlank()
                }
                // A page's tick box and its name are often neighbours, the box itself saying nothing
                if (label.isBlank() && inPage && node.isCheckable) {
                    label = node.parent?.takeIf { it.childCount <= 4 }?.let { childText(it, limit = 2) }.orEmpty()
                }
                if (inPage) label = Tidy.label(label)
                add(node, cls, label.take(90), value = if (node.isEditable) text else null)
                if (inPage && !node.isScrollable) saidHere = label.take(90)
            } else if (!mergedIntoParent && (text.isNotBlank() || desc.isNotBlank()) && text.ifBlank { desc } !in said) {
                val role = if (cls.contains("Image")) "Görsel" else "Metin"
                add(node, cls, (if (text.isNotBlank()) text else desc).take(220), value = null, forcedRole = role)
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child, depth + 1, childrenMerged, inPage, saidHere)
            }
        }

        /** The label when [node] is a setting bar (may be blank: the title is a line of its own), else null. */
        private fun sliderLabel(node: AccessibilityNodeInfo, cls: String, text: String, desc: String): String? {
            val state = if (Build.VERSION.SDK_INT >= 30) node.stateDescription?.toString()?.trim().orEmpty() else ""
            val label = listOf(desc, text, state).filter { it.isNotBlank() }.distinct().joinToString(" – ")
            if (cls.contains("SeekBar") || AccessibilityAction.ACTION_SET_PROGRESS in node.actionList) return label
            if (web || node.isClickable || node.isEditable || node.isScrollable || node.childCount > 0) return null
            val b = Rect().also { node.getBoundsInScreen(it) }
            return label.takeIf { Sliders.looksLikeOne(cls, it, b.width(), b.height(), screenWidth, inSettings) }
        }

        private fun add(
            node: AccessibilityNodeInfo, cls: String, label: String, value: String?,
            forcedRole: String? = null, slider: Boolean = false
        ) {
            if (elements.size >= MAX_ELEMENTS) {
                truncated = true
                return
            }
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            if (bounds.width() <= 0 || bounds.height() <= 0) return
            elements += Element(
                id = elements.size + 1,
                role = forcedRole ?: roleOf(node, cls),
                label = label,
                value = value,
                clickable = node.isClickable || node.isLongClickable,
                editable = node.isEditable,
                scrollable = node.isScrollable,
                checkable = node.isCheckable,
                checked = node.isChecked,
                selected = node.isSelected,
                focused = node.isFocused,
                password = node.isPassword,
                bounds = bounds,
                viewId = node.viewIdResourceName,
                node = node,
                slider = slider,
                web = addingInPage
            )
        }

        private fun childText(node: AccessibilityNodeInfo, limit: Int): String {
            val parts = mutableListOf<String>()
            fun walk(n: AccessibilityNodeInfo, depth: Int) {
                if (parts.size >= limit || depth > 6) return
                for (i in 0 until n.childCount) {
                    val c = n.getChild(i) ?: continue
                    if (!c.isVisibleToUser) continue
                    val t = (c.text?.toString() ?: c.contentDescription?.toString())?.trim().orEmpty()
                    if (t.isNotBlank() && t !in parts) parts += t
                    walk(c, depth + 1)
                }
            }
            walk(node, 0)
            return parts.joinToString(" – ")
        }

        private fun roleOf(node: AccessibilityNodeInfo, cls: String): String = when {
            node.isEditable || cls.contains("EditText") -> "Yazı alanı"
            cls.contains("Switch") || cls.contains("Toggle") -> "Anahtar"
            cls.contains("CheckBox") -> "Onay kutusu"
            cls.contains("RadioButton") -> "Seçenek"
            cls.contains("Tab") -> "Sekme"
            node.isScrollable -> "Liste"
            cls.contains("Button") -> "Buton"
            cls.contains("Image") && node.isClickable -> "Buton"
            else -> "Öğe"
        }
    }

    private fun appLabel(service: AccessibilityService, pkg: String): String = runCatching {
        val pm = service.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}
