package dev.stardive.agent

import dev.stardive.protocol.Action
import dev.stardive.protocol.AgentPhase
import dev.stardive.protocol.AgentStatus

/** Why a task ended without finishing. Ported from Core/AgentLoop/StatusText.swift. */
sealed class TaskFailure(val detail: String) : Exception(detail) {
    class Model(detail: String) : TaskFailure(detail)
    class Phone(detail: String) : TaskFailure(detail)
    class Limit(detail: String) : TaskFailure(detail)

    val label: String get() = when (this) {
        is Model -> "Model Error"
        is Phone -> "Phone Error"
        is Limit -> "Step Limit"
    }

    companion object {
        fun describe(error: Throwable): String {
            val line = (error.message ?: error.javaClass.simpleName).lineSequence().firstOrNull() ?: "Unknown error"
            return if (line.length > 120) line.take(119) + "\u2026" else line
        }
    }
}

val Action.statusLabel: String get() = when (this) {
    is Action.Tap, is Action.TapPoint -> "Tapping"
    is Action.Type -> "Typing"
    Action.Enter -> "Entering"
    is Action.Swipe -> "Scrolling"
    Action.Home -> "Going Home"
    Action.Back -> "Going Back"
    is Action.Open -> "Opening $app"
    is Action.Wait -> "Waiting"
    is Action.Confirm -> "Confirming"
    is Action.Say -> "Answering"
    is Action.Done -> "Done"
}

object Statuses {
    val listening = AgentStatus(AgentPhase.LISTENING, "Listening")
    fun thinking(heard: String) = AgentStatus(AgentPhase.THINKING, "Thinking", heard)
    fun acting(action: Action, detail: String) = AgentStatus(AgentPhase.ACTING, action.statusLabel, detail)
    fun confirming(what: String, secondsLeft: Int) = AgentStatus(AgentPhase.CONFIRMING, "Confirming", what, secondsLeft)
    fun done(detail: String) = AgentStatus(AgentPhase.DONE, "Done", detail)
    fun halted(label: String, detail: String) = AgentStatus(AgentPhase.DONE, label, detail)
    fun failed(f: TaskFailure) = AgentStatus(AgentPhase.ERROR, f.label, f.detail)
}
