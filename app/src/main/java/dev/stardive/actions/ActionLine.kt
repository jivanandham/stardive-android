package dev.stardive.actions

import dev.stardive.protocol.Action
import dev.stardive.protocol.SwipeDirection
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Reads and writes one action in the line format documented on `Action`.
 * Ported from Core/ActionModels/ActionLine.swift, with `back` added for Android.
 *
 * Parsing is tolerant of how models actually write: it ignores case, leading bullets and
 * numbering ("- ", "1. ", "2) "), Markdown backticks and asterisks, trailing punctuation,
 * "tap #12", "tap(12)", "tap <12>", "tap_xy 376, 870", "tap_xy(376, 870)", "type: ...", straight
 * or typographic quotes and backslash escapes inside them. A short note after an action, such
 * as "tap 12 (the 7 key)", is ignored, but prose that merely starts with a keyword, such as
 * "tap 12 would be the 7 key" or "Type the number", is not an action.
 */
object ActionLine {

    /** Parses one line of model output, or returns null when the line is not an action. */
    fun parse(line: String): Action? {
        var text = stripDecorations(line)
        val keyword = text.takeWhile { it.code < 128 && (it.isLetter() || it == '_' || it == '-') }
        text = text.drop(keyword.length)
        if (keyword.isEmpty() || !startsWithSeparator(text)) return null
        var argument = text.trimStart()
        if (argument.startsWith(":")) argument = argument.drop(1).trimStart()
        argument = unwrapParentheses(argument)

        return when (keyword.lowercase()) {
            "tap" -> tap(argument)
            "tap_xy", "tap-xy", "tapxy" -> point(argument)?.let { Action.TapPoint(it.first, it.second) }
            "type" -> quoted(argument)?.let { Action.Type(it) }
            "enter" -> if (isNote(argument)) Action.Enter else null
            "home" -> if (isNote(argument)) Action.Home else null
            "back" -> if (isNote(argument)) Action.Back else null
            "swipe" -> swipe(argument)
            "open" -> textArgument(argument)?.takeIf { it.isNotEmpty() }?.let { Action.Open(it) }
            "wait" -> wait(argument)
            "confirm" -> textArgument(argument)?.let { Action.Confirm(it) }
            "say" -> textArgument(argument)?.takeIf { it.isNotEmpty() }?.let { Action.Say(it) }
            "done" -> textArgument(argument)?.let { Action.Done(it) }
            else -> null
        }
    }

    /** Writes `action` the way the prompt teaches it. `parse` reads the result back unchanged. */
    fun format(action: Action): String = when (action) {
        is Action.Tap -> "tap ${action.element}"
        is Action.TapPoint -> "tap_xy ${number(action.x)} ${number(action.y)}"
        is Action.Type -> "type ${quote(action.text)}"
        Action.Enter -> "enter"
        is Action.Swipe -> "swipe ${action.direction.word}"
        Action.Home -> "home"
        Action.Back -> "back"
        is Action.Open -> "open ${quote(action.app)}"
        is Action.Wait -> "wait ${number(action.seconds)}"
        is Action.Confirm -> "confirm ${quote(action.what)}"
        is Action.Say -> "say ${quote(action.text)}"
        is Action.Done -> if (action.summary.isEmpty()) "done" else "done ${quote(action.summary)}"
    }

    // ---- Arguments

    private val elementPattern = Regex("""^[#\[<]?\s*(\d+)\s*[\]>]?(.*)$""")
    private val pointPattern = Regex(
        """^\[?\s*(?:x\s*[:=]\s*)?(-?\d+(?:\.\d+)?)\s*(?:,\s*|\s+)(?:y\s*[:=]\s*)?(-?\d+(?:\.\d+)?)\s*[\])]?(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val secondsPattern = Regex(
        """^(\d+(?:\.\d+)?)\s*(?:seconds|second|secs|sec|s)?(.*)$""",
        RegexOption.IGNORE_CASE,
    )

    private fun tap(argument: String): Action? {
        point(argument)?.let { return Action.TapPoint(it.first, it.second) }
        val match = elementPattern.matchEntire(argument) ?: return null
        if (!isNote(match.groupValues[2])) return null
        val element = match.groupValues[1].toIntOrNull() ?: return null
        return if (element >= 1) Action.Tap(element) else null
    }

    private fun point(argument: String): Pair<Double, Double>? {
        val match = pointPattern.matchEntire(argument) ?: return null
        if (!isNote(match.groupValues[3])) return null
        val x = match.groupValues[1].toDoubleOrNull() ?: return null
        val y = match.groupValues[2].toDoubleOrNull() ?: return null
        return x to y
    }

    private fun swipe(argument: String): Action? {
        val afterQuotes = argument.dropWhile { isQuote(it) }
        val word = afterQuotes.takeWhile { it.isLetter() }
        val direction = SwipeDirection.of(word) ?: return null
        val rest = afterQuotes.drop(word.length).dropWhile { isQuote(it) }
        return if (isNote(rest)) Action.Swipe(direction) else null
    }

    private fun wait(argument: String): Action? {
        if (isNote(argument)) return Action.Wait(1.0)
        val match = secondsPattern.matchEntire(argument) ?: return null
        if (!isNote(match.groupValues[2])) return null
        return match.groupValues[1].toDoubleOrNull()?.let { Action.Wait(it) }
    }

    /** Quoted text, or the bare argument without trailing punctuation. */
    private fun textArgument(argument: String): String? {
        val first = argument.firstOrNull()
        if (first != null && isQuote(first)) return quoted(argument)
        return argument.trimEnd { it.isWhitespace() || it in ".,;:!" }
    }

    /**
     * The text inside a quoted argument, unescaped. The string ends at the last matching
     * closing quote on the line, so unescaped inner quotes and apostrophes survive; without a
     * closing quote it runs to the end of the line.
     */
    private fun quoted(argument: String): String? {
        val opening = argument.firstOrNull() ?: return null
        if (!isQuote(opening)) return null
        val closers = if (opening in doubleQuotes) doubleQuotes else singleQuotes
        val body = argument.substring(1)
        var end = body.length
        var escaped = false
        for (i in body.indices) {
            if (escaped) { escaped = false; continue }
            if (body[i] == '\\') escaped = true else if (body[i] in closers) end = i
        }
        if (end == body.length) {
            val lastNonSpace = body.indexOfLast { !it.isWhitespace() }
            if (lastNonSpace >= 0) end = lastNonSpace + 1
        }
        return unescape(body.substring(0, end))
    }

    /** Resolves \", \' (and typographic quotes), \\ and \n; any other backslash is kept. */
    private fun unescape(text: String): String {
        val result = StringBuilder()
        var escaped = false
        for (c in text) {
            if (!escaped) {
                if (c == '\\') escaped = true else result.append(c)
                continue
            }
            escaped = false
            when {
                c == 'n' -> result.append('\n')
                c == '\\' -> result.append('\\')
                isQuote(c) -> result.append(c)
                else -> result.append('\\').append(c)
            }
        }
        if (escaped) result.append('\\')
        return result.toString()
    }

    // ---- Line shape

    private val doubleQuotes = setOf('"', '\u201C', '\u201D', '\u201E')
    private val singleQuotes = setOf('\'', '\u2018', '\u2019')
    private fun isQuote(c: Char) = c in doubleQuotes || c in singleQuotes

    private val bulletPattern = Regex("""^(?:[-*•‣◦·–—>]+|(?:step\s*)?\(?\d{1,3}\s*[.):]\)?)\s*""", RegexOption.IGNORE_CASE)

    /** Removes surrounding whitespace, list bullets, numbering and Markdown emphasis. */
    private fun stripDecorations(line: String): String {
        var text = line.trim()
        while (true) {
            val before = text.length
            bulletPattern.find(text)?.let { text = text.substring(it.range.last + 1) }
            text = text.dropWhile { it == '`' || it == '*' || it.isWhitespace() }
            text = text.dropLastWhile { it == '`' || it == '*' || it.isWhitespace() }
            if (text.length == before) return text
        }
    }

    /** Whether the text after a keyword can start an argument: "tap 3", "tap(3)", "say:", "done.". */
    private fun startsWithSeparator(text: String): Boolean {
        val first = text.firstOrNull() ?: return true
        return !(first.isLetter() || first.isDigit() || first == '_')
    }

    /** Removes one pair of parentheses around the whole argument, as in "tap_xy(376, 870)". */
    private fun unwrapParentheses(argument: String): String {
        if (!argument.startsWith("(")) return argument
        val close = argument.lastIndexOf(')')
        if (close < 0) return argument
        return argument.substring(1, close).trim()
    }

    /** Whether what follows an action's arguments is empty or a note, rather than more words. */
    private fun isNote(rest: String): Boolean {
        val first = rest.firstOrNull { !it.isWhitespace() } ?: return true
        return !(first.isLetter() || first.isDigit())
    }

    // ---- Formatting

    private fun number(value: Double): String =
        if (value == Math.rint(value) && abs(value) < 1e15) value.roundToLong().toString() else value.toString()

    private fun quote(text: String): String {
        val escaped = StringBuilder()
        for (c in text) when (c) {
            '\\' -> escaped.append("\\\\")
            '"' -> escaped.append("\\\"")
            '\n' -> escaped.append("\\n")
            else -> escaped.append(c)
        }
        return "\"$escaped\""
    }
}
