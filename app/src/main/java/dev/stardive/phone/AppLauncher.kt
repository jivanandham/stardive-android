package dev.stardive.phone

import android.content.Context
import android.content.Intent
import dev.stardive.agent.Transcript

/**
 * Finds an installed app by the name a model or user gives it: exact label first, then a
 * label that starts with or contains the name, then the most words in common. "calc" finds
 * Calculator, "Google Maps" finds Maps. Needs the <queries> launcher intent in the manifest.
 */
class AppLauncher(private val context: Context) {
    data class App(val label: String, val packageName: String, val activity: String)

    private var cache: List<App>? = null
    private var cachedAt = 0L

    fun apps(): List<App> {
        val now = System.currentTimeMillis()
        cache?.let { if (now - cachedAt < 60_000) return it }
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0).map {
            App(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.activityInfo.name)
        }
        cache = apps
        cachedAt = now
        return apps
    }

    fun find(name: String): App? {
        val wanted = Transcript.words(name).filter { it != "app" && it != "the" }
        if (wanted.isEmpty()) return null
        val joined = wanted.joinToString(" ")
        val all = apps()
        fun norm(a: App) = Transcript.words(a.label).joinToString(" ")
        return all.firstOrNull { norm(it) == joined }
            ?: all.firstOrNull { norm(it).startsWith(joined) }
            ?: all.firstOrNull { joined.contains(norm(it)) && norm(it).length >= 3 }
            ?: all.firstOrNull { norm(it).contains(joined) }
            ?: all.maxByOrNull { app -> Transcript.words(app.label).count { w -> wanted.any { w.startsWith(it) || it.startsWith(w) } } }
                ?.takeIf { app -> Transcript.words(app.label).any { w -> wanted.any { w.startsWith(it) || it.startsWith(w) } } }
    }

    fun launchIntent(app: App): Intent =
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(app.packageName, app.activity)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
}
