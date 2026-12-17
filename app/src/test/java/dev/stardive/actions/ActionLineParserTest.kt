package dev.stardive.actions

import dev.stardive.protocol.Action
import dev.stardive.protocol.SwipeDirection
import org.junit.Assert.assertEquals
import org.junit.Test

/** Ported from Core/ActionModels/Tests/ActionLineParserTests.swift. */
class ActionLineParserTest {
    private val reply = "```\n1. tap 37\n2. tap #40\r\n- tap_xy(376, 870)\n\ntype \"say \\\"hi\\\" to Sam\"\n" +
        "confirm \u201CSend the message\u201D\n```\ndone \"Sent\""

    private val expected = listOf(
        Action.Tap(37), Action.Tap(40), Action.TapPoint(376.0, 870.0),
        Action.Type("say \"hi\" to Sam"), Action.Confirm("Send the message"), Action.Done("Sent"),
    )

    @Test fun wholeReplyAtOnce() {
        val p = ActionLineParser()
        assertEquals(expected, p.feed(reply) + p.finish())
    }

    @Test fun everySplitIntoTwoDeltas() {
        for (offset in 0..reply.length) {
            val p = ActionLineParser()
            val actions = p.feed(reply.substring(0, offset)) + p.feed(reply.substring(offset)) + p.finish()
            assertEquals("split at $offset", expected, actions)
        }
    }

    @Test fun oneCharacterAtATime() {
        val p = ActionLineParser()
        val actions = reply.flatMap { p.feed(it.toString()) } + p.finish()
        assertEquals(expected, actions)
    }

    @Test fun actionIsEmittedTheMomentItsLineEnds() {
        val p = ActionLineParser()
        assertEquals(emptyList<Action>(), p.feed("tap 3"))
        assertEquals(emptyList<Action>(), p.feed("7"))
        assertEquals(listOf(Action.Tap(37)), p.feed("\ntap_xy 376"))
        assertEquals(listOf(Action.TapPoint(376.0, 870.0)), p.feed(" 870\n"))
        assertEquals(emptyList<Action>(), p.finish())
    }

    @Test fun finishFlushesOnce() {
        val p = ActionLineParser()
        assertEquals(listOf(Action.Swipe(SwipeDirection.UP)), p.feed("swipe up\ndone"))
        assertEquals(listOf(Action.Done("")), p.finish())
        assertEquals(emptyList<Action>(), p.finish())
    }

    @Test fun runTogetherAndCommaSeparatedActionsAreSplit() {
        val p = ActionLineParser()
        assertEquals(listOf(Action.Tap(38), Action.TapPoint(376.0, 905.0)), p.feed("tap 38tap_xy 376 905\n"))
        assertEquals(listOf(Action.Tap(37), Action.Tap(40)), p.feed("tap 37, tap 40\n"))
        assertEquals(listOf(Action.Type("a, tap 3")), p.feed("type \"a, tap 3\"\n"))
    }
}
