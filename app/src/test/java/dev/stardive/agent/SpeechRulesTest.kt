package dev.stardive.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Local commands and transcript comparisons, ported from the iOS tests. */
class SpeechRulesTest {
    @Test fun localCommandsAreWholeUtterancesOnly() {
        assertEquals(LocalCommand.STOP, LocalCommand.of("Stop!"))
        assertEquals(LocalCommand.STOP, LocalCommand.of("please stop"))
        assertEquals(LocalCommand.STOP, LocalCommand.of("stop stop stop"))
        assertEquals(LocalCommand.HOME, LocalCommand.of("Go home."))
        assertEquals(LocalCommand.BACK, LocalCommand.of("go back"))
        assertEquals(LocalCommand.SCROLL_DOWN, LocalCommand.of("um, scroll down"))
        assertNull(LocalCommand.of("stop the timer"))
        assertNull(LocalCommand.of("scroll down and tap Save"))
    }

    @Test fun transcriptsExtendAndEndInsideNames() {
        assertTrue(Transcript.extends("open Google Translate", "open Google Trans"))
        assertFalse(Transcript.extends("open Maps", "open Safari"))
        assertTrue(Transcript.endsInside("open Google", "Google Translate"))
        assertTrue(Transcript.endsInside("open the calc", "Calculator"))
        assertFalse(Transcript.endsInside("open Maps and", "Calculator"))
    }
}
