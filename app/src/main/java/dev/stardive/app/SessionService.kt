package dev.stardive.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import dev.stardive.agent.AgentLoop
import dev.stardive.agent.AgentLoopConfig
import dev.stardive.model.GemmaActionModel
import dev.stardive.model.ModelStore
import dev.stardive.phone.AccessibilityPhoneControl
import dev.stardive.phone.AppLauncher
import dev.stardive.phone.StardiveAccessibilityService
import dev.stardive.protocol.AgentPhase
import dev.stardive.protocol.AgentStatus
import dev.stardive.protocol.SpeechEvent
import dev.stardive.speech.AndroidSpeech
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * One talking session: microphone, model and agent loop, kept alive as a foreground service
 * while the user works in other apps. The counterpart of App/SessionController.swift.
 *
 * Start it from the visible app (Android only lets a microphone service start from the
 * foreground). The accessibility service must already be on; it shows the status overlay.
 */
class SessionService : Service() {
    // The loop's state lives on the main thread; model and screen work run elsewhere.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var model: GemmaActionModel? = null
    private var speech: AndroidSpeech? = null
    private var loop: AgentLoop? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (loop != null || model != null) return START_STICKY
        startForeground(
            NOTIFICATION_ID, notification("Starting"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
        running.value = true
        scope.launch { begin() }
        return START_STICKY
    }

    private suspend fun begin() {
        val store = ModelStore(this)
        val file = store.selected
        if (file == null) { fail("Choose a model first"); return }
        if (StardiveAccessibilityService.instance.value == null) { fail("Turn on Stardive under Settings > Accessibility"); return }

        show(AgentStatus(AgentPhase.THINKING, "Loading model", file.name))
        val loaded = try {
            GemmaActionModel.load(file.absolutePath, cacheDir.path, useGpu = store.useGpu, acceptsImages = store.sendScreenshots)
        } catch (e: Throwable) {
            fail("Could not load ${file.name}: ${e.message}")
            return
        }
        model = loaded
        val agent = AgentLoop(
            phone = AccessibilityPhoneControl(AppLauncher(this)),
            model = loaded,
            config = AgentLoopConfig(sendScreenshots = store.sendScreenshots),
            scope = scope,
        )
        loop = agent
        StardiveAccessibilityService.instance.value?.overlay?.apply {
            onStop = { agent.stop() }
            onCancel = { agent.cancelPendingConfirmation() }
        }
        scope.launch { agent.statuses.collect { show(it) } }

        speech = AndroidSpeech(this) { event ->
            when (event) {
                is SpeechEvent.Partial -> agent.handlePartial(event.text)
                is SpeechEvent.Utterance -> agent.handleUtterance(event.text)
                is SpeechEvent.Failed -> fail(event.reason)
            }
        }.also { it.start() }
    }

    private fun show(status: AgentStatus) {
        StardiveAccessibilityService.instance.value?.overlay?.show(status)
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification(listOf(status.label, status.detail).filter { it.isNotEmpty() }.joinToString(": ")))
    }

    private fun fail(reason: String) {
        show(AgentStatus(AgentPhase.ERROR, "Stardive", reason))
        lastError.value = reason
        stopSelf()
    }

    override fun onDestroy() {
        speech?.stop()
        loop?.stop()
        StardiveAccessibilityService.instance.value?.overlay?.hide()
        scope.cancel()
        model?.close()
        running.value = false
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Stardive session", NotificationManager.IMPORTANCE_LOW))
        }
        val stop = PendingIntent.getService(
            this, 0, Intent(this, SessionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Stardive is listening")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "End", stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "session"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "dev.stardive.STOP"

        private val running = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = running
        val lastError = MutableStateFlow<String?>(null)

        fun start(context: Context) { lastError.value = null; context.startForegroundService(Intent(context, SessionService::class.java)) }
        fun stop(context: Context) { context.stopService(Intent(context, SessionService::class.java)) }
    }
}
