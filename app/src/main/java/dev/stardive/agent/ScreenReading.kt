package dev.stardive.agent

import dev.stardive.protocol.Action
import dev.stardive.protocol.Observation
import dev.stardive.protocol.ScreenElement

// Ported from Core/AgentLoop/ScreenReading.swift.

/** A keyboard or keypad key. Tapping one enters a character and leaves the layout alone. */
val ScreenElement.isKey: Boolean get() = kind == "Key"

/** A field that takes the keyboard when tapped. */
val ScreenElement.isTextInput: Boolean get() = kind in setOf("TextField", "SecureTextField", "SearchField", "TextView")

/** An on/off control. Tapping one changes a setting; it never sends or deletes. */
val ScreenElement.isToggle: Boolean get() = kind == "Switch" || kind == "Toggle"

fun ScreenElement.contains(px: Double, py: Double): Boolean = px >= x && px <= x + width && py >= y && py <= y + height

/** Every listed element whose frame contains the point, smallest first. */
fun Observation.elementsAt(x: Double, y: Double): List<ScreenElement> =
    elements.filter { it.contains(x, y) }.sortedBy { it.width * it.height }

fun Observation.elementAt(x: Double, y: Double): ScreenElement? = elementsAt(x, y).firstOrNull()

/** The element a tap acts on; null for other actions and for taps that hit nothing listed. */
fun Observation.target(action: Action): ScreenElement? = when (action) {
    is Action.Tap -> element(action.element)
    is Action.TapPoint -> elementAt(action.x, action.y)
    else -> null
}

/** Where a tap touches the screen. */
fun Observation.point(action: Action): Pair<Double, Double>? = when (action) {
    is Action.Tap -> element(action.element)?.let { it.centerX to it.centerY }
    is Action.TapPoint -> action.x to action.y
    else -> null
}

/** Whether a point is a key of the keypad on screen, including a key the element list left out. */
fun Observation.isOnKeypad(x: Double, y: Double): Boolean {
    val keys = elements.filter { it.isKey }
    if (keys.isEmpty()) return false
    val left = keys.minOf { it.x }
    val top = keys.minOf { it.y }
    val right = keys.maxOf { it.x + it.width }
    val bottom = keys.maxOf { it.y + it.height }
    if (x < left || x > right || y < top || y > bottom) return false
    val hit = elementAt(x, y)
    if (hit == null || hit.isKey) return true
    val hitIsInsideKeypad = hit.x >= left && hit.y >= top && hit.x + hit.width <= right && hit.y + hit.height <= bottom
    return !hitIsInsideKeypad
}

/** Why `action` cannot be performed on this screen, or null when it can be attempted. */
fun Observation.problem(action: Action): String? = when {
    action is Action.Tap && element(action.element) == null -> "there is no element ${action.element} on the screen"
    action is Action.TapPoint && (action.x < 0 || action.y < 0 || action.x > width || action.y > height) -> "the point is off the screen"
    else -> null
}
