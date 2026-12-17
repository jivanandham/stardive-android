package dev.stardive.agent

import dev.stardive.protocol.Action
import dev.stardive.protocol.Observation
import dev.stardive.protocol.ScreenElement
import dev.stardive.protocol.SwipeDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Ported from Core/AgentLoop/Tests/RiskGateTests.swift. */
class RiskGateTest {
    private fun column(vararg items: Triple<String, String, String>) = Observation(
        null, 400.0, 900.0,
        items.mapIndexed { i, (kind, label, id) -> ScreenElement(i + 1, kind, label, id, 20.0, 100.0 + i * 60, 360.0, 50.0) },
    )

    private fun riskOfTapping(kind: String, label: String, id: String = "") =
        RiskGate.risk(Action.Tap(1), column(Triple(kind, label, id)))

    @Test fun committingControlsAreRisky() {
        for (label in listOf("Send", "Send Message", "Post", "Reply", "Pay", "Pay Now", "Buy for $4.99", "Place Order",
            "Order now", "Subscribe", "Confirm", "Delete", "Delete Conversation", "Remove", "Move to Trash", "Submit", "Checkout")) {
            assertEquals(label, "Tap $label", riskOfTapping("Button", label))
        }
    }

    @Test fun identifierIsCheckedWhenTheLabelSaysNothing() {
        assertEquals("Tap send_button", riskOfTapping("Button", "", "send_button"))
        assertEquals("Tap sendButton", riskOfTapping("Button", "", "sendButton"))
    }

    @Test fun ordinaryControlsAreNotRisky() {
        for (label in listOf("Back", "Maps", "Search", "Posts", "Payments", "Order history", "Sender", "Cancel", "Done", "Compose")) {
            assertNull(label, riskOfTapping("Button", label))
        }
    }

    @Test fun keysTextFieldsAndSwitchesAreNeverRisky() {
        assertNull(riskOfTapping("Key", "delete"))
        assertNull(riskOfTapping("TextField", "Reply"))
        assertNull(riskOfTapping("Switch", "Send Read Receipts (on)"))
    }

    @Test fun longLabelIsContent() {
        assertNull(riskOfTapping("Cell", "Ana Diaz, Lunch on Friday, Please confirm you can still make it and I will send the address"))
    }

    @Test fun tapOnTextInsideARiskyControlIsRisky() {
        val screen = Observation(null, 440.0, 900.0, listOf(
            ScreenElement(1, "Button", "Pay", "", 20.0, 800.0, 400.0, 60.0),
            ScreenElement(2, "StaticText", "$20.00", "", 180.0, 815.0, 80.0, 30.0),
        ))
        assertEquals("Tap Pay", RiskGate.risk(Action.Tap(2), screen))
        assertEquals("Tap Pay", RiskGate.risk(Action.TapPoint(220.0, 830.0), screen))
    }

    @Test fun enterIsRiskyWhereItCommits() {
        assertNotNull(RiskGate.risk(Action.Enter, column(Triple("TextField", "Message", ""), Triple("Button", "Back", ""))))
        assertNotNull(RiskGate.risk(Action.Enter, column(Triple("TextField", "Card number", ""), Triple("Button", "Pay $20.00", ""))))
        assertNull(RiskGate.risk(Action.Enter, column(Triple("SearchField", "Search", ""), Triple("Button", "Trash", ""))))
    }

    @Test fun onlyTapsAndEnterAreGated() {
        val screen = column(Triple("TextField", "Message", ""), Triple("Button", "Send", ""))
        for (a in listOf(Action.Type("delete everything"), Action.Swipe(SwipeDirection.LEFT), Action.Home, Action.Back, Action.Open("Trash"))) {
            assertNull(RiskGate.risk(a, screen))
        }
    }

    @Test fun wordsSplitAtPunctuationAndCamelCase() {
        assertEquals(listOf("send", "button"), RiskGate.words("sendButton"))
        assertEquals(listOf("com", "app", "place", "order", "2"), RiskGate.words("com.app.Place-Order_2"))
    }
}
