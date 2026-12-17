package dev.stardive.phone

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The on-phone hands and eyes: what iCTRL's XCUITest runner is on iOS. The user turns it on
 * once under Settings > Accessibility > Stardive; after that it runs with the phone, with no
 * computer, pairing or "Automation Running" banner. It reads the screen, takes screenshots,
 * dispatches gestures and hosts the status overlay. AccessibilityPhoneControl drives it.
 */
class StardiveAccessibilityService : AccessibilityService() {
    lateinit var overlay: StatusOverlay
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        overlay = StatusOverlay(this)
        connected.value = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        connected.value = null
        if (::overlay.isInitialized) overlay.hide()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        connected.value = null
        super.onDestroy()
    }

    companion object {
        private val connected = MutableStateFlow<StardiveAccessibilityService?>(null)
        /** The running service, or null when the user has not turned it on. */
        val instance: StateFlow<StardiveAccessibilityService?> = connected
    }
}
