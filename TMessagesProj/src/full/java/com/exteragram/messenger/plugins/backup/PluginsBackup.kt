package com.exteragram.messenger.plugins.backup

import com.exteragram.messenger.plugins.Plugin
import com.exteragram.messenger.plugins.PluginsConstants
import com.exteragram.messenger.plugins.PluginsController
import com.exteragram.messenger.pluginsSafeMode
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLog
import org.telegram.messenger.Utilities
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object PluginsBackup {

    const val EXTENSION = ".plugins.zip"
    private const val MANIFEST = "manifest.json"
    private const val FORMAT = "exteraless-plugins"
    private const val MAX_ENTRY_SIZE = 32L * 1024 * 1024
    private const val MAX_MANIFEST_SIZE = 4L * 1024 * 1024
    private val EXTENSIONS = arrayOf(".elyx", ".eaf", ".plugin", ".py")
    private val VALID_PLUGIN_ID = Regex("^[a-zA-Z][a-zA-Z0-9_-]{1,31}$")

    data class Entry(
        val id: String,
        val name: String,
        val file: String,
        val enabled: Boolean,
        val settings: String?,
    )

    fun interface ImportCallback {
        fun onDone(imported: Int, total: Int)
    }

    @JvmStatic
    fun export(): File? {
        val controller = PluginsController.getInstance()
        val plugins = ArrayList<Plugin>()
        val sources = ArrayList<File>()
        for (plugin in controller.getPluginsSnapshot()) {
            val path = controller.getPluginPath(plugin.getId())
            val file = if (path.isNullOrEmpty()) null else File(path)
            if (file != null && file.isFile && extensionOf(file.name) != null) {
                plugins.add(plugin)
                sources.add(file)
            }
        }
        if (plugins.isEmpty()) {
            return null
        }
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
        val out = File(AndroidUtilities.getCacheDir(), "RustGram-$stamp$EXTENSION")
        try {
            ZipOutputStream(FileOutputStream(out)).use { zip ->
                val list = JSONArray()
                for (i in plugins.indices) {
                    val plugin = plugins[i]
                    val file = sources[i]
                    val ext = extensionOf(file.name) ?: continue
                    val entryName = "plugins/${plugin.getId()}$ext"
                    zip.putNextEntry(ZipEntry(entryName))
                    FileInputStream(file).use { input ->
                        copy(input, zip, MAX_ENTRY_SIZE)
                    }
                    zip.closeEntry()
                    val item = JSONObject().apply {
                        put("id", plugin.getId())
                        put("name", plugin.getDisplayName())
                        put("version", plugin.getVersion())
                        put("file", entryName)
                        put("enabled", plugin.isEnabled())
                        put("settings", JSONObject(controller.exportPluginSettings(plugin.getId())))
                    }
                    list.put(item)
                }
                val manifest = JSONObject().apply {
                    put("format", FORMAT)
                    put("version", 1)
                    put("plugins", list)
                }
                zip.putNextEntry(ZipEntry(MANIFEST))
                zip.write(manifest.toString(2).toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
        } catch (e: Exception) {
            FileLog.e("PluginsBackup: export failed", e)
            out.delete()
            return null
        }
        return out
    }

    @JvmStatic
    fun read(archive: File?): List<Entry>? {
        if (archive == null || !archive.isFile) {
            return null
        }
        return try {
            ZipFile(archive).use { zip ->
                val manifestEntry = zip.getEntry(MANIFEST) ?: return null
                val buffer = ByteArrayOutputStream()
                zip.getInputStream(manifestEntry).use { input ->
                    copy(input, buffer, MAX_MANIFEST_SIZE)
                }
                val manifest = JSONObject(buffer.toString("UTF-8"))
                if (FORMAT != manifest.optString("format")) {
                    return null
                }
                val list = manifest.optJSONArray("plugins") ?: return null
                val entries = ArrayList<Entry>()
                for (i in 0 until list.length()) {
                    val item = list.optJSONObject(i) ?: continue
                    val id = item.optString("id")
                    val file = item.optString("file")
                    val ext = extensionOf(file)
                    if (!VALID_PLUGIN_ID.matches(id) || ext == null || file != "plugins/$id$ext" || zip.getEntry(file) == null) {
                        continue
                    }
                    val settings = item.optJSONObject("settings")
                    entries.add(
                        Entry(
                            id = id,
                            name = item.optString("name", id),
                            file = file,
                            enabled = item.optBoolean("enabled", true),
                            settings = settings?.toString(),
                        ),
                    )
                }
                entries
            }
        } catch (e: Exception) {
            FileLog.e("PluginsBackup: cannot read archive", e)
            null
        }
    }

    @JvmStatic
    fun importAll(archive: File, entries: List<Entry>, callback: ImportCallback) {
        Utilities.globalQueue.postRunnable {
            val ready = ArrayList<Entry>()
            val files = ArrayList<File>()
            val dir = File(AndroidUtilities.getCacheDir(), "plugins_import_${System.nanoTime()}")
            dir.mkdirs()
            val canonicalDir = runCatching { dir.canonicalPath }.getOrNull()
            try {
                ZipFile(archive).use { zip ->
                    for (i in entries.indices) {
                        val entry = entries[i]
                        if (!VALID_PLUGIN_ID.matches(entry.id)) continue
                        val zipEntry = zip.getEntry(entry.file) ?: continue
                        val ext = extensionOf(entry.file) ?: continue
                        val target = File(dir, "import_$i$ext")
                        val targetCanonical = runCatching { target.canonicalPath }.getOrNull()
                        if (canonicalDir == null || targetCanonical == null || !targetCanonical.startsWith(canonicalDir + File.separator)) {
                            continue
                        }
                        try {
                            zip.getInputStream(zipEntry).use { input ->
                                FileOutputStream(target).use { output ->
                                    copy(input, output, MAX_ENTRY_SIZE)
                                }
                            }
                            ready.add(entry)
                            files.add(target)
                        } catch (e: Exception) {
                            FileLog.e("PluginsBackup: cannot extract ${entry.file}", e)
                            target.delete()
                        }
                    }
                }
            } catch (e: Exception) {
                FileLog.e("PluginsBackup: import failed", e)
            }

            if (ready.isEmpty()) {
                dir.deleteRecursively()
                archive.delete()
                AndroidUtilities.runOnUIThread { callback.onDone(0, entries.size) }
                return@postRunnable
            }

            val controller = PluginsController.getInstance()
            val imported = AtomicInteger(0)
            val completed = AtomicInteger(0)

            fun finishOne(target: File, ok: Boolean) {
                target.delete()
                if (ok) {
                    imported.incrementAndGet()
                }
                if (completed.incrementAndGet() == ready.size) {
                    dir.deleteRecursively()
                    archive.delete()
                    val count = imported.get()
                    AndroidUtilities.runOnUIThread {
                        callback.onDone(count, entries.size)
                    }
                }
            }

            for (i in ready.indices) {
                val entry = ready[i]
                val target = files[i]
                val ext = extensionOf(target.name)
                val engine = PluginsController.getPluginEngine(target)
                    ?: if (ext == ".py" || ext == ".plugin") PluginsController.getEngines()[PluginsConstants.PYTHON] else null
                if (engine == null) {
                    finishOne(target, false)
                    continue
                }
                engine.loadPluginFromFile(target.absolutePath, null, { err ->
                    if (err == null) {
                        val loadedPlugin = controller.getPlugin(entry.id)
                        if (loadedPlugin == null) {
                            finishOne(target, false)
                            return@loadPluginFromFile
                        }
                        if (entry.settings != null) {
                            controller.replacePluginSettings(entry.id, entry.settings)
                        }
                        if (entry.enabled && !pluginsSafeMode) {
                            controller.setPluginEnabled(entry.id, true) { _ ->
                                finishOne(target, true)
                            }
                        } else {
                            finishOne(target, true)
                        }
                    } else {
                        finishOne(target, false)
                    }
                }, null)
            }
        }
    }

    private fun extensionOf(name: String?): String? {
        if (name == null) {
            return null
        }
        val lower = name.lowercase(Locale.ROOT)
        for (ext in EXTENSIONS) {
            if (lower.endsWith(ext)) {
                return ext
            }
        }
        return null
    }

    @Throws(IOException::class)
    private fun copy(input: InputStream, output: OutputStream, limit: Long) {
        val buffer = ByteArray(8192)
        var total = 0L
        var read: Int
        while (input.read(buffer).also { read = it } != -1) {
            total += read
            if (total > limit) {
                throw IOException("entry too large")
            }
            output.write(buffer, 0, read)
        }
    }
}
