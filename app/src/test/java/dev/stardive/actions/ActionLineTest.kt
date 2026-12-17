package dev.stardive.actions

import dev.stardive.protocol.Action
import dev.stardive.protocol.SwipeDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Ported from Core/ActionModels/Tests/ActionLineTests.swift. */
class ActionLineTest {
    private fun check(cases: List<Pair<String, Action>>) {
        for ((line, action) in cases) assertEquals(line, action, ActionLine.parse(line))
    }

    @Test fun canonicalGrammar() = check(listOf(
        "tap 12" to Action.Tap(12),
        "tap_xy 376 870" to Action.TapPoint(376.0, 870.0),
        "tap_xy 12.5 -3" to Action.TapPoint(12.5, -3.0),
        "type \"hello world\"" to Action.Type("hello world"),
        "enter" to Action.Enter,
        "swipe up" to Action.Swipe(SwipeDirection.UP),
        "home" to Action.Home,
        "back" to Action.Back,
        "open \"Calculator\"" to Action.Open("Calculator"),
        "wait 0.5" to Action.Wait(0.5),
        "confirm \"Send the message to Sam\"" to Action.Confirm("Send the message to Sam"),
        "say \"It is 56\"" to Action.Say("It is 56"),
        "done \"Calculated 7 x 8\"" to Action.Done("Calculated 7 x 8"),
        "done" to Action.Done(""),
    ))

    @Test fun bulletsNumberingAndMarkdown() = check(listOf(
        "- tap 12" to Action.Tap(12), "* tap 12" to Action.Tap(12), "• tap 12" to Action.Tap(12),
        "1. tap 12" to Action.Tap(12), "2) tap 12" to Action.Tap(12), "(3) tap 12" to Action.Tap(12),
        "Step 4: tap 12" to Action.Tap(12), "  - 5. `tap 12`" to Action.Tap(12), "**tap 12**" to Action.Tap(12),
        "`home`" to Action.Home, "> enter" to Action.Enter, "TAP 12" to Action.Tap(12),
        "Swipe Down" to Action.Swipe(SwipeDirection.DOWN),
    ))

    @Test fun tapVariants() = check(listOf(
        "tap #12" to Action.Tap(12), "tap [12]" to Action.Tap(12), "tap(12)" to Action.Tap(12),
        "tap <12>" to Action.Tap(12), "tap: 12" to Action.Tap(12), "tap 12." to Action.Tap(12),
        "tap 12 (the 7 key)" to Action.Tap(12), "tap 12 - seven" to Action.Tap(12), "tap 12 \"7\"" to Action.Tap(12),
        "tap 376, 870" to Action.TapPoint(376.0, 870.0), "tap_xy(376, 870)" to Action.TapPoint(376.0, 870.0),
        "tap_xy (376, 870)." to Action.TapPoint(376.0, 870.0), "tap_xy [376, 870]" to Action.TapPoint(376.0, 870.0),
        "tap_xy x=376 y=870" to Action.TapPoint(376.0, 870.0), "tap_xy x: 376, y: 870" to Action.TapPoint(376.0, 870.0),
        "tap-xy 376 870" to Action.TapPoint(376.0, 870.0),
    ))

    @Test fun quotes() = check(listOf(
        "type 'hello'" to Action.Type("hello"),
        "type \u201Chello\u201D" to Action.Type("hello"),
        "type \"say \\\"hi\\\" now\"" to Action.Type("say \"hi\" now"),
        "type \"back\\\\slash\"" to Action.Type("back\\slash"),
        "type \"two\\nlines\"" to Action.Type("two\nlines"),
        "type \"C:\\temp\"" to Action.Type("C:\\temp"),
        "say \"The film \"Dune\" is on\"" to Action.Say("The film \"Dune\" is on"),
        "say 'It's 56'" to Action.Say("It's 56"),
        "type \"\"" to Action.Type(""),
        "type \"  spaced  \"" to Action.Type("  spaced  "),
        "type \"unterminated" to Action.Type("unterminated"),
        "type(\"in parens\")" to Action.Type("in parens"),
        "type: \"after colon\"" to Action.Type("after colon"),
        "type \"hello\"." to Action.Type("hello"),
        "open \"Settings\"." to Action.Open("Settings"),
    ))

    @Test fun bareTextArguments() = check(listOf(
        "open Settings" to Action.Open("Settings"), "say It is 56." to Action.Say("It is 56"),
        "done." to Action.Done(""), "Done!" to Action.Done(""), "done: Calculated" to Action.Done("Calculated"),
        "confirm" to Action.Confirm(""), "wait" to Action.Wait(1.0), "wait 2s" to Action.Wait(2.0),
        "wait 1.5 seconds." to Action.Wait(1.5), "swipe 'up'" to Action.Swipe(SwipeDirection.UP),
        "swipe(up)" to Action.Swipe(SwipeDirection.UP), "home." to Action.Home, "enter()" to Action.Enter,
        "back." to Action.Back,
    ))

    @Test fun linesThatAreNotActions() {
        for (line in listOf(
            "", "   ", "```", "```text", "Here are the actions:", "Sure!", "<think>",
            "tap 12 would be the 7 key", "tap the 7 key", "Type the number", "type hello",
            "Enter the number", "home screen", "tap 0", "tap", "tap_xy 376", "swipe sideways",
            "swipe up to see more", "wait for the page", "open", "say", "tapped 12", "tap12",
            "12", "7 times 8 is 56", "Thinking: tap 12", "back to the list",
        )) assertNull(line, ActionLine.parse(line))
    }

    @Test fun formatRoundTrips() {
        assertEquals("tap_xy 376 870", ActionLine.format(Action.TapPoint(376.0, 870.0)))
        assertEquals("done", ActionLine.format(Action.Done("")))
        for (action in listOf(
            Action.Tap(3), Action.TapPoint(10.5, -2.0), Action.Type("a \"quoted\" \\ line\nnext"), Action.Enter,
            Action.Swipe(SwipeDirection.RIGHT), Action.Home, Action.Back, Action.Open("Calculator"), Action.Wait(1.5),
            Action.Confirm("Delete the alarm"), Action.Say("It's 56"), Action.Done("Done it"),
        )) assertEquals(ActionLine.format(action), action, ActionLine.parse(ActionLine.format(action)))
    }
}
