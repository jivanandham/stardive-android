package dev.stardive.agent

/**
 * An utterance the loop acts on itself, at once, without asking the model.
 * Ported from Core/AgentLoop/LocalCommand.swift. Android has a universal Back, so "go back"
 * and "back" are local commands here, unlike on iOS.
 *
 * Recognised only when it is the whole utterance after normalising: case and punctuation are
 * ignored, filler words are dropped and an immediately repeated word counts once.
 */
enum class LocalCommand {
    STOP, HOME, BACK, SCROLL_DOWN, SCROLL_UP;

    companion object {
        fun of(utterance: String): LocalCommand? = when (normalised(utterance)) {
            "stop", "stop it", "cancel", "cancel it", "cancel that", "never mind", "nevermind" -> STOP
            "home", "go home" -> HOME
            "back", "go back" -> BACK
            "scroll down" -> SCROLL_DOWN
            "scroll up" -> SCROLL_UP
            else -> null
        }

        private val filler = setOf("please", "ok", "okay", "now", "just", "um", "uh")

        fun normalised(utterance: String): String {
            val words = mutableListOf<String>()
            for (word in Transcript.words(utterance)) {
                if (word !in filler && word != words.lastOrNull()) words += word
            }
            return words.joinToString(" ")
        }
    }
}
