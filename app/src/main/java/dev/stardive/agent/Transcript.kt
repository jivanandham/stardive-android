package dev.stardive.agent

/**
 * Comparisons between transcripts of the same sentence at different moments. Case and
 * punctuation are ignored. Ported from Core/AgentLoop/Transcript.swift.
 */
object Transcript {
    fun words(text: String): List<String> =
        text.lowercase().replace("'", "").replace("\u2019", "")
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotEmpty() }

    fun sameWords(one: String, other: String): Boolean = words(one) == words(other)

    /** Whether `later` says everything `earlier` did and possibly more; earlier's last word may be cut off. */
    fun extends(later: String, earlier: String): Boolean {
        val e = words(earlier)
        val l = words(later)
        val cutOff = e.lastOrNull() ?: return true
        if (l.size < e.size || !l[e.size - 1].startsWith(cutOff)) return false
        return l.take(e.size - 1) == e.dropLast(1)
    }

    /** Whether the last word of `transcript` could be part of `name`: "open Google" ends inside "Google Translate". */
    fun endsInside(transcript: String, name: String): Boolean {
        val last = words(transcript).lastOrNull() ?: return false
        return words(name).any { it.startsWith(last) || last.startsWith(it) }
    }
}
