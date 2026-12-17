package dev.stardive.agent

import dev.stardive.protocol.Action
import dev.stardive.protocol.ActionModel
import dev.stardive.protocol.AgentStatus
import dev.stardive.protocol.CompletedStep
import dev.stardive.protocol.ModelEvent
import dev.stardive.protocol.ModelRequest
import dev.stardive.protocol.Observation
import dev.stardive.protocol.PhoneControl
import dev.stardive.protocol.SwipeDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Turns utterances into actions on the phone. Ported from Core/AgentLoop/AgentLoop.swift; its
 * doc comment describes the behaviour in full. In short:
 *
 * - A turn looks at the screen, asks the model, and performs actions as they stream in, each
 *   against the look the model saw, for as long as ScreenTrust allows. Then it settles, looks
 *   again and asks again with the steps so far, until `done`.
 * - With startsWhileSpeaking, a turn starts from the partial transcript at two words. Steps
 *   that cannot depend on the rest of the sentence run at once; typing, enter, say, done,
 *   anything risky, and taps or opens aimed at the name the transcript ends in wait for the end.
 * - Taps of one reply that have already arrived go to the phone together.
 * - New speech interrupts. Within correctionWindowMs of a task, speech corrects it; later, it
 *   starts a fresh task.
 * - Local commands never reach the model.
 * - Risky actions get a cancellable countdown.
 *
 * Differences from iOS: no "glance" while idle; after `done` the rest of the reply is dropped
 * rather than read for timing, since an on-device model would keep the phone's GPU busy.
 *
 * All state lives on `scope`, which must use a single-threaded dispatcher.
 */
class AgentLoop(
    private val phone: PhoneControl,
    private val model: ActionModel,
    private val config: AgentLoopConfig = AgentLoopConfig(),
    private val scope: CoroutineScope,
) {
    private val statusFlow = MutableStateFlow(Statuses.listening)
    /** What the status overlay should show. */
    val statuses: StateFlow<AgentStatus> = statusFlow

    private val settling = ElementListSettling(config.settleTimeoutMs, config.settlePollMs)
    private var assignment: Assignment? = null
    private var assignmentCount = 0
    private var work: Job? = null
    private var isCountingDown = false
    private var activeTurn: ActiveTurn? = null
    private var turnCount = 0
    private val speechCount = MutableStateFlow(0)
    private var unsettledSince: Long? = null
    private var lastTouchDrewItsScreen = false

    private val earlyLookLifetimeMs = 2000L
    private val unsettledWindowMs = 1500L

    // ---- What the app calls (from any thread)

    /** Acts on a finished utterance. */
    fun handleUtterance(utterance: String) { scope.launch { onUtterance(utterance.trim()) } }

    /** Call with each partial transcript while the user is speaking. */
    fun handlePartial(partial: String) { scope.launch { onPartial(partial.trim()) } }

    /** Cancels a countdown, whose action is then never performed. */
    fun cancelPendingConfirmation() {
        scope.launch { if (isCountingDown) dismiss(Statuses.halted("Cancelled", statusFlow.value.detail)) }
    }

    /** Halts the current task and any countdown. */
    fun stop() { scope.launch { dismiss(Statuses.halted("Stopped", "")) } }

    // ---- Speech in

    private fun onUtterance(heard: String) {
        if (heard.isEmpty()) return
        LocalCommand.of(heard)?.let { runCommand(it, heard); return }
        val now = now()
        val current = assignment
        if (current != null && !current.isSpoken && activeTurn?.assignmentID == current.id) {
            // A turn already works from this sentence's partial transcript; it carries on.
            current.spoken = heard
            current.isSpoken = true
            current.spokenAt = now
            speechMoved()
            return
        }
        begin(heard, isSpoken = true, now = now)
    }

    private fun onPartial(heard: String) {
        if (heard.isEmpty()) return
        if (isCountingDown) {
            // The finished utterance would arrive too late to stop the risky action.
            isCountingDown = false
            work?.cancel()
            speechMoved()
            assignment?.endedAt = now()
            emit(Statuses.listening)
            return
        }
        val current = assignment
        if (config.startsWhileSpeaking && current != null && !current.isSpoken && activeTurn?.assignmentID == current.id) {
            if (current.spoken == heard) return
            current.spoken = heard
            speechMoved()
            return
        }
        if (LocalCommand.of(heard) != null) return
        if (config.startsWhileSpeaking && Transcript.words(heard).size >= 2) begin(heard, isSpoken = false, now = now())
    }

    private fun begin(heard: String, isSpoken: Boolean, now: Long) {
        val corrected = assignment
        if (corrected != null && corrected.acceptsCorrection(now, config.correctionWindowMs)) {
            if (corrected.isSpoken) corrected.earlier = corrected.instruction
            corrected.spoken = heard
            corrected.isSpoken = isSpoken
            corrected.spokenAt = if (isSpoken) now else null
            corrected.endedAt = null
        } else {
            assignmentCount += 1
            assignment = Assignment(assignmentCount, spoken = heard, isSpoken = isSpoken, spokenAt = if (isSpoken) now else null)
        }
        val a = assignment ?: return
        turnCount += 1
        activeTurn = ActiveTurn(turnCount, a.id)
        val turn = Turn(turnCount, a.id, heard, now)
        emit(Statuses.thinking(heard))
        startWork { runTurn(turn) }
    }

    // ---- Work

    /** Cancels the work in progress and queues `body` to run once that work has unwound. */
    private fun startWork(body: suspend () -> Unit) {
        val previous = work
        previous?.cancel()
        work = scope.launch {
            previous?.join()
            body()
        }
    }

    private fun dismiss(status: AgentStatus) {
        assignment = null
        isCountingDown = false
        activeTurn = null
        emit(status)
        startWork { returnToListening() }
    }

    private suspend fun returnToListening() {
        delay(config.outcomePauseMs)
        emit(Statuses.listening)
    }

    private fun emit(status: AgentStatus) { statusFlow.value = status }

    // ---- Local commands

    private fun runCommand(command: LocalCommand, heard: String) {
        when (command) {
            LocalCommand.STOP -> dismiss(Statuses.halted("Stopped", heard))
            LocalCommand.HOME -> runOnPhone(Action.Home, heard)
            LocalCommand.BACK -> runOnPhone(Action.Back, heard)
            // Content further down comes into view when the finger moves up.
            LocalCommand.SCROLL_DOWN -> runOnPhone(Action.Swipe(SwipeDirection.UP), heard)
            LocalCommand.SCROLL_UP -> runOnPhone(Action.Swipe(SwipeDirection.DOWN), heard)
        }
    }

    private fun runOnPhone(action: Action, heard: String) {
        assignment = null
        emit(Statuses.acting(action, heard))
        startWork {
            try {
                val observation = phone.observe(includeImage = false)
                try {
                    onPhone { phone.perform(action, observation) }
                } finally {
                    unsettledSince = now()
                }
                emit(Statuses.listening)
            } catch (e: CancellationException) {
                throw e
            } catch (e: TaskFailure) {
                emit(Statuses.failed(e))
                returnToListening()
            } catch (e: Throwable) {
                emit(Statuses.failed(TaskFailure.Phone(TaskFailure.describe(e))))
                returnToListening()
            }
        }
    }

    // ---- Turns

    private suspend fun runTurn(turn: Turn) {
        try {
            currentCoroutineContext().ensureActive()
            pursue(turn)
        } catch (e: CancellationException) {
            if (activeTurn?.serial == turn.serial) activeTurn = null
            throw e
        } catch (e: Throwable) {
            if (!turn.isDone) {
                val failure = e as? TaskFailure ?: TaskFailure.Model(TaskFailure.describe(e))
                end(turn.assignmentID)
                emit(Statuses.failed(failure))
            }
        }
        if (activeTurn?.serial == turn.serial) activeTurn = null
        returnToListening()
    }

    /** Looks, asks and acts until the model says done. */
    private suspend fun pursue(turn: Turn) {
        var observation = firstLook()
        var lookedAt = now()
        while (true) {
            emit(Statuses.thinking(heard(turn)))
            val end = runBatch(observation, turn)
            if (end == BatchEnd.Done) return
            if (turn.modelCalls - turn.earlyModelCalls >= config.maxModelCalls) {
                throw TaskFailure.Limit("Stopped after ${config.maxModelCalls} model calls without finishing")
            }
            when {
                end == BatchEnd.AskAgain && now() - lookedAt <= earlyLookLifetimeMs -> continue
                end == BatchEnd.AskAgain || end == BatchEnd.LookAgainUntouched ->
                    observation = onPhone { phone.observe(config.sendScreenshots) }
                lastTouchDrewItsScreen -> {
                    observation = onPhone { phone.observe(config.sendScreenshots) }
                    unsettledSince = null
                }
                else -> observation = settledLook()
            }
            lookedAt = now()
        }
    }

    private suspend fun settle() {
        onPhone { settling.waitUntilSettled(phone) }
        unsettledSince = null
    }

    private suspend fun settledLook(): Observation {
        val look = onPhone { settling.settledLook(phone, config.sendScreenshots) }
        unsettledSince = null
        return look
    }

    private suspend fun firstLook(): Observation {
        val since = unsettledSince
        if (since != null && now() - since < unsettledWindowMs) return settledLook()
        return onPhone { phone.observe(config.sendScreenshots) }
    }

    private enum class BatchEnd { Done, LookAgainUntouched, LookAgainTouched, AskAgain }

    private fun lookAgain(touched: Boolean) = if (touched) BatchEnd.LookAgainTouched else BatchEnd.LookAgainUntouched

    /** Makes one model call and performs the actions of its reply as they arrive. */
    private suspend fun runBatch(observation: Observation, turn: Turn): BatchEnd = coroutineScope {
        currentCoroutineContext().ensureActive()
        if (!sentenceHasEnded(turn) && turn.earlyModelCalls >= config.maxEarlyModelCalls) {
            // Enough asked on half a sentence; the next request waits for the whole of it.
            while (!sentenceHasEnded(turn)) nextSpeech()
        }
        owns(turn)
        val a = assignment ?: throw CancellationException("dismissed")
        val early = !a.isSpoken
        val request = ModelRequest(a.instruction, observation, a.history.toList(), sentenceUnfinished = early)
        turn.modelCalls += 1
        if (early) turn.earlyModelCalls += 1

        val channel = Channel<ModelEvent>(Channel.UNLIMITED)
        val producer = launch(Dispatchers.Default) {
            try {
                model.actions(request).collect { channel.send(it) }
                channel.close()
            } catch (e: CancellationException) {
                channel.close()
                throw e
            } catch (e: Throwable) {
                channel.close(e)
            }
        }
        try {
            carryOut(ReplyEvents(channel), observation, if (early) a.spoken else null, turn)
        } finally {
            producer.cancel()
        }
    }

    /** Performs a reply's actions in order until it ends, says done, or the screen can no longer be trusted. */
    private suspend fun carryOut(reply: ReplyEvents, observation: Observation, askedWhileHearing: String?, turn: Turn): BatchEnd {
        var trust = ScreenTrust.AS_OBSERVED
        var announcedRisk: String? = null
        var sawAction = false
        var touchedPhone = false
        var heardThen = askedWhileHearing
        try {
            while (true) {
                val event = reply.next() ?: break
                currentCoroutineContext().ensureActive()
                if (event !is ModelEvent.ActionEvent) continue
                val action = event.action
                sawAction = true

                val asked = heardThen
                if (asked != null) {
                    var speech = speech(asked, turn)
                    // "wait" is the model saying nothing is certain yet. It is never carried out.
                    if (action is Action.Wait) continue
                    val needsRest = needsRestOfSentence(action, observation, asked)
                    if (needsRest && speech == Speech.UNCHANGED) speech = speechAfter(asked, turn)
                    when {
                        speech == Speech.ENDED_AS_ASKED -> heardThen = null
                        speech == Speech.UNCHANGED || (speech == Speech.SAID_MORE && !needsRest) -> {}
                        else -> return if (touchedPhone) BatchEnd.LookAgainTouched else BatchEnd.AskAgain
                    }
                }

                when (action) {
                    is Action.Done -> {
                        record(CompletedStep(action), turn.assignmentID)
                        end(turn.assignmentID)
                        turn.isDone = true
                        emit(Statuses.done(turn.answer ?: action.summary))
                        return BatchEnd.Done
                    }
                    is Action.Say -> {
                        record(CompletedStep(action), turn.assignmentID)
                        turn.answer = action.text
                        emit(Statuses.acting(action, action.text))
                    }
                    is Action.Confirm -> announcedRisk = action.what
                    else -> {
                        if (!trust.permits(action)) return lookAgain(touchedPhone)
                        if (turn.actions >= config.maxActions) {
                            throw TaskFailure.Limit("Stopped after ${config.maxActions} actions without finishing")
                        }
                        observation.problem(action)?.let { problem ->
                            record(CompletedStep(action, outcome = "failed: $problem"), turn.assignmentID)
                            return lookAgain(touchedPhone)
                        }
                        (announcedRisk ?: RiskGate.risk(action, observation))?.let { countDown(it) }
                        announcedRisk = null

                        // Taps that follow in the same reply go to the phone with this one.
                        val together = mutableListOf(action)
                        var trustAfter = trust.after(action, observation)
                        while (action.isTap && together.size < config.maxTapsTogether) {
                            if (trustAfter == ScreenTrust.AS_OBSERVED && config.tapGatherPauseMs > 0) {
                                reply.waitForArrival(config.tapGatherPauseMs)
                                val stillAsked = heardThen
                                if (stillAsked != null && speech(stillAsked, turn) == Speech.REVISED) {
                                    return if (touchedPhone) BatchEnd.LookAgainTouched else BatchEnd.AskAgain
                                }
                            }
                            val performed = turn.actions + together.size
                            val trustNow = trustAfter
                            val next = reply.takeArrivedAction { tap ->
                                if (!tap.isTap || !trustNow.permits(tap) || performed >= config.maxActions ||
                                    observation.problem(tap) != null || RiskGate.risk(tap, observation) != null
                                ) return@takeArrivedAction false
                                val h = heardThen ?: return@takeArrivedAction true
                                !needsRestOfSentence(tap, observation, h)
                            } ?: break
                            together += next
                            trustAfter = trustAfter.after(next, observation)
                        }
                        emit(Statuses.acting(action, heard(turn)))
                        perform(together, observation, turn)
                        touchedPhone = true
                        trust = trustAfter
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TaskFailure) {
            throw e
        } catch (e: Throwable) {
            val asked = heardThen ?: throw TaskFailure.Model(TaskFailure.describe(e))
            // A request made on half a sentence may fail quietly: ask again once the user said more.
            speechAfter(asked, turn)
            return if (touchedPhone) BatchEnd.LookAgainTouched else BatchEnd.AskAgain
        }
        currentCoroutineContext().ensureActive()
        val asked = heardThen
        if (asked != null) {
            if (speech(asked, turn) != Speech.UNCHANGED) {
                return if (touchedPhone) BatchEnd.LookAgainTouched else BatchEnd.AskAgain
            }
            if (!touchedPhone) {
                speechAfter(asked, turn)
                return BatchEnd.AskAgain
            }
            if (lastTouchDrewItsScreen) unsettledSince = null else settle()
            speechAfter(asked, turn)
            return BatchEnd.LookAgainUntouched
        }
        if (!sawAction) throw TaskFailure.Model("The model returned no actions")
        return lookAgain(touchedPhone)
    }

    // ---- Speech in progress

    private enum class Speech { UNCHANGED, SAID_MORE, REVISED, ENDED_AS_ASKED }

    private fun owns(turn: Turn) {
        val a = assignment
        if (a == null || a.id != turn.assignmentID || activeTurn?.serial != turn.serial) {
            throw CancellationException("turn superseded")
        }
    }

    private fun sentenceHasEnded(turn: Turn): Boolean { owns(turn); return assignment!!.isSpoken }

    private fun speech(asked: String, turn: Turn): Speech {
        owns(turn)
        val a = assignment!!
        if (Transcript.sameWords(a.spoken, asked)) return if (a.isSpoken) Speech.ENDED_AS_ASKED else Speech.UNCHANGED
        return if (Transcript.extends(a.spoken, asked)) Speech.SAID_MORE else Speech.REVISED
    }

    private suspend fun speechAfter(asked: String, turn: Turn): Speech {
        while (true) {
            val s = speech(asked, turn)
            if (s != Speech.UNCHANGED) return s
            nextSpeech()
        }
    }

    private suspend fun nextSpeech() {
        val seen = speechCount.value
        speechCount.first { it != seen }
        currentCoroutineContext().ensureActive()
    }

    private fun speechMoved() { speechCount.value += 1 }

    private fun needsRestOfSentence(action: Action, observation: Observation, heard: String): Boolean = when (action) {
        is Action.Done, is Action.Say, is Action.Confirm, is Action.Type, Action.Enter -> true
        is Action.Wait, is Action.Swipe, Action.Home, Action.Back -> false
        is Action.Open -> Transcript.endsInside(heard, action.app)
        is Action.Tap, is Action.TapPoint -> {
            if (RiskGate.risk(action, observation) != null) true
            else observation.target(action)?.let { Transcript.endsInside(heard, it.label) } ?: false
        }
    }

    private fun heard(turn: Turn): String {
        val a = assignment
        return if (a != null && a.id == turn.assignmentID && activeTurn?.serial == turn.serial) a.spoken else turn.heard
    }

    private suspend fun countDown(what: String) {
        isCountingDown = true
        try {
            for (secondsLeft in config.confirmationSeconds downTo 1) {
                emit(Statuses.confirming(what, secondsLeft))
                delay(1000)
                currentCoroutineContext().ensureActive()
            }
        } finally {
            isCountingDown = false
        }
    }

    /** Performs actions and records how they went, even when interrupted mid-flight. */
    private suspend fun perform(actions: List<Action>, observation: Observation, turn: Turn) {
        fun target(a: Action) = observation.target(a)?.label ?: ""
        try {
            if (actions.size == 1) phone.perform(actions[0], observation) else phone.performTaps(actions, observation)
        } catch (e: CancellationException) {
            unsettledSince = now()
            for (a in actions) record(CompletedStep(a, target(a), "interrupted; it may not have happened"), turn.assignmentID)
            throw e
        } catch (e: Throwable) {
            val failure = TaskFailure.Phone(TaskFailure.describe(e))
            for (a in actions) record(CompletedStep(a, target(a), "failed: ${failure.detail}"), turn.assignmentID)
            throw failure
        }
        unsettledSince = now()
        lastTouchDrewItsScreen = actions.last() is Action.Open
        for (a in actions) record(CompletedStep(a, target(a)), turn.assignmentID)
        turn.actions += actions.size
        currentCoroutineContext().ensureActive()
    }

    private suspend fun <T> onPhone(request: suspend () -> T): T {
        try {
            val result = request()
            currentCoroutineContext().ensureActive()
            return result
        } catch (e: CancellationException) {
            throw e
        } catch (e: TaskFailure) {
            throw e
        } catch (e: Throwable) {
            throw TaskFailure.Phone(TaskFailure.describe(e))
        }
    }

    private fun record(step: CompletedStep, assignmentID: Int) {
        if (assignment?.id == assignmentID) assignment?.history?.add(step)
    }

    private fun end(assignmentID: Int) {
        if (assignment?.id == assignmentID) assignment?.endedAt = now()
    }

    private fun now() = System.currentTimeMillis()
}

/** The instruction the loop is working on, kept after it ends so that a follow-up can correct it. */
private class Assignment(
    val id: Int,
    var earlier: String = "",
    var spoken: String,
    var isSpoken: Boolean,
    var spokenAt: Long?,
    val history: MutableList<CompletedStep> = mutableListOf(),
    var endedAt: Long? = null,
) {
    val instruction: String get() = if (earlier.isEmpty()) spoken else "$earlier\n$spoken"

    fun acceptsCorrection(time: Long, windowMs: Long): Boolean {
        val ended = endedAt ?: return true
        return time - ended <= windowMs
    }
}

private data class ActiveTurn(val serial: Int, val assignmentID: Int)

/** The state of one turn, owned by the coroutine that runs it. */
private class Turn(val serial: Int, val assignmentID: Int, val heard: String, val startedAt: Long) {
    var modelCalls = 0
    var earlyModelCalls = 0
    var actions = 0
    var answer: String? = null
    var isDone = false
}

/** A model reply being read, with a look-ahead over events that have already arrived. */
private class ReplyEvents(private val channel: Channel<ModelEvent>) {
    private val buffer = ArrayDeque<ModelEvent>()
    private var closedCause: Throwable? = null
    private var closed = false

    /** The next event, or null when the reply has ended. Throws what the model threw. */
    suspend fun next(): ModelEvent? {
        buffer.removeFirstOrNull()?.let { return it }
        if (closed) { closedCause?.let { throw it }; return null }
        val result = channel.receiveCatching()
        result.getOrNull()?.let { return it }
        closed = true
        closedCause = result.exceptionOrNull()
        closedCause?.let { throw it }
        return null
    }

    private fun drainArrived() {
        while (!closed) {
            val result = channel.tryReceive()
            when {
                result.isSuccess -> buffer.addLast(result.getOrThrow())
                result.isClosed -> { closed = true; closedCause = result.exceptionOrNull() }
                else -> return
            }
        }
    }

    /** Waits up to `ms` for another event when none is waiting. */
    suspend fun waitForArrival(ms: Long) {
        drainArrived()
        if (buffer.isNotEmpty() || closed) return
        val result = withTimeoutOrNull(ms) { channel.receiveCatching() } ?: return
        val value = result.getOrNull()
        if (value != null) buffer.addLast(value) else { closed = true; closedCause = result.exceptionOrNull() }
    }

    /** Takes the next action if it has already arrived and matches; the reply is otherwise untouched. */
    fun takeArrivedAction(where: (Action) -> Boolean): Action? {
        drainArrived()
        val first = buffer.firstOrNull() as? ModelEvent.ActionEvent ?: return null
        if (!where(first.action)) return null
        buffer.removeFirst()
        return first.action
    }
}
