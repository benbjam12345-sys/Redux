package com.novastudio.unitydesk

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.StatFs
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipInputStream

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var pendingPicker = ""
    private var projectRoot: File? = null
    private val pickerCode = 4127
    private val maxEntries = 250000
    private val maxExtractedBytes = 10L * 1024L * 1024L * 1024L
    private val storageReserveBytes = 128L * 1024L * 1024L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.settings.allowContentAccess = true
        web.webViewClient = WebViewClient()
        web.webChromeClient = WebChromeClient()
        web.addJavascriptInterface(Bridge(), "Android")
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
    }

    inner class Bridge {
        @JavascriptInterface fun pickZip() { runOnUiThread { launchPicker("zip") } }
        @JavascriptInterface fun pickModel() { runOnUiThread { launchPicker("model") } }

        @JavascriptInterface fun runAI(prompt: String) {
            runOnUiThread {
                val p = prompt.lowercase(Locale.US)
                val (name, kind) = when {
                    "ice" in p || "slippery" in p -> "Ice Surface" to "Surface"
                    "indent" in p || "dent" in p || "hole" in p -> "Terrain Indent" to "Terrain"
                    "platform" in p -> "Platform" to "Environment"
                    "tree" in p -> "Tree" to "Environment"
                    "wall" in p -> "Wall" to "Environment"
                    "spawn" in p -> "Spawn Point" to "Gameplay"
                    else -> prompt.trim().take(36).ifBlank { "AI Object" } to "AI Draft"
                }
                web.evaluateJavascript("window.addSceneObject(${JSONObject.quote(name)}, ${JSONObject.quote(kind)}, true);", null)
                toast("AI Manager added a scene draft: $name")
            }
        }

        @JavascriptInterface fun readProjectFile(relative: String): String {
            val target = safeProjectFile(relative) ?: return ""
            if (!target.isFile || target.length() > 2L * 1024L * 1024L) return ""
            return runCatching { target.readText(Charsets.UTF_8) }.getOrDefault("")
        }

        @JavascriptInterface fun saveProjectFile(relative: String, text: String): Boolean {
            val target = safeProjectFile(relative) ?: return false
            if (text.toByteArray(Charsets.UTF_8).size > 2 * 1024 * 1024) return false
            return runCatching {
                target.parentFile?.mkdirs()
                target.writeText(text, Charsets.UTF_8)
                true
            }.getOrDefault(false)
        }

        @JavascriptInterface fun toast(message: String) { runOnUiThread { this@MainActivity.toast(message) } }
    }

    private fun launchPicker(kind: String) {
        pendingPicker = kind
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            if (kind == "zip") putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
            if (kind == "model") putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "model/gltf-binary", "model/gltf+json", "model/obj",
                "application/octet-stream", "application/x-blender"
            ))
        }
        try { startActivityForResult(intent, pickerCode) }
        catch (_: Exception) { toast("The Android file picker could not open.") }
    }

    @Deprecated("Android document picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != pickerCode || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (pendingPicker == "zip") importZip(uri) else importModel(uri)
    }

    private fun displayName(uri: Uri): String {
        val cursor = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
        cursor?.use { if (it.moveToFirst()) return it.getString(0) ?: "ImportedFile" }
        return "ImportedFile"
    }

    private fun importZip(uri: Uri) {
        val originalName = displayName(uri)
        val projectName = originalName.removeSuffix(".zip").removeSuffix(".ZIP")
            .replace(Regex("[^A-Za-z0-9._ -]"), "_").take(48).ifBlank { "UnityProject" }
        web.evaluateJavascript("window.importStarted && window.importStarted(${JSONObject.quote(projectName)});", null)

        // Extract on a worker thread so multi-gigabyte projects do not freeze the Quest UI.
        Thread({
            val root = File(filesDir, "projects/$projectName")
            try {
                if (root.exists() && !root.deleteRecursively()) {
                    throw IllegalStateException("Could not clear the previous project folder")
                }
                if (!root.mkdirs()) throw IllegalStateException("Could not create project folder")

                val freeBytes = StatFs(root.absolutePath).availableBytes
                val usableBytes = (freeBytes - storageReserveBytes).coerceAtLeast(0L)
                val extractionLimit = minOf(maxExtractedBytes, usableBytes)
                if (extractionLimit < 1024L * 1024L) {
                    throw IllegalStateException("Not enough free headset storage. Free up space and try again.")
                }

                var count = 0
                var total = 0L
                val listed = JSONArray()
                contentResolver.openInputStream(uri)?.use { input ->
                    ZipInputStream(input).use { zip ->
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            count++
                            if (count > maxEntries) {
                                throw IllegalStateException("ZIP has more than $maxEntries files/folders.")
                            }
                            val out = File(root, entry.name)
                            val canonicalRoot = root.canonicalPath + File.separator
                            if (out.canonicalPath != root.canonicalPath && !out.canonicalPath.startsWith(canonicalRoot)) {
                                throw IllegalStateException("Unsafe ZIP path was blocked")
                            }
                            if (entry.isDirectory) {
                                if (!out.exists() && !out.mkdirs()) {
                                    throw IllegalStateException("Could not create folder: ${entry.name}")
                                }
                            } else {
                                out.parentFile?.mkdirs()
                                FileOutputStream(out).use { output ->
                                    val buffer = ByteArray(128 * 1024)
                                    while (true) {
                                        val n = zip.read(buffer)
                                        if (n < 0) break
                                        if (n == 0) continue
                                        total += n
                                        if (total > extractionLimit) {
                                            val limitGb = String.format(Locale.US, "%.2f", extractionLimit / (1024.0 * 1024.0 * 1024.0))
                                            throw IllegalStateException("Not enough free storage for this ZIP. Available extraction space: $limitGb GB. The app supports up to 10 GB.")
                                        }
                                        output.write(buffer, 0, n)
                                    }
                                }
                                if (listed.length() < 30000) listed.put(entry.name)
                            }
                            zip.closeEntry()
                        }
                    }
                } ?: throw IllegalStateException("Could not read selected ZIP")

                val json = listed.toString()
                val nameJson = JSONObject.quote(projectName)
                runOnUiThread {
                    projectRoot = root
                    web.evaluateJavascript("window.projectLoaded($nameJson, $json);", null)
                    val importedGb = String.format(Locale.US, "%.2f", total / (1024.0 * 1024.0 * 1024.0))
                    toast("Imported $projectName — $count entries ($importedGb GB)")
                }
            } catch (e: Exception) {
                root.deleteRecursively()
                runOnUiThread {
                    web.evaluateJavascript("window.importFailed && window.importFailed();", null)
                    toast("ZIP import failed: ${e.message ?: "invalid archive"}")
                }
            }
        }, "UnityDesk-ZIP-Import").start()
    }

    private fun importModel(uri: Uri) {
        val display = displayName(uri)
        val ext = display.substringAfterLast('.', "").lowercase(Locale.US)
        val supported = setOf("glb", "gltf", "obj", "fbx", "blend", "stl", "dae")
        if (ext !in supported) { toast("Unsupported model file type: .$ext"); return }
        try {
            val dir = File(filesDir, "models")
            dir.mkdirs()
            val dest = File(dir, display.replace(Regex("[^A-Za-z0-9._ -]"), "_"))
            contentResolver.openInputStream(uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } }
                ?: throw IllegalStateException("Cannot read model")
            val bytes = if (dest.length() <= 24L * 1024L * 1024L) dest.readBytes() else ByteArray(0)
            val text = if (ext == "glb" && bytes.size > 20) {
                val chunkLen = littleInt(bytes, 12).coerceAtLeast(0)
                val end = (20L + chunkLen).coerceAtMost(bytes.size.toLong()).toInt()
                if (end > 20) String(bytes, 20, end - 20, Charsets.UTF_8) else ""
            } else if (ext in setOf("gltf", "fbx")) String(bytes, Charsets.UTF_8) else ""
            val rigged = when (ext) {
                "glb", "gltf" -> text.contains("\"skins\"") && text.contains("\"joints\"")
                "fbx" -> text.contains("Deformer::Skin") || text.contains("Cluster:")
                else -> false
            }
            val payload = JSONObject().apply {
                put("name", display)
                put("format", ext)
                put("rigged", rigged)
                put("size", dest.length())
                put("path", dest.absolutePath)
                put("note", when {
                    rigged -> "Skeleton/skin markers found. Unity import validation is still required."
                    ext in setOf("glb", "gltf", "fbx") -> "No rig markers detected by the quick check."
                    ext == "obj" || ext == "stl" || ext == "dae" -> "Imported as an object. This format is not confirmed as a rigged character."
                    else -> "Source file stored. Convert .blend to FBX or GLB for reliable runtime use."
                })
            }
            web.evaluateJavascript("window.modelImported(${JSONObject.quote(payload.toString())});", null)
            toast("Imported model: $display")
        } catch (e: Exception) { toast("Model import failed: ${e.message}") }
    }

    private fun littleInt(b: ByteArray, i: Int): Int {
        if (i + 4 > b.size) return 0
        return (b[i].toInt() and 255) or
            ((b[i + 1].toInt() and 255) shl 8) or
            ((b[i + 2].toInt() and 255) shl 16) or
            ((b[i + 3].toInt() and 255) shl 24)
    }

    private fun safeProjectFile(relative: String): File? {
        val root = projectRoot ?: return null
        val f = File(root, relative)
        val prefix = root.canonicalPath + File.separator
        return runCatching { f.canonicalPath.takeIf { it.startsWith(prefix) }?.let { File(it) } }.getOrNull()
    }

    private fun toast(message: String) = Toast.makeText(this, message.take(180), Toast.LENGTH_LONG).show()
}
