package dev.stardive.agent

import dev.stardive.protocol.Observation
import dev.stardive.protocol.PhoneControl
import kotlinx.coroutines.delay

/**
 * Limits and timings of an AgentLoop. Ported from Core/AgentLoop/AgentLoopConfig.swift, with
 * defaults retuned for on-device models: a model call takes seconds, not a fraction of one, so
 * fewer calls are spent on half a sentence.
 */
data class AgentLoopConfig(
    val maxActions: Int = 25,
    val maxModelCalls: Int = 12,
    val confirmationSeconds: Int = 3,
    val outcomePauseMs: Long = 1200,
    val correctionWindowMs: Long = 5000,
    val startsWhileSpeaking: Boolean = true,
    val maxEarlyModelCalls: Int = 2,
    val maxTapsTogether: Int = 8,
    val tapGatherPauseMs: Long = 40,
    val settleTimeoutMs: Long = 1500,
    val settlePollMs: Long = 150,
    /** Whether each look sends a screenshot. Off is much faster on-device; the element list alone often suffices. */
    val sendScreenshots: Boolean = true,
)

/**
 * Settled means two consecutive element lists are equal. Ported from
 * Core/AgentLoop/ScreenSettling.swift (ElementListSettling).
 */
class ElementListSettling(private val timeoutMs: Long, private val pollMs: Long) {
    suspend fun waitUntilSettled(phone: PhoneControl) {
        val deadline = System.currentTimeMillis() + timeoutMs
        var previous: Any? = null
        while (System.currentTimeMillis() + pollMs <= deadline) {
            delay(pollMs)
            val elements = phone.observe(includeImage = false).elements
            if (elements == previous) return
            previous = elements
        }
    }

    suspend fun settledLook(phone: PhoneControl, includeImage: Boolean): Observation {
        val deadline = System.currentTimeMillis() + timeoutMs
        delay(pollMs)
        var look = phone.observe(includeImage)
        if (!includeImage) {
            // Without an image a look is cheap: compare it with the next one directly.
            while (System.currentTimeMillis() + pollMs <= deadline) {
                delay(pollMs)
                val next = phone.observe(false)
                if (next.elements == look.elements) return next
                look = next
            }
            return look
        }
        var latest = phone.observe(false).elements
        if (latest == look.elements) return look
        var looked = false
        while (System.currentTimeMillis() + pollMs <= deadline) {
            delay(pollMs)
            look = phone.observe(true)
            looked = true
            if (look.elements == latest) return look
            latest = look.elements
        }
        return if (looked) look else phone.observe(true)
    }
}
