package dev.stardive.agent

import dev.stardive.protocol.Action
import dev.stardive.protocol.Observation

/**
 * How much of the observation a batch was decided from still holds while the batch runs.
 * Ported from Core/AgentLoop/ScreenTrust.swift; see that file for the full reasoning.
 *
 * Taps, swipes and waits need the layout the model saw (AS_OBSERVED). type and enter need only
 * a focused field (FOCUS_ONLY). Tapping a key changes nothing the model relied on. Anything
 * else that touches the screen may show a different one (UNKNOWN).
 */
enum class ScreenTrust {
    AS_OBSERVED, FOCUS_ONLY, UNKNOWN;

    fun permits(action: Action): Boolean = when (this) {
        AS_OBSERVED -> true
        FOCUS_ONLY -> action is Action.Type || action == Action.Enter
        UNKNOWN -> false
    }

    fun after(action: Action, decidedFrom: Observation): ScreenTrust = when (action) {
        is Action.Wait, is Action.Confirm, is Action.Say, is Action.Done -> this
        is Action.Type -> FOCUS_ONLY
        Action.Enter, is Action.Swipe, Action.Home, Action.Back, is Action.Open -> UNKNOWN
        is Action.Tap -> {
            val element = decidedFrom.element(action.element)
            when {
                element == null -> UNKNOWN
                element.isKey -> this
                element.isTextInput -> FOCUS_ONLY
                else -> UNKNOWN
            }
        }
        is Action.TapPoint -> when {
            decidedFrom.isOnKeypad(action.x, action.y) -> this
            decidedFrom.elementAt(action.x, action.y)?.isTextInput == true -> FOCUS_ONLY
            else -> UNKNOWN
        }
    }
}
