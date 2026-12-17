package dev.stardive.app

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import dev.stardive.model.ModelStore
import dev.stardive.phone.StardiveAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Setup and the Talk button: turn on the accessibility service, pick a model, choose whether to
 * send screenshots, then Talk. Built from plain views to keep the build small.
 */
class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var store: ModelStore
    private lateinit var status: TextView
    private lateinit var models: RadioGroup
    private lateinit var talk: Button
    private lateinit var accessibility: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ModelStore(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad * 2, pad, pad) }
        fun text(s: String, size: Float = 15f) = TextView(this).apply { text = s; textSize = size; setPadding(0, pad / 2, 0, pad / 2) }

        column.addView(text("Stardive", 28f))
        column.addView(text("Tell your phone what to do, and watch it happen. Runs on-device with Gemma."))

        accessibility = Button(this).apply { setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } }
        column.addView(accessibility)

        column.addView(text("Model", 18f))
        column.addView(text("Put .litertlm files in ${store.folder.absolutePath} with adb push, or pick one below.", 13f))
        models = RadioGroup(this)
        column.addView(models)
        column.addView(Button(this).apply {
            text = "Add a model file"
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_MODEL)
            }
        })
        column.addView(Switch(this).apply {
            text = "Send screenshots (needs a multimodal model; slower)"
            isChecked = store.sendScreenshots
            setOnCheckedChangeListener { _, on -> store.sendScreenshots = on }
        })
        column.addView(Switch(this).apply {
            text = "Run on GPU"
            isChecked = store.useGpu
            setOnCheckedChangeListener { _, on -> store.useGpu = on }
        })

        talk = Button(this).apply { textSize = 20f; setOnClickListener { toggleTalk() } }
        column.addView(talk, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = pad })
        status = text("", 13f)
        column.addView(status)
        column.addView(text(
            "A model decides the taps. It can do anything you can do by touching the phone and it makes mistakes. " +
                "Sending, posting, paying and deleting wait three seconds with Cancel in the status bar. Don't leave it unattended.", 12f,
        ))
        setContentView(ScrollView(this).apply { addView(column) })

        scope.launch { SessionService.isRunning.collect { refresh() } }
        scope.launch { SessionService.lastError.collect { refresh() } }
    }

    override fun onResume() { super.onResume(); refresh() }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun refresh() {
        val serviceOn = StardiveAccessibilityService.instance.value != null || accessibilityEnabledInSettings()
        accessibility.text = if (serviceOn) "Accessibility service: on" else "1. Turn on Stardive in Accessibility settings"
        models.removeAllViews()
        val selected = store.selected
        for (file in store.models()) {
            models.addView(RadioButton(this).apply {
                text = "${file.name}  (${file.length() / (1 shl 20)} MB)"
                isChecked = file == selected
                setOnClickListener { store.selected = file }
            })
        }
        if (store.models().isEmpty()) models.addView(TextView(this).apply { text = "No models yet." })
        talk.text = if (SessionService.isRunning.value) "Stop talking" else "Talk"
        status.text = SessionService.lastError.value ?: if (SessionService.isRunning.value) "Listening. Leave the app and speak." else ""
    }

    private fun accessibilityEnabledInSettings(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        return enabled.contains(ComponentName(this, StardiveAccessibilityService::class.java).flattenToString())
    }

    private fun toggleTalk() {
        if (SessionService.isRunning.value) { SessionService.stop(this); return }
        val needed = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) { requestPermissions(needed.toTypedArray(), PERMISSIONS); return }
        SessionService.start(this)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSIONS && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            SessionService.start(this)
        }
    }

    @Deprecated("Plain Activity keeps the build free of AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != PICK_MODEL || resultCode != RESULT_OK) return
        scope.launch {
            try {
                var shown = -1
                store.import(uri) { p ->
                    val percent = (p * 100).toInt()
                    if (percent != shown) { shown = percent; scope.launch { status.text = "Copying model: $percent%" } }
                }
                withContext(Dispatchers.Main) { status.text = "Model added."; refresh() }
            } catch (e: Exception) {
                status.text = "Could not add the model: ${e.message}"
            }
        }
    }

    private companion object {
        const val PICK_MODEL = 1
        const val PERMISSIONS = 2
    }
}
