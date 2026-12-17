package dev.stardive.phone

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import dev.stardive.protocol.ScreenElement
import kotlin.math.roundToInt

/**
 * Chooses which nodes of the accessibility tree the model is shown, and numbers them from 1 in
 * tree order. The Android counterpart of Core/RunnerClient/ElementList.swift.
 *
 * A node is listed when it is visible, at least 4 dp of it is on screen each way, it has a
 * label or an id, and it is one of:
 * - an editable field: TextField, or SearchField when its id, hint or class says "search";
 * - a checkable control: Switch, labelled "Wi-Fi (on)";
 * - anything clickable: Button, or Cell inside a list;
 * - an image with a description, or text, that no listed ancestor already says.
 *
 * A clickable node without its own text takes the text of its children ("Wi-Fi, HomeWiFi"), and
 * those children are then not listed again. Android keypads (Calculator, Dialer, PIN pads) are
 * ordinary Buttons, so a final pass marks a grid of same-sized short-labelled buttons as Keys:
 * that keeps the risk gate from flagging Calculator's "delete" and lets a whole calculation run
 * from one look, as on iOS.
 */
object AndroidElementList {
    private const val MIN_VISIBLE_DP = 4.0
    private const val MAX_ELEMENTS = 80
    private const val MAX_LABEL = 120

    private class Raw(
        val kind: String, val label: String, val identifier: String,
        val x: Double, val y: Double, val w: Double, val h: Double,
    )

    fun build(root: AccessibilityNodeInfo, density: Float, screenWidthPx: Int, screenHeightPx: Int): List<ScreenElement> {
        val listed = mutableListOf<Raw>()
        val screen = Rect(0, 0, screenWidthPx, screenHeightPx)
        walk(root, density, screen, ancestorLabels = emptyList(), listed = listed, depth = 0)
        val keyed = markKeypads(listed)
        return keyed.take(MAX_ELEMENTS).mapIndexed { i, r ->
            ScreenElement(i + 1, r.kind, r.label, r.identifier, r.x, r.y, r.w, r.h)
        }
    }

    private fun walk(
        node: AccessibilityNodeInfo, density: Float, screen: Rect,
        ancestorLabels: List<String>, listed: MutableList<Raw>, depth: Int,
    ) {
        if (depth > 60 || !node.isVisibleToUser) return
        var labelsBelow = ancestorLabels
        val kind = classify(node)
        if (kind != null) {
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            val visible = Rect(bounds)
            val onScreen = visible.intersect(screen)
            val wDp = visible.width() / density.toDouble()
            val hDp = visible.height() / density.toDouble()
            val identifier = node.viewIdResourceName?.substringAfter(":id/").orEmpty()
            val label = label(node, kind)
            val textual = kind == "StaticText" || kind == "Image"
            val alreadySaid = textual && label.isNotEmpty() &&
                ancestorLabels.any { it.contains(label, ignoreCase = true) }
            val duplicate = listed.any {
                it.label == label && it.x == visible.left / density.toDouble() && it.y == visible.top / density.toDouble()
            }
            if (onScreen && wDp >= MIN_VISIBLE_DP && hDp >= MIN_VISIBLE_DP && !alreadySaid && !duplicate &&
                (label.isNotEmpty() || identifier.isNotEmpty())
            ) {
                listed += Raw(
                    kind, label, identifier,
                    visible.left / density.toDouble(), visible.top / density.toDouble(), wDp, hDp,
                )
                if (!textual) labelsBelow = ancestorLabels + label
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            walk(child, density, screen, labelsBelow, listed, depth + 1)
        }
    }

    private fun classify(node: AccessibilityNodeInfo): String? {
        val cls = node.className?.toString().orEmpty()
        return when {
            node.isEditable || cls.endsWith("EditText") -> if (looksLikeSearch(node)) "SearchField" else "TextField"
            node.isCheckable && (node.isClickable || cls.contains("Switch") || cls.contains("CheckBox") ||
                cls.contains("Toggle") || cls.contains("Radio")) -> "Switch"
            node.isClickable || node.isLongClickable -> if (node.collectionItemInfo != null) "Cell" else "Button"
            cls.contains("Image") && !node.contentDescription.isNullOrBlank() -> "Image"
            !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank() -> "StaticText"
            else -> null
        }
    }

    private fun looksLikeSearch(node: AccessibilityNodeInfo): Boolean {
        val words = listOfNotNull(node.viewIdResourceName, node.hintText?.toString(), node.className?.toString())
        return words.any { it.contains("search", ignoreCase = true) }
    }

    private fun label(node: AccessibilityNodeInfo, kind: String): String {
        val own = ownText(node)
        val result = when (kind) {
            "TextField", "SearchField" -> {
                val name = node.hintText?.toString().orEmpty().ifBlank { node.contentDescription?.toString().orEmpty() }
                val value = when {
                    node.isShowingHintText -> ""
                    node.isPassword -> if (node.text.isNullOrEmpty()) "" else "\u2022\u2022\u2022"
                    else -> node.text?.toString().orEmpty()
                }
                when {
                    name.isNotBlank() && value.isNotBlank() && name != value -> "$name ($value)"
                    value.isNotBlank() -> value
                    else -> name
                }
            }
            "Switch" -> {
                val name = own.ifEmpty { childText(node) }
                val state = if (node.isChecked) "on" else "off"
                if (name.isEmpty()) "($state)" else "$name ($state)"
            }
            "Button", "Cell" -> own.ifEmpty { childText(node) }
            else -> own
        }
        return oneLine(result).let { if (it.length > MAX_LABEL) it.take(MAX_LABEL - 1) + "\u2026" else it }
    }

    private fun ownText(node: AccessibilityNodeInfo): String =
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: node.text?.toString()?.takeIf { it.isNotBlank() }
            ?: ""

    /** The text of a node's non-interactive descendants, comma-separated: how iOS labels a cell. */
    private fun childText(node: AccessibilityNodeInfo): String {
        val parts = mutableListOf<String>()
        fun gather(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 6 || parts.size >= 6) return
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                if (!c.isVisibleToUser || c.isClickable) continue
                val t = ownText(c)
                if (t.isNotEmpty() && t !in parts) parts += t
                gather(c, depth + 1)
            }
        }
        gather(node, 0)
        return parts.joinToString(", ")
    }

    private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim()

    /**
     * Marks keypads. A keypad is at least 9 Buttons of one size (to the nearest dp) whose
     * labels are short (up to 3 characters) or name a keypad function, laid out in at least 3
     * rows and 3 columns.
     */
    private val keyWords = setOf(
        "delete", "backspace", "clear", "equals", "plus", "minus", "multiply", "divide", "times",
        "percent", "point", "decimal", "all clear", "ac", "enter", "call",
    )

    private fun markKeypads(listed: List<Raw>): List<Raw> {
        fun keyish(r: Raw) = r.kind == "Button" && (r.label.length in 1..3 || r.label.lowercase() in keyWords ||
            r.label.lowercase().substringBefore(",").trim() in keyWords || r.label.firstOrNull()?.isDigit() == true && r.label.length <= 12)
        val groups = listed.filter(::keyish).groupBy { it.w.roundToInt() to it.h.roundToInt() }
        val keys = mutableSetOf<Raw>()
        for ((_, grid) in groups) {
            if (grid.size < 9) continue
            val rows = grid.map { it.y.roundToInt() }.toSet().size
            val columns = grid.map { it.x.roundToInt() }.toSet().size
            if (rows >= 3 && columns >= 3) keys += grid
        }
        if (keys.isEmpty()) return listed
        return listed.map { if (it in keys) Raw("Key", it.label, it.identifier, it.x, it.y, it.w, it.h) else it }
    }
}
