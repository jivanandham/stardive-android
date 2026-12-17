package dev.stardive.actions

import dev.stardive.protocol.ModelRequest
import dev.stardive.protocol.ScreenElement
import kotlin.math.roundToInt

/**
 * What every action model is told. Ported from Core/ActionModels/ActionPrompt.swift.
 *
 * Changes for Android and small on-device models: `back` exists, positions are in dp, and one
 * short worked example is included, which small models follow far more reliably than rules
 * alone. Kept short anyway: on a phone every prompt token costs prefill time on every step.
 */
object ActionPrompt {

    fun system(withScreenshot: Boolean): String = buildString {
        append("You operate the user's Android phone. Each message gives their instruction, ")
        append("the steps already taken, the screen size, and a numbered list of visible elements")
        append(if (withScreenshot) ", plus a screenshot.\n\n" else ".\n\n")
        append(
            """
            Reply with actions only, one per line, nothing else:
            tap <n>                 tap element n of the list
            tap_xy <x> <y>          tap a point in dp, origin top left
            type "<text>"           type into the focused field
            enter                   press the keyboard's Enter, Search or Send key
            swipe <up|down|left|right>
            back                    Android Back
            home                    go to the Home screen
            open "<app name>"       open an app directly
            wait <seconds>
            confirm "<what>"        announce a risky action before it
            say "<text>"            a short answer for the user
            done "<few words>"      the instruction is complete

            Rules:
            - Emit every action you can decide from this screen, in order, then stop. Unless you emitted done, you will be shown the new screen. Stop after an action that leads to a screen you cannot see yet.
            - Prefer tap <n>. Use tap_xy only when no listed element fits.
            - To open an app, use open, not taps on the Home screen.
            - type needs a focused field: tap the field first unless the keyboard is up.
            - Right before an action that sends, posts, pays, buys or deletes, emit confirm "<what it will do>".
            - Answer questions with say, from what is on the screen.
            - An instruction marked unfinished is cut off mid-sentence: the user is still speaking. Emit only steps that are certain whatever they say next, such as opening the app they named, then stop. If nothing is certain yet, reply with just: wait
            - When the instruction is complete, or your actions will complete it, end with done.
            - Steps already taken were performed on earlier screens; their numbers refer to those screens. Continue after them; never redo a step that is ok. If one failed, try another way.
            """.trimIndent(),
        )
        if (withScreenshot) {
            append("\n- The dark bar at the top of the screenshot is this assistant's own status. Ignore it.")
        }
        append(
            "\n\nExample.\nInstruction: open the calculator and multiply 12 by 12\n" +
                "Steps already taken: none\n" +
                "Elements:\n1 Button \"Calculator\" at 80,600\n" +
                "Reply:\nopen \"Calculator\"\n\n" +
                "Then, on the calculator screen with keys 1 \"1\" ... 14 \"×\" ... 20 \"=\", reply:\n" +
                "tap 1\ntap 2\ntap 14\ntap 1\ntap 2\ntap 20\ndone \"12 × 12\"",
        )
    }

    /** The text of the user message. The screenshot is sent separately. */
    fun userText(request: ModelRequest): String = buildString {
        val o = request.observation
        append(
            if (request.sentenceUnfinished) "Instruction (unfinished, the user is still speaking): ${request.instruction}\n"
            else "Instruction: ${request.instruction}\n",
        )
        if (request.history.isEmpty()) {
            append("Steps already taken: none\n")
        } else {
            append("Steps already taken:\n")
            for (step in request.history) {
                val target = if (step.target.isEmpty()) "" else " (${step.target})"
                append("${ActionLine.format(step.action)}$target -> ${step.outcome}\n")
            }
        }
        append("Screen: ${int(o.width)}x${int(o.height)} dp")
        if (o.appPackage.isNotEmpty()) append(", app ${o.appPackage}")
        if (o.keyboardVisible) append(", keyboard up")
        append(if (o.elements.isEmpty()) "\nElements: none" else "\nElements:")
        for (e in o.elements) {
            append("\n${e.index} ${e.kind}${quotedName(e)} at ${int(e.centerX)},${int(e.centerY)}")
        }
    }

    private fun quotedName(e: ScreenElement): String {
        val name = e.label.ifEmpty { e.identifier }
        if (name.isEmpty()) return ""
        return " \"" + name.replace("\"", "\\\"").replace("\n", " ") + "\""
    }

    private fun int(v: Double): Int = if (v.isFinite()) v.roundToInt() else 0
}
