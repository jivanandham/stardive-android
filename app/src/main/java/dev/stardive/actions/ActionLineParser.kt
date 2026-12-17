package dev.stardive.actions

import dev.stardive.protocol.Action

/**
 * Turns streamed model text into actions as soon as each line is complete.
 * Ported from Core/ActionModels/ActionLineParser.swift.
 *
 * Feed it the text deltas in order. A line ends at any newline; lines that are not actions are
 * skipped. A line holding several actions is read as all of them when they are run together
 * after a number ("tap 38tap_xy 376 905") or separated by "," or ";" ("tap 37, tap 40"). The
 * text of type, say, open, confirm and done is never split.
 */
class ActionLineParser {
    private val pending = StringBuilder()

    /** Adds a text delta and returns the actions on the lines it completed, in order. */
    fun feed(delta: String): List<Action> {
        pending.append(delta)
        val actions = mutableListOf<Action>()
        while (true) {
            val newline = pending.indexOfFirst { isNewline(it) }
            if (newline < 0) break
            actions += actionsOnLine(pending.substring(0, newline))
            pending.delete(0, newline + 1)
        }
        return actions
    }

    /** Parses the final line, which the stream ended without terminating, and clears it. */
    fun finish(): List<Action> {
        val line = pending.toString()
        pending.clear()
        return actionsOnLine(line)
    }

    companion object {
        private val keywords = setOf("tap", "type", "enter", "swipe", "home", "back", "open", "wait", "confirm", "say", "done")

        private fun isNewline(c: Char) = c == '\n' || c == '\r' || c == '\u2028' || c == '\u2029' || c == '\u0085'

        private fun actionsOnLine(line: String): List<Action> {
            val whole = ActionLine.parse(line)
            if (whole != null && carriesText(whole)) return listOf(whole)
            val pieces = split(line)
            if (pieces.size > 1) {
                val actions = pieces.mapNotNull { ActionLine.parse(it) }
                if (actions.size == pieces.size) return actions
            }
            return listOfNotNull(whole)
        }

        /** `line` cut before each keyword that directly follows a digit, or follows "," or ";" and spaces. */
        private fun split(line: String): List<String> {
            val pieces = mutableListOf<String>()
            var start = 0
            var index = 0
            while (index < line.length) {
                var next = index + 1
                if (line[index] == ',' || line[index] == ';') {
                    while (next < line.length && line[next].isWhitespace()) next++
                } else if (!line[index].isDigit()) {
                    index = next
                    continue
                }
                if (next < line.length && startsWithKeyword(line.substring(next))) {
                    pieces += line.substring(start, next)
                    start = next
                }
                index = next
            }
            pieces += line.substring(start)
            return pieces
        }

        private fun carriesText(action: Action) =
            action is Action.Type || action is Action.Say || action is Action.Open ||
                action is Action.Confirm || action is Action.Done

        private fun startsWithKeyword(text: String) = text.takeWhile { it.isLetter() }.lowercase() in keywords
    }
}
