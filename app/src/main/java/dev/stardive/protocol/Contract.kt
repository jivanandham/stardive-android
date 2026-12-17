package dev.stardive.protocol

// The contract between Stardive's parts, ported from Core/StardiveProtocol/Contract.swift.
//
//   phone/   implements PhoneControl with an Android AccessibilityService
//   model/   implements ActionModel with an on-device LiteRT-LM model (Gemma)
//   speech/  delivers SpeechEvents from Android's SpeechRecognizer
//   agent/   drives a PhoneControl with an ActionModel and reports AgentStatus
//
// All positions are in density-independent pixels (dp), origin top left, so a 1080x2400 phone
// at density 2.75 is a 393x873 screen: the same scale as the iPhone points the prompt was
// written for. The phone converts to real pixels when it touches the screen.

/** A control the user can see, taken from the accessibility tree. */
data class ScreenElement(
    /** 1-based position in the list shown to the model. `Action.Tap` refers to it. */
    val index: Int,
    /** "Button", "Key", "TextField", "SearchField", "Switch", "Cell", "StaticText" or "Image". */
    val kind: String,
    val label: String,
    /** The resource id without its package ("send_button"); empty when the view has none. */
    val identifier: String = "",
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
) {
    val centerX: Double get() = x + width / 2
    val centerY: Double get() = y + height / 2
}

/** One look at the screen. */
data class Observation(
    /** A JPEG of the whole screen at one pixel per dp, or null when no image was requested. */
    val jpeg: ByteArray?,
    val width: Double,
    val height: Double,
    val elements: List<ScreenElement>,
    /** Package name of the app in front; empty when unknown. */
    val appPackage: String = "",
    val keyboardVisible: Boolean = false,
    val capturedAtMs: Long = System.currentTimeMillis(),
) {
    fun element(index: Int): ScreenElement? = elements.firstOrNull { it.index == index }

    // ByteArray has identity equality; compare what matters for settling.
    override fun equals(other: Any?): Boolean =
        other is Observation && other.width == width && other.height == height &&
            other.elements == elements && other.appPackage == appPackage &&
            other.keyboardVisible == keyboardVisible

    override fun hashCode(): Int = elements.hashCode() * 31 + appPackage.hashCode()

    companion object {
        val EMPTY = Observation(null, 0.0, 0.0, emptyList())
    }
}

enum class SwipeDirection { UP, DOWN, LEFT, RIGHT;
    val word: String get() = name.lowercase()
    companion object {
        fun of(word: String): SwipeDirection? = entries.firstOrNull { it.word == word.lowercase() }
    }
}

/**
 * One step decided by a model. The line format, parsed by `ActionLine`, is:
 *
 *     tap <number>              a listed element
 *     tap_xy <x> <y>            a point, in dp, when no listed element fits
 *     type "<text>"             into the focused field
 *     enter                     the keyboard's Return, Search or Send key
 *     swipe <up|down|left|right>
 *     home
 *     back                      Android's Back (new: iOS has no universal back)
 *     open "<app name>"
 *     wait <seconds>
 *     confirm "<what>"          the next action is risky; the loop counts down first
 *     say "<text>"              a short answer for the user
 *     done "<few words>"        the instruction is complete
 */
sealed interface Action {
    data class Tap(val element: Int) : Action
    data class TapPoint(val x: Double, val y: Double) : Action
    data class Type(val text: String) : Action
    data object Enter : Action
    data class Swipe(val direction: SwipeDirection) : Action
    data object Home : Action
    data object Back : Action
    data class Open(val app: String) : Action
    data class Wait(val seconds: Double) : Action
    data class Confirm(val what: String) : Action
    data class Say(val text: String) : Action
    data class Done(val summary: String) : Action

    /** Whether a PhoneControl performs this action. confirm, say and done are handled by the loop. */
    val touchesPhone: Boolean get() = this !is Confirm && this !is Say && this !is Done

    val isTap: Boolean get() = this is Tap || this is TapPoint
}

/** The phone's eyes and hands. */
interface PhoneControl {
    /** Reads the screen. Pass includeImage = false when only the elements are needed. */
    suspend fun observe(includeImage: Boolean): Observation

    /**
     * Performs one action for which touchesPhone is true and returns once it has been sent,
     * without waiting for the screen to settle. Element numbers refer to `observation`.
     * `open` is the exception: it returns once the app is in front.
     */
    suspend fun perform(action: Action, decidedFrom: Observation)

    /** Several taps, all decided from `observation`, sent together when the phone can. */
    suspend fun performTaps(taps: List<Action>, decidedFrom: Observation) {
        for (tap in taps) perform(tap, decidedFrom)
    }
}

/** An action already performed for the current instruction, and how it went. */
data class CompletedStep(
    val action: Action,
    /** For a tap, the label of what it touched. Empty otherwise. */
    val target: String = "",
    /** "ok", or a short description of what went wrong. */
    val outcome: String = "ok",
)

data class ModelRequest(
    val instruction: String,
    val observation: Observation,
    val history: List<CompletedStep> = emptyList(),
    /** True while the user is still speaking. */
    val sentenceUnfinished: Boolean = false,
)

data class ModelTiming(
    val firstTokenMs: Double,
    val firstActionMs: Double,
    val totalMs: Double,
)

sealed interface ModelEvent {
    data class ActionEvent(val action: Action) : ModelEvent
    data class Finished(val timing: ModelTiming) : ModelEvent
}

/** A model that turns one look at the screen into the next actions. */
interface ActionModel {
    val name: String
    /** Streams the actions in order. Cancelling the collector cancels generation. */
    fun actions(request: ModelRequest): kotlinx.coroutines.flow.Flow<ModelEvent>
}

sealed interface SpeechEvent {
    data class Partial(val text: String) : SpeechEvent
    data class Utterance(val text: String) : SpeechEvent
    data class Failed(val reason: String) : SpeechEvent
}

enum class AgentPhase { LISTENING, THINKING, ACTING, CONFIRMING, DONE, ERROR }

/** What the status overlay shows. */
data class AgentStatus(
    val phase: AgentPhase,
    val label: String,
    val detail: String = "",
    /** Seconds left before a risky action runs, while phase is CONFIRMING. */
    val countdown: Int? = null,
)
