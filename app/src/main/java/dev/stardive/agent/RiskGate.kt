package dev.stardive.agent

import dev.stardive.protocol.Action
import dev.stardive.protocol.Observation
import dev.stardive.protocol.ScreenElement

/**
 * The deterministic check, outside the model, for actions that send, post, pay, buy or delete.
 * Ported unchanged in behaviour from Core/AgentLoop/RiskGate.swift.
 *
 * Taps are judged by every listed element under the point touched. Labels and identifiers are
 * split into words, so "sendButton", "send_button" and "Place Order" match and "Posts" does
 * not. Keys, text fields and switches are never flagged. A label longer than
 * LONGEST_CONTROL_NAME words is content and only its identifier is checked. `enter` is flagged
 * when the screen looks like a place where Enter commits something.
 */
object RiskGate {
    const val LONGEST_CONTROL_NAME = 6

    /** What is about to happen, when `action` needs a countdown; null when it does not. */
    fun risk(action: Action, observation: Observation): String? = when (action) {
        is Action.Tap, is Action.TapPoint -> {
            val target = observation.target(action)
            val point = observation.point(action)
            if (target == null || isNeverRisky(target) || point == null) null
            else observation.elementsAt(point.first, point.second).firstOrNull { e ->
                !isNeverRisky(e) && names(e).any { mentions(it, committing) || mentions(it, deleting) }
            }?.let { "Tap ${it.label.ifEmpty { it.identifier }}" }
        }
        Action.Enter -> if (commitsOnReturn(observation)) "Send with the Enter key" else null
        else -> null
    }

    private val committing: List<List<String>> = listOf(
        listOf("send"), listOf("resend"), listOf("post"), listOf("repost"), listOf("reply"), listOf("tweet"),
        listOf("retweet"), listOf("publish"), listOf("submit"), listOf("pay"), listOf("buy"), listOf("purchase"),
        listOf("subscribe"), listOf("donate"), listOf("checkout"), listOf("transfer"), listOf("confirm"),
        listOf("place", "order"), listOf("order", "now"), listOf("complete", "order"),
    )

    private val deleting: List<List<String>> = listOf(listOf("delete"), listOf("remove"), listOf("erase"), listOf("trash"))

    private val messaging: List<List<String>> = listOf(
        listOf("message"), listOf("imessage"), listOf("reply"), listOf("comment"), listOf("chat"),
        listOf("send"), listOf("post"), listOf("tweet"),
    )

    private fun isNeverRisky(e: ScreenElement) = e.isKey || e.isTextInput || e.isToggle

    private fun commitsOnReturn(o: Observation): Boolean = o.elements.any { e ->
        val vocabulary = if (e.isTextInput) messaging else committing
        !e.isToggle && names(e).any { mentions(it, vocabulary) }
    }

    private fun names(e: ScreenElement): List<List<String>> {
        val label = words(e.label)
        val labelIsAName = label.size <= LONGEST_CONTROL_NAME || e.isTextInput
        return listOf(if (labelIsAName) label else emptyList(), words(e.identifier))
    }

    private fun mentions(words: List<String>, phrases: List<List<String>>): Boolean = phrases.any { phrase ->
        words.size >= phrase.size && (0..(words.size - phrase.size)).any { words.subList(it, it + phrase.size) == phrase }
    }

    /** Lower-case words split at punctuation, spaces and camel-case humps: "sendButton" gives [send, button]. */
    fun words(text: String): List<String> {
        val words = mutableListOf<String>()
        val current = StringBuilder()
        var previousWasLowercase = false
        for (c in text) {
            val isWordChar = c.isLetter() || c.isDigit()
            if (current.isNotEmpty() && (!isWordChar || (c.isUpperCase() && previousWasLowercase))) {
                words += current.toString()
                current.clear()
            }
            if (isWordChar) current.append(c.lowercaseChar())
            previousWasLowercase = c.isLowerCase()
        }
        if (current.isNotEmpty()) words += current.toString()
        return words
    }
}
