package dev.stardive.model

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Where .litertlm models live and which one is chosen.
 *
 * Two ways to get a model onto the phone:
 * - adb push model.litertlm /sdcard/Android/data/<package>/files/models/   (fast, no copy)
 * - pick a downloaded file in the app, which copies it into the same folder.
 *
 * The models are the ones Google AI Edge Gallery uses, from huggingface.co/litert-community
 * (Gemma models need you to accept Google's licence on Hugging Face before downloading).
 */
class ModelStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("models", Context.MODE_PRIVATE)

    val folder: File get() = File(context.getExternalFilesDir(null), "models").apply { mkdirs() }

    fun models(): List<File> =
        folder.listFiles { f -> f.isFile && (f.name.endsWith(".litertlm") || f.name.endsWith(".task")) }
            ?.sortedBy { it.name }.orEmpty()

    var selected: File?
        get() = prefs.getString("selected", null)?.let { File(it) }?.takeIf { it.exists() } ?: models().firstOrNull()
        set(value) { prefs.edit().putString("selected", value?.absolutePath).apply() }

    /** Whether the chosen model should be sent screenshots. Off is faster, and needed for text-only models. */
    var sendScreenshots: Boolean
        get() = prefs.getBoolean("screenshots", true)
        set(value) { prefs.edit().putBoolean("screenshots", value).apply() }

    var useGpu: Boolean
        get() = prefs.getBoolean("gpu", true)
        set(value) { prefs.edit().putBoolean("gpu", value).apply() }

    /** Copies a picked file into the models folder, reporting progress from 0 to 1. */
    suspend fun import(uri: Uri, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = "model.litertlm"
        var size = -1L
        resolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) }
                c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { size = c.getLong(it) }
            }
        }
        val target = File(folder, name)
        val partial = File(folder, "$name.part")
        resolver.openInputStream(uri)!!.use { input ->
            partial.outputStream().use { output ->
                val buffer = ByteArray(1 shl 20)
                var copied = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    copied += n
                    if (size > 0) progress(copied.toFloat() / size)
                }
            }
        }
        partial.renameTo(target)
        selected = target
        target
    }
}
