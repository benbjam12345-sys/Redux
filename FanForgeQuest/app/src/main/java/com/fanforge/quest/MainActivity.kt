package com.fanforge.quest

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/** Fan-game APK and mod-profile manager. No generic code injection or protection bypass. */
class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("fanforge_settings", MODE_PRIVATE) }
    private var selectedPackage: String? = null
    private var selectedApkPath: String? = null

    private enum class PickerMode { APK, MOD }
    private data class LaunchableApp(val label: String, val packageName: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedPackage = prefs.getString("selected_package", null)
        selectedApkPath = prefs.getString("selected_apk_target", null)
        render()
    }

    private fun fanGames() =
        (prefs.getStringSet("fan_game_packages", emptySet()) ?: emptySet()).toMutableSet()

    private fun saveFanGames(value: Set<String>) =
        prefs.edit().putStringSet("fan_game_packages", value.toSet()).apply()

    private fun targetKey(): String? {
        selectedPackage?.let { return "installed_$it" }
        val file = selectedApkPath?.let(::File) ?: return null
        if (!file.exists()) return null
        return "imported_" + file.nameWithoutExtension.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }

    private fun targetMods(): List<File> {
        val key = targetKey() ?: return emptyList()
        return File(File(File(filesDir, "targets"), key), "mods").listFiles()
            ?.filter { it.isFile && it.extension.lowercase(Locale.ROOT) in setOf("dll", "so") }
            ?.sortedBy { it.name.lowercase(Locale.ROOT) }.orEmpty()
    }

    private fun preparedApk(): File? = File(filesDir, "prepared").listFiles()
        ?.filter { it.isFile && it.extension.equals("apk", true) }
        ?.maxByOrNull { it.lastModified() }

    private fun render(message: String? = null) {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(28))
            setBackgroundColor(0xFF080808.toInt())
        }
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(page) })

        text(page, "FANFORGE QUEST", 28f, 0xFFFF3434.toInt(), true)
        text(page, "Fan-game APK + mod workflow", 16f, 0xFFEAEAEA.toInt(), true)
        text(page, "Scan installed apps or import a fan-game APK. Mod files stay separated by target.", 13f, 0xFFBDBDBD.toInt())
        if (!message.isNullOrBlank()) text(page, message, 14f, 0xFFFF8A80.toInt(), true)

        section(page, "THREE-STEP WORKFLOW")
        step(page, "STEP 1  •  PATCH", "Choose a fan-game target and import a .DLL or .SO. Validate the inputs.") {
            validateInputs()
        }
        step(page, "STEP 2  •  REMOVE RESTRICTIONS", "A game-specific, authorized patch adapter is required. Generic restriction removal is unavailable.") {
            AlertDialog.Builder(this)
                .setTitle("Game-specific support required")
                .setMessage("No patch adapter for this fan game is included. This build has not removed any protection. A real modified APK requires the exact target APK and a compatible loader integration; otherwise the APK may install but the mod will not run.")
                .setPositiveButton("OK", null).show()
        }
        val output = preparedApk()
        val installButton = button("STEP 3  •  INSTALL MODIFIED APK", if (output != null) 0xFF8A1717.toInt() else 0xFF292929.toInt()) {
            if (output == null) render("No modified APK has been generated. The current build validates inputs but does not patch or re-sign a game APK.")
            else installApk(output)
        }
        installButton.isEnabled = output != null
        page.addView(installButton, fullButtonParams())
        text(page, if (output == null) "Waiting for a real modified APK output." else "Ready: ${output.name}", 12f, 0xFFBDBDBD.toInt())

        fullButton(page, "IMPORT FAN-GAME APK", 0xFFB71C1C.toInt()) { pick(PickerMode.APK) }
        section(page, "IMPORTED APK FILES")
        showApks(page)

        val installed = selectedPackage?.let { pkg -> getLaunchableApps().firstOrNull { it.packageName == pkg } }
        val apkTarget = selectedApkPath?.let(::File)?.takeIf { it.exists() }
        section(page, "SELECTED TARGET")
        when {
            installed != null -> {
                text(page, installed.label, 18f, 0xFFFFFFFF.toInt(), true)
                text(page, installed.packageName, 11f, 0xFF9E9E9E.toInt())
                fullButton(page, "LAUNCH SELECTED GAME") { launchGame(installed.packageName) }
            }
            apkTarget != null -> {
                text(page, apkTarget.name, 18f, 0xFFFFFFFF.toInt(), true)
                text(page, "Imported APK • ${bytes(apkTarget.length())}", 12f, 0xFF9E9E9E.toInt())
                fullButton(page, "INSTALL ORIGINAL APK") { installApk(apkTarget) }
            }
            else -> text(page, "Select a marked installed fan game below, or choose USE AS TARGET on an imported APK.", 13f, 0xFFBDBDBD.toInt())
        }

        section(page, "MOD FILES FOR SELECTED TARGET")
        if (targetKey() == null) {
            text(page, "Choose a target before importing a mod.", 13f, 0xFF9E9E9E.toInt())
        } else {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(button("IMPORT .DLL / .SO", 0xFF7F1717.toInt()) { pick(PickerMode.MOD) }, weightParams())
            row.addView(button("CLEAR TARGET") {
                selectedPackage = null; selectedApkPath = null
                prefs.edit().remove("selected_package").remove("selected_apk_target").apply()
                render("Target cleared.")
            }, weightParams())
            page.addView(row)
            val mods = targetMods()
            if (mods.isEmpty()) text(page, "No mods imported for this target.", 13f, 0xFF9E9E9E.toInt())
            mods.forEach { file ->
                val rowMod = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                info.addView(textView(file.name, 14f, 0xFFEAEAEA.toInt(), true))
                info.addView(textView("${file.extension.uppercase(Locale.ROOT)} • ${bytes(file.length())} • STORED, NOT LOADED", 10f, 0xFFFFA0A0.toInt()))
                rowMod.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
                rowMod.addView(button("DELETE") {
                    file.delete()
                    render("Removed ${file.name} from this profile.")
                }, LinearLayout.LayoutParams(-2, dp(42)))
                page.addView(rowMod, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            }
        }

        section(page, "INSTALLED APP LIBRARY")
        text(page, "Only apps you explicitly mark as fan games get a profile here.", 12f, 0xFF9E9E9E.toInt())
        val marked = fanGames()
        val apps = getLaunchableApps().sortedWith(compareByDescending<LaunchableApp> { marked.contains(it.packageName) }.thenBy { it.label.lowercase(Locale.ROOT) })
        if (apps.isEmpty()) text(page, "No launchable apps found.", 13f, 0xFFBDBDBD.toInt())
        apps.forEach { app ->
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(9), dp(10), dp(9)); setBackgroundColor(0xFF151515.toInt()) }
            text(card, app.label, 16f, 0xFFFFFFFF.toInt(), true)
            text(card, app.packageName, 10f, 0xFF9E9E9E.toInt())
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val isMarked = marked.contains(app.packageName)
            row.addView(button(if (isMarked) "REMOVE FAN-GAME TAG" else "MARK AS FAN GAME", if (isMarked) 0xFF333333.toInt() else 0xFF7F1717.toInt()) {
                val updated = fanGames()
                if (isMarked) { updated.remove(app.packageName); if (selectedPackage == app.packageName) selectedPackage = null }
                else updated.add(app.packageName)
                saveFanGames(updated)
                render(if (isMarked) "Fan-game tag removed." else "Fan-game profile created.")
            }, weightParams())
            if (isMarked) row.addView(button("SELECT TARGET") {
                selectedPackage = app.packageName; selectedApkPath = null
                prefs.edit().putString("selected_package", app.packageName).remove("selected_apk_target").apply()
                render("Selected ${app.label}.")
            }, weightParams())
            card.addView(row)
            page.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        }
        section(page, "COMPATIBILITY NOTE")
        text(page, "This build does not bypass protections or inject code into another app. Android apps are sandboxed. A real mod needs a loader compatible with the exact fan game, engine version, and Quest architecture. A Windows DLL does not automatically work on Android. Stored files are not active mods.", 12f, 0xFFBDBDBD.toInt())
        prefs.edit().putString("selected_package", selectedPackage).putString("selected_apk_target", selectedApkPath).apply()
    }

    private fun validateInputs() {
        if (targetKey() == null) { render("STEP 1 NOT READY: select an installed fan game or imported APK first."); return }
        val targetFile = selectedApkPath?.let(::File)
        if (targetFile != null) {
            val info = try { packageManager.getPackageArchiveInfo(targetFile.absolutePath, 0) } catch (_: Exception) { null }
            if (!targetFile.exists() || info == null) { render("STEP 1 FAILED: Android could not read this APK."); return }
        }
        val mods = targetMods()
        if (mods.isEmpty()) { render("STEP 1 NOT READY: import a .DLL or .SO file into the selected target profile."); return }
        val invalid = mods.firstOrNull { file ->
            try {
                file.inputStream().use { stream ->
                    val b = ByteArray(4); val n = stream.read(b)
                    when (file.extension.lowercase(Locale.ROOT)) {
                        "dll" -> n < 2 || b[0] != 'M'.code.toByte() || b[1] != 'Z'.code.toByte()
                        "so" -> n < 4 || !b.contentEquals(byteArrayOf(0x7f.toByte(), 0x45, 0x4c, 0x46))
                        else -> true
                    }
                }
            } catch (_: Exception) { true }
        }
        if (invalid != null) { render("STEP 1 FAILED: ${invalid.name} has an unexpected file signature."); return }
        render("STEP 1 INPUT CHECK PASSED: target and ${mods.size} mod file(s) are readable. No APK was modified; mods remain stored, not loaded.")
    }

    private fun getLaunchableApps(): List<LaunchableApp> = try {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL).mapNotNull { resolve ->
            val pkg = resolve.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == packageName) return@mapNotNull null
            val label = try { resolve.loadLabel(packageManager)?.toString()?.takeIf { it.isNotBlank() } ?: pkg } catch (_: Exception) { pkg }
            LaunchableApp(label, pkg)
        }.distinctBy { it.packageName }
    } catch (_: Exception) { emptyList() }

    private fun showApks(parent: LinearLayout) {
        val files = File(filesDir, "apks").listFiles()?.filter { it.isFile && it.extension.equals("apk", true) }?.sortedByDescending { it.lastModified() }.orEmpty()
        if (files.isEmpty()) { text(parent, "No APKs imported yet.", 12f, 0xFF9E9E9E.toInt()); return }
        files.forEach { file ->
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(5), 0, dp(5)) }
            text(card, file.name, 13f, 0xFFEAEAEA.toInt(), true)
            text(card, bytes(file.length()), 10f, 0xFF9E9E9E.toInt())
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(button("USE AS TARGET", 0xFF7F1717.toInt()) {
                val info = try { packageManager.getPackageArchiveInfo(file.absolutePath, 0) } catch (_: Exception) { null }
                if (info == null) render("Android cannot read this APK; it may be incomplete.")
                else {
                    selectedPackage = null; selectedApkPath = file.absolutePath
                    prefs.edit().remove("selected_package").putString("selected_apk_target", file.absolutePath).apply()
                    render("Selected ${file.name} as target.")
                }
            }, weightParams())
            row.addView(button("INSTALL ORIGINAL") { installApk(file) }, weightParams())
            row.addView(button("DELETE") { file.delete(); render("Deleted ${file.name}.") }, weightParams())
            card.addView(row); parent.addView(card)
        }
    }

    private fun pick(mode: PickerMode) {
        if (mode == PickerMode.MOD && targetKey() == null) { render("Select a fan-game target before importing a mod."); return }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (mode == PickerMode.APK) "application/vnd.android.package-archive" else "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivityForResult(intent, if (mode == PickerMode.APK) REQUEST_APK else REQUEST_MOD)
    }

    @Deprecated("Platform result API used to keep dependencies minimal")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_APK && requestCode != REQUEST_MOD) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) { render("Import cancelled."); return }
        val mode = if (requestCode == REQUEST_APK) PickerMode.APK else PickerMode.MOD
        val name = displayName(uri) ?: "import_${System.currentTimeMillis()}"
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (mode == PickerMode.APK && extension != "apk") { render("Choose an .apk file."); return }
        if (mode == PickerMode.MOD && extension !in setOf("dll", "so")) { render("Choose a .dll or .so mod file."); return }
        val folder = if (mode == PickerMode.APK) File(filesDir, "apks") else {
            val key = targetKey() ?: run { render("Select a target first."); return }
            File(File(File(filesDir, "targets"), key), "mods")
        }
        if (!folder.exists() && !folder.mkdirs()) { render("Could not create private storage."); return }
        val safe = name.replace(Regex("[^A-Za-z0-9._() -]"), "_").take(180)
        val dest = File(folder, "${System.currentTimeMillis()}_$safe")
        try {
            contentResolver.openInputStream(uri).use { input ->
                if (input == null) throw IllegalStateException("Could not read selected file")
                FileOutputStream(dest).use { out -> input.copyTo(out, 1024 * 1024) }
            }
            render(if (mode == PickerMode.APK) "Imported ${dest.name}; choose USE AS TARGET or install the original." else "Stored ${dest.name}. Not active without a compatible game loader.")
        } catch (e: Exception) { dest.delete(); render("Import failed: ${e.message ?: "file error"}") }
    }

    private fun displayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: Exception) { null }

    private fun installApk(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            startActivityForResult(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")), REQUEST_INSTALL_SOURCE)
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            startActivity(Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri, "application/vnd.android.package-archive"); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) })
        } catch (e: Exception) { render("Could not open Android's installer: ${e.message ?: "unknown error"}") }
    }

    private fun launchGame(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) render("No launch activity for $pkg.") else startActivity(intent)
    }

    private fun section(parent: LinearLayout, title: String) {
        val v = textView(title, 16f, 0xFFFF5252.toInt(), true)
        v.setPadding(0, dp(16), 0, dp(7)); parent.addView(v)
    }

    private fun text(parent: LinearLayout, value: String, size: Float, color: Int, bold: Boolean = false) {
        val v = textView(value, size, color, bold); v.setPadding(0, dp(4), 0, dp(4)); parent.addView(v)
    }

    private fun textView(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun fullButton(parent: LinearLayout, label: String, color: Int = 0xFF292929.toInt(), action: () -> Unit) {
        parent.addView(button(label, color, action), fullButtonParams())
    }

    private fun fullButtonParams() = LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(7) }

    private fun step(parent: LinearLayout, title: String, detail: String, action: () -> Unit) {
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(11), dp(9), dp(11), dp(9)); setBackgroundColor(0xFF171717.toInt()) }
        text(card, title, 15f, 0xFFFF5252.toInt(), true)
        text(card, detail, 12f, 0xFFBDBDBD.toInt())
        fullButton(card, if (title.contains("STEP 1")) "VALIDATE PATCH INPUTS" else title.substringAfter("•").trim() + " — CHECK", 0xFF7F1717.toInt(), action)
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }

    private fun button(label: String, color: Int = 0xFF292929.toInt(), action: () -> Unit) = Button(this).apply {
        text = label; textSize = 10.5f; isAllCaps = false; setTextColor(0xFFFFFFFF.toInt())
        setBackgroundColor(color); setPadding(dp(4), dp(4), dp(4), dp(4)); minHeight = dp(42)
        setOnClickListener { action() }
    }

    private fun weightParams() = LinearLayout.LayoutParams(0, dp(46), 1f).apply { setMargins(dp(2), dp(4), dp(2), dp(4)) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun bytes(n: Long): String {
        if (n < 1024) return "$n B"
        val kb = n / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    companion object {
        private const val REQUEST_APK = 401
        private const val REQUEST_MOD = 402
        private const val REQUEST_INSTALL_SOURCE = 403
    }
}
