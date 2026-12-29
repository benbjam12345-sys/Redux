package com.fanforge.quest

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("fanforge_settings", MODE_PRIVATE) }
    private var selectedPackage: String? = null
    private var selectedApkPath: String? = null
    private var librarySearchQuery: String = ""

    private enum class PickerMode { APK, MOD }
    private data class LaunchableApp(val label: String, val packageName: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        selectedPackage = prefs.getString("selected_package", null)
        selectedApkPath = prefs.getString("selected_apk_target", null)
        render()
    }

    private fun fanGames(): MutableSet<String> =
        (prefs.getStringSet("fan_game_packages", emptySet()) ?: emptySet()).toMutableSet()

    private fun saveFanGames(packages: Set<String>) {
        prefs.edit().putStringSet("fan_game_packages", packages.toSet()).apply()
    }

    private fun activeTargetKey(): String? {
        // Use the APK package ID for installed and imported copies of the same game.
        // This prevents uploaded mods from appearing to disappear when switching
        // from the installed library entry to that game's imported APK.
        selectedPackage?.let { return "game_" + it }
        val path = selectedApkPath ?: return null
        val apk = File(path)
        if (!apk.isFile) return null
        val archive = try { packageManager.getPackageArchiveInfo(apk.absolutePath, 0) } catch (_: Exception) { null }
        val packageId = archive?.packageName
        if (!packageId.isNullOrBlank()) return "game_" + packageId
        return "imported_" + apk.nameWithoutExtension.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }

    private fun targetModDirectory(): File? {
        val key = activeTargetKey() ?: return null
        return File(File(File(filesDir, "targets"), key), "mods")
    }

    private fun targetModDirectories(): List<File> {
        val root = File(filesDir, "targets")
        val dirs = mutableListOf<File>()
        targetModDirectory()?.let { dirs.add(it) }

        // Read profiles created by older versions so uploaded mods don't appear to vanish
        // after the package-ID mapping fix or after switching between installed/imported APK.
        selectedPackage?.let { pkg ->
            dirs.add(File(File(root, "installed_" + pkg), "mods"))
        }
        selectedApkPath?.let { path ->
            val apk = File(path)
            val suffix = apk.nameWithoutExtension.replace(Regex("[^A-Za-z0-9._-]"), "_")
            dirs.add(File(File(root, "imported_" + suffix), "mods"))
            val info = try { packageManager.getPackageArchiveInfo(apk.absolutePath, 0) } catch (_: Exception) { null }
            info?.packageName?.let { pkg -> dirs.add(File(File(root, "installed_" + pkg), "mods")) }
        }

        return dirs.distinctBy { it.absolutePath }
    }

    private fun targetMods(): List<File> = targetModDirectories()
        .flatMap { it.listFiles()?.filter { f -> f.isFile && f.extension.lowercase(Locale.ROOT) in setOf("dll", "so") }.orEmpty() }
        .distinctBy { it.absolutePath }
        .sortedBy { it.name.lowercase(Locale.ROOT) }

    private fun latestPreparedApk(): File? = File(filesDir, "prepared").listFiles()
        ?.filter { it.isFile && it.extension.equals("apk", true) }
        ?.maxByOrNull { it.lastModified() }

    private fun render(notice: String? = null) {
        val marked = fanGames()
        selectedPackage?.let { if (!marked.contains(it)) selectedPackage = null }
        if (selectedApkPath != null && !File(selectedApkPath!!).isFile) selectedApkPath = null
        if (selectedPackage != null && selectedApkPath != null) selectedApkPath = null
        prefs.edit().putString("selected_package", selectedPackage)
            .putString("selected_apk_target", selectedApkPath).apply()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF171A1F.toInt())
        }
        setContentView(root)

        val leftScroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(0xFF1E2329.toInt())
        }
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(14), dp(26))
        }
        leftScroll.addView(left)
        root.addView(leftScroll, LinearLayout.LayoutParams(0, -1, 0.39f))

        val rightScroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(0xFF171A1F.toInt())
        }
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(28))
        }
        rightScroll.addView(right)
        root.addView(rightScroll, LinearLayout.LayoutParams(0, -1, 0.61f))

        // LEFT SIDE: library and APK input.
        addText(left, "FANFORGE", 25f, 0xFFB5C2CF.toInt(), true)
        addText(left, "YOUR GAMES", 21f, 0xFFFFFFFF.toInt(), true)
        addText(left, "Choose an installed game or import a fan-game APK.", 13f, 0xFFBDBDBD.toInt())
        addButton(left, "↻  SCAN LIBRARY", 0xFF303741.toInt()) {
            render("Library refreshed. Choose a game on the left or import an APK.")
        }
        addButton(left, "+  IMPORT GAME APK", 0xFF52677C.toInt()) {
            openPicker(PickerMode.APK)
        }

        addSection(left, "INSTALLED LIBRARY")
        addText(left, "Search by game name, such as Gorilla Tag.", 12f, 0xFFB6C0CA.toInt())

        val apps = getLaunchableApps().sortedWith(
            compareByDescending<LaunchableApp> { marked.contains(it.packageName) }
                .thenBy { it.label.lowercase(Locale.ROOT) }
        )
        val appList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val searchBox = EditText(this).apply {
            hint = "Search games…"
            setSingleLine(true)
            textSize = 16f
            setTextColor(0xFFE4E8ED.toInt())
            setHintTextColor(0xFF9AA6B2.toInt())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(0xFF303741.toInt())
            setText(librarySearchQuery)
        }
        left.addView(searchBox, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(6); bottomMargin = dp(6) })
        left.addView(appList, LinearLayout.LayoutParams(-1, -2))
        renderAppCards(appList, apps, librarySearchQuery)
        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                librarySearchQuery = s?.toString().orEmpty()
                renderAppCards(appList, apps, librarySearchQuery)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        addSection(left, "IMPORTED APKS")
        renderApks(left)

        // RIGHT SIDE: selected target plus three large clickable step boxes.
        addText(right, "PATCH WORKFLOW", 25f, 0xFFFFFFFF.toInt(), true)
        addText(right, "Choose a game or import an APK on the left, then click each step.", 14f, 0xFFBDBDBD.toInt())
        if (!notice.isNullOrBlank()) {
            val noticeCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setBackgroundColor(0xFF2B333C.toInt())
            }
            addText(noticeCard, notice, 13f, 0xFFD3DCE5.toInt(), true)
            right.addView(noticeCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }

        val targetCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(0xFF29313A.toInt())
        }
        addText(targetCard, "SELECTED TARGET", 13f, 0xFFB5C2CF.toInt(), true)
        addText(targetCard, currentTargetName() ?: "No game or APK selected", 19f, 0xFFFFFFFF.toInt(), true)
        addText(targetCard, when {
            selectedPackage != null -> selectedPackage!!
            selectedApkPath != null -> "Imported APK: " + File(selectedApkPath!!).name
            else -> "Select a game on the left or press IMPORT GAME APK."
        }, 12f, 0xFFBDBDBD.toInt())
        if (activeTargetKey() != null) {
            val storedMods = targetMods()
            addText(targetCard, storedMods.size.toString() + " mod file(s) for this target", 12f, 0xFFB6C0CA.toInt())
            storedMods.forEach { mod ->
                addText(targetCard, "UPLOADED ✓  " + mod.name, 12f, 0xFF9BC4AE.toInt(), true)
            }
        }
        right.addView(targetCard, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(10); bottomMargin = dp(10)
        })

        addStepCard(
            right, "1", "PATCH",
            "Choose a target and add your .DLL or .SO file. This step checks the files and explains what is missing.",
            "PATCH / VALIDATE INPUTS", 0xFF2B333C.toInt(),
            action = { validatePatchInputs() },
            extraButton = "IMPORT DLL / SO",
            extraAction = { openPicker(PickerMode.MOD) }
        )
        addStepCard(
            right, "2", "REMOVE RESTRICTIONS",
            "Run the compatibility/patch check for the selected target.",
            "RUN STEP 2 CHECK", 0xFF252C34.toInt(),
            action = { showRestrictionNotice() }
        )
        addStepCard(
            right, "3", "INSTALL MODIFIED APK",
            "Install a prepared modified APK when one has genuinely been created. This version does not fabricate one.",
            "INSTALL MODIFIED APK", 0xFF303741.toInt(),
            action = { installModifiedApk() }
        )
        addText(right, "Files marked UPLOADED are stored in this target profile. They are not running mods yet: the exact fan game needs a compatible loader and patch adapter.",
            12f, 0xFFB6C0CA.toInt())
    }


    private fun renderAppCards(container: LinearLayout, apps: List<LaunchableApp>, query: String) {
        container.removeAllViews()
        val filtered = apps.filter {
            query.isBlank() ||
                it.label.contains(query.trim(), ignoreCase = true) ||
                it.packageName.contains(query.trim(), ignoreCase = true)
        }
        if (filtered.isEmpty()) {
            val message = if (query.isBlank()) "No launchable apps found."
                else "No installed games match '" + query + "'. Try another search."
            addText(container, message, 14f, 0xFFB6C0CA.toInt())
            return
        }
        val marked = fanGames()
        filtered.forEach { app ->
            val isSelected = selectedPackage == app.packageName
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setBackgroundColor(if (isSelected) 0xFF35424F.toInt() else 0xFF252C34.toInt())
                isClickable = true
                isFocusable = true
                setOnClickListener { selectInstalledGame(app) }
            }
            addText(card, app.label, 15f, 0xFFF0F2F5.toInt(), true)
            addText(card, app.packageName, 10f, 0xFFB6C0CA.toInt())
            val label = if (isSelected) "SELECTED GAME"
                else if (marked.contains(app.packageName)) "FAN-GAME PROFILE" else "INSTALLED APP"
            addText(card, label, 10f, 0xFFD0D7DF.toInt(), true)
            val color = if (isSelected) 0xFF52677C.toInt() else 0xFF3B4652.toInt()
            addButton(card, if (isSelected) "SELECTED ✓" else "SELECT GAME", color) {
                selectInstalledGame(app)
            }
            container.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        }
    }

    private fun currentTargetName(): String? {
        selectedPackage?.let { pkg ->
            return getLaunchableApps().firstOrNull { it.packageName == pkg }?.label ?: pkg
        }
        selectedApkPath?.let { return File(it).name }
        return null
    }

    private fun selectInstalledGame(app: LaunchableApp) {
        val updated = fanGames()
        updated.add(app.packageName)
        saveFanGames(updated)
        selectedPackage = app.packageName
        selectedApkPath = null
        prefs.edit().putString("selected_package", app.packageName).remove("selected_apk_target").apply()
        render("Selected " + app.label + ". Import a compatible mod file in Step 1.")
    }

    private fun addStepCard(
        parent: LinearLayout,
        number: String,
        title: String,
        detail: String,
        primaryLabel: String,
        background: Int,
        action: () -> Unit,
        extraButton: String? = null,
        extraAction: (() -> Unit)? = null
    ) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(14))
            setBackgroundColor(background)
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }
        addText(card, "STEP " + number, 13f, 0xFFD3DCE5.toInt(), true)
        addText(card, title, 22f, 0xFFFFFFFF.toInt(), true)
        addText(card, detail, 14f, 0xFFD8DEE5.toInt())
        if (extraButton != null && extraAction != null) addButton(card, extraButton, 0xFF39434E.toInt(), extraAction)
        addButton(card, primaryLabel, 0xFF52677C.toInt(), action)
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(9); bottomMargin = dp(2)
        })
    }

    private fun validatePatchInputs() {
        if (activeTargetKey() == null) {
            AlertDialog.Builder(this)
                .setTitle("Choose a game first")
                .setMessage("Select an installed game on the left, or tap IMPORT GAME APK. Then run validation again.")
                .setPositiveButton("IMPORT APK") { _, _ -> openPicker(PickerMode.APK) }
                .setNegativeButton("OK", null)
                .show()
            return
        }

        val apkFile = selectedApkPath?.let(::File)
        if (apkFile != null) {
            val info = try { packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0) } catch (_: Exception) { null }
            if (!apkFile.isFile || info == null) {
                render("The selected APK cannot be read. Import a valid, complete APK and select it again.")
                return
            }
        } else {
            try {
                packageManager.getApplicationInfo(selectedPackage!!, 0)
            } catch (_: Exception) {
                render("The selected game is no longer installed. Scan the library and select it again.")
                return
            }
        }

        val mods = targetMods()
        if (mods.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Add a mod file first")
                .setMessage("No .DLL or .SO is stored for this target yet. Choose IMPORT MOD, then run validation again.")
                .setPositiveButton("IMPORT MOD") { _, _ -> openPicker(PickerMode.MOD) }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        val errors = mods.mapNotNull { mod ->
            try {
                mod.inputStream().use { input ->
                    val header = ByteArray(4)
                    val count = input.read(header)
                    val valid = when (mod.extension.lowercase(Locale.ROOT)) {
                        "dll" -> count >= 2 && header[0] == 0x4D.toByte() && header[1] == 0x5A.toByte()
                        "so" -> count >= 4 && header.contentEquals(byteArrayOf(0x7F.toByte(), 0x45, 0x4C, 0x46))
                        else -> false
                    }
                    if (valid) null else mod.name + " has an unexpected file signature."
                }
            } catch (_: Exception) {
                "Could not read " + mod.name + "."
            }
        }

        if (errors.isNotEmpty()) {
            render("Input check failed: " + errors.joinToString(" ") + " Import a correct DLL/SO file and try again.")
            return
        }
        val targetPackage = selectedTargetPackageId()
        val targetLooksLikeCoreTag = targetPackage.equals("com.CoreLLCs.CoreTag", ignoreCase = true) ||
            (currentTargetName()?.contains("Core Tag", ignoreCase = true) == true)
        val hasSeralythMenu = mods.any { it.name.contains("seralyth", ignoreCase = true) }
        if (targetLooksLikeCoreTag && hasSeralythMenu) {
            render("FILE CHECK PASSED — COMPATIBILITY NOT PASSED. This target is Core Tag, but the uploaded file is Seralyth Menu. The file can be read, but that does not make it a Core Tag mod. Step 2 will explain the mismatch; no patch has been applied.")
        } else {
            render("STEP 1 COMPLETE — FILE VALIDATION PASSED. Target found; " + mods.size +
                " uploaded mod file(s) are readable. This is only a file check, not a successful game patch. Open Step 2 for compatibility details.")
        }
    }

    private fun selectedTargetPackageId(): String? {
        selectedPackage?.let { return it }
        val path = selectedApkPath ?: return null
        val apk = File(path)
        return try {
            packageManager.getPackageArchiveInfo(apk.absolutePath, 0)?.packageName
        } catch (_: Exception) {
            null
        }
    }

    private fun showRestrictionNotice() {
        val target = currentTargetName() ?: "No target selected"
        val packageId = selectedTargetPackageId()
        val mods = targetMods()
        val looksLikeCoreTag = packageId.equals("com.CoreLLCs.CoreTag", ignoreCase = true) ||
            target.contains("Core Tag", ignoreCase = true)
        val isOfficialGorillaTag = packageId.equals(OFFICIAL_GORILLA_TAG_PACKAGE, ignoreCase = true)
        val hasSeralythMenu = mods.any { it.name.contains("seralyth", ignoreCase = true) }
        val hasDll = mods.any { it.extension.equals("dll", ignoreCase = true) }
        val hasSo = mods.any { it.extension.equals("so", ignoreCase = true) }

        if (looksLikeCoreTag && hasSeralythMenu) {
            val installedGorillaTag = findOfficialGorillaTag()
            val dialog = AlertDialog.Builder(this)
                .setTitle("This DLL targets a different game")
                .setMessage(
                    "Selected target: " + target + "\nPackage: " + (packageId ?: "unknown") +
                    "\nUploaded file: Seralyth Menu DLL\n\n" +
                    "The file is readable, but Seralyth Menu is documented for Gorilla Tag, not Core Tag. " +
                    "No restriction has been removed and no APK has been patched.\n\n" +
                    "You can switch to the installed Gorilla Tag app (if present), or keep Core Tag and use a mod specifically built for Core Tag."
                )
                .setNegativeButton("KEEP CORE TAG", null)
                .setNeutralButton("IMPORT GORILLA TAG APK") { _, _ ->
                    stageCurrentModsForTargetSwitch()
                    openPicker(PickerMode.APK)
                }
            if (installedGorillaTag != null) {
                dialog.setPositiveButton("SWITCH TO GORILLA TAG") { _, _ ->
                    switchToGorillaTag(installedGorillaTag)
                }
            } else {
                dialog.setPositiveButton("SEARCH LIBRARY") { _, _ ->
                    librarySearchQuery = "Gorilla Tag"
                    render("Searching the installed library for Gorilla Tag. If it is not listed, import its APK.")
                }
            }
            dialog.show()
            return
        }

        val message: String
        val title: String
        when {
            activeTargetKey() == null -> {
                title = "Step 2 needs a target"
                message = "Select an installed game or import its APK first, then run Step 1."
            }
            mods.isEmpty() -> {
                title = "Step 2 needs a mod file"
                message = "No uploaded DLL/SO was found for this target. Import a mod in Step 1, then validate again."
            }
            isOfficialGorillaTag && hasSeralythMenu -> {
                title = "Target matches Seralyth's game"
                message = "The selected package is Gorilla Tag and the uploaded file is Seralyth Menu. Step 1 only confirmed that the file is readable. This manager does not install the BepInEx/Quest loader or write a plugin into Gorilla Tag's private files. The mod will only run when a compatible loader is already installed and configured. No modified APK was generated."
            }
            hasDll -> {
                title = "DLL loader required"
                message = "Target: " + target + "\nPackage: " + (packageId ?: "unknown") +
                    "\nUploaded files: " + mods.size +
                    "\n\nThe uploaded DLL is stored and readable, but this app has no compatible loader/patch adapter registered for this target. It cannot remove restrictions or produce a working modified APK from the file alone."
            }
            hasSo -> {
                title = "Native library loader required"
                message = "Target: " + target + "\nPackage: " + (packageId ?: "unknown") +
                    "\nUploaded files: " + mods.size +
                    "\n\nThe .so file is stored and readable, but this app has not verified its ABI, entry point, or compatibility with a loader for this game. No modified APK was produced."
            }
            else -> {
                title = "No compatible patch adapter"
                message = "Target: " + target + "\nPackage: " + (packageId ?: "unknown") +
                    "\nUploaded files: " + mods.size +
                    "\n\nNo patch adapter is registered for this game's package, so this step has not changed game code or produced a modified APK."
            }
        }

        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun findOfficialGorillaTag(): LaunchableApp? {
        val apps = getLaunchableApps()
        return apps.firstOrNull { it.packageName.equals(OFFICIAL_GORILLA_TAG_PACKAGE, ignoreCase = true) }
            ?: apps.firstOrNull {
                it.label.contains("Gorilla Tag", ignoreCase = true) &&
                    !it.label.contains("Core Tag", ignoreCase = true)
            }
    }

    private fun stageCurrentModsForTargetSwitch(): Int {
        val stage = File(filesDir, "pending_mod_transfer")
        if (stage.exists()) stage.deleteRecursively()
        if (!stage.mkdirs()) return 0
        var copied = 0
        targetMods().forEach { mod ->
            try {
                mod.copyTo(File(stage, mod.name), overwrite = true)
                copied++
            } catch (_: Exception) { }
        }
        prefs.edit().putBoolean("pending_mod_transfer", copied > 0).apply()
        return copied
    }

    private fun copyPendingModsToSelectedTarget(): Int {
        if (!prefs.getBoolean("pending_mod_transfer", false)) return 0
        if (!selectedTargetPackageId().equals(OFFICIAL_GORILLA_TAG_PACKAGE, ignoreCase = true)) return -1
        val stage = File(filesDir, "pending_mod_transfer")
        val targetDir = targetModDirectory() ?: return -1
        if (!targetDir.exists() && !targetDir.mkdirs()) return -1
        var copied = 0
        stage.listFiles()?.filter { it.isFile && it.extension.lowercase(Locale.ROOT) in setOf("dll", "so") }?.forEach { file ->
            try {
                var destination = File(targetDir, file.name)
                if (destination.exists()) destination = File(targetDir, System.currentTimeMillis().toString() + "_" + file.name)
                file.copyTo(destination, overwrite = false)
                copied++
            } catch (_: Exception) { }
        }
        stage.deleteRecursively()
        prefs.edit().putBoolean("pending_mod_transfer", false).apply()
        return copied
    }

    private fun switchToGorillaTag(app: LaunchableApp) {
        val previousMods = targetMods()
        val updated = fanGames()
        updated.add(app.packageName)
        saveFanGames(updated)
        selectedPackage = app.packageName
        selectedApkPath = null
        prefs.edit().putString("selected_package", app.packageName)
            .remove("selected_apk_target").apply()

        val targetDir = targetModDirectory()
        var copied = 0
        if (targetDir != null) {
            if (!targetDir.exists()) targetDir.mkdirs()
            previousMods.forEach { mod ->
                try {
                    var destination = File(targetDir, mod.name)
                    if (destination.exists()) destination = File(targetDir, System.currentTimeMillis().toString() + "_" + mod.name)
                    mod.copyTo(destination, overwrite = false)
                    copied++
                } catch (_: Exception) { }
            }
        }
        render("Switched to " + app.label + ". Copied " + copied +
            " mod file(s) into its FanForge profile. This only organizes the files; a compatible Quest/BepInEx loader is still required for a DLL to run.")
    }

    private fun installModifiedApk() {
        val prepared = latestPreparedApk()
        if (prepared != null) {
            installApk(prepared)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("No modified APK yet")
            .setMessage("Step 1 can validate your inputs, but this version does not contain a game-specific patch adapter to generate a modified APK. Nothing will be installed until a real output APK exists.")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun getLaunchableApps(): List<LaunchableApp> = try {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL).mapNotNull { resolve ->
            val pkg = resolve.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == packageName) return@mapNotNull null
            val label = try { resolve.loadLabel(packageManager)?.toString()?.takeIf { it.isNotBlank() } ?: pkg }
                catch (_: Exception) { pkg }
            LaunchableApp(label, pkg)
        }.distinctBy { it.packageName }
    } catch (_: Exception) { emptyList() }

    private fun renderApks(parent: LinearLayout) {
        val folder = File(filesDir, "apks")
        val files = folder.listFiles()?.filter { it.isFile && it.extension.equals("apk", true) }
            ?.sortedByDescending { it.lastModified() }.orEmpty()
        if (files.isEmpty()) {
            addText(parent, "No APKs imported yet.", 12f, 0xFFB6C0CA.toInt())
            return
        }
        files.forEach { file ->
            val selected = selectedApkPath == file.absolutePath
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setBackgroundColor(if (selected) 0xFF35424F.toInt() else 0xFF252C34.toInt())
            }
            addText(card, file.name, 13f, 0xFFFFFFFF.toInt(), true)
            addText(card, formatBytes(file.length()), 11f, 0xFFB6C0CA.toInt())
            addButton(card, if (selected) "SELECTED APK ✓" else "USE THIS APK", 0xFF3B4A59.toInt()) {
                val info = try { packageManager.getPackageArchiveInfo(file.absolutePath, 0) } catch (_: Exception) { null }
                if (info == null) render("Android could not read this APK. It may be incomplete.")
                else {
                    selectedPackage = null
                    selectedApkPath = file.absolutePath
                    prefs.edit().remove("selected_package").putString("selected_apk_target", file.absolutePath).apply()
                    render("Selected " + file.name + " as the active APK target.")
                }
            }
            addButton(card, "INSTALL ORIGINAL APK", 0xFF3B4652.toInt()) { installApk(file) }
            parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
    }

    private fun openPicker(mode: PickerMode) {
        if (mode == PickerMode.MOD && activeTargetKey() == null) {
            AlertDialog.Builder(this)
                .setTitle("Choose a target first")
                .setMessage("Select a game or import an APK before adding a mod file.")
                .setPositiveButton("IMPORT APK") { _, _ -> openPicker(PickerMode.APK) }
                .setNegativeButton("OK", null)
                .show()
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (mode == PickerMode.APK) "application/vnd.android.package-archive" else "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, if (mode == PickerMode.APK) REQUEST_APK else REQUEST_MOD)
        } catch (e: Exception) {
            render("Could not open the file picker: " + (e.message ?: "unknown error"))
        }
    }

    @Deprecated("Activity result API retained to keep this project lightweight")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_INSTALL_SOURCE) {
            render("Return here and tap INSTALL again if Android's install permission was enabled.")
            return
        }
        if (requestCode != REQUEST_APK && requestCode != REQUEST_MOD) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            render("Import cancelled.")
            return
        }
        importUri(uri, if (requestCode == REQUEST_APK) PickerMode.APK else PickerMode.MOD)
    }

    private fun importUri(uri: Uri, mode: PickerMode) {
        val displayName = queryDisplayName(uri) ?: ("import_" + System.currentTimeMillis())
        val extension = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (mode == PickerMode.APK && extension != "apk") {
            render("Choose a file ending in .apk.")
            return
        }
        if (mode == PickerMode.MOD && extension !in setOf("dll", "so")) {
            render("Choose a .DLL or .SO file.")
            return
        }
        val destinationDir = if (mode == PickerMode.APK) File(filesDir, "apks") else targetModDirectory()
        if (destinationDir == null) {
            render("Select a game or APK before importing a mod.")
            return
        }
        if (!destinationDir.exists() && !destinationDir.mkdirs()) {
            render("Could not create private file storage.")
            return
        }
        val safeName = displayName.replace(Regex("[^A-Za-z0-9._() -]"), "_").take(180)
        val destination = File(destinationDir, System.currentTimeMillis().toString() + "_" + safeName)
        try {
            contentResolver.openInputStream(uri).use { input ->
                if (input == null) throw IllegalStateException("Could not read selected file")
                FileOutputStream(destination).use { output -> input.copyTo(output, 1024 * 1024) }
            }
            if (mode == PickerMode.APK) {
                val info = try { packageManager.getPackageArchiveInfo(destination.absolutePath, 0) } catch (_: Exception) { null }
                if (info == null) {
                    destination.delete()
                    render("That file was not recognized as a valid APK. Choose a complete fan-game APK.")
                    return
                }
                // An imported APK immediately becomes the active target—no extra step required.
                selectedPackage = null
                selectedApkPath = destination.absolutePath
                prefs.edit().remove("selected_package").putString("selected_apk_target", destination.absolutePath).apply()
                val transferred = copyPendingModsToSelectedTarget()
                if (transferred > 0) {
                    render("APK imported and selected: " + destination.name + ". Copied " + transferred +
                        " staged mod file(s) to this target profile. Files are stored only; a compatible loader is needed to run them.")
                } else if (transferred == -1) {
                    render("APK imported and selected: " + destination.name +
                        ". The staged Seralyth file was not copied because this APK is not the official Gorilla Tag package. Use a compatible mod for this target.")
                } else {
                    render("APK imported and selected: " + destination.name + ". Step 1 is ready for a mod file.")
                }
            } else {
                render("UPLOADED ✓  " + destination.name + " — file copied into this game's profile. It is stored, not active; a compatible loader is required before the game can run it.")
            }
        } catch (e: Exception) {
            destination.delete()
            render("Import failed: " + (e.message ?: "file or storage error"))
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (_: Exception) { null }

    private fun installApk(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            try {
                startActivityForResult(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + packageName)),
                    REQUEST_INSTALL_SOURCE
                )
            } catch (_: Exception) {
                render("Android's install permission screen could not be opened.")
            }
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, packageName + ".fileprovider", file)
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: Exception) {
            render("Could not open Android's installer: " + (e.message ?: "unknown error"))
        }
    }

    private fun addSection(parent: LinearLayout, label: String) {
        val title = textView(label, 17f, 0xFFB5C2CF.toInt(), true)
        title.setPadding(0, dp(13), 0, dp(6))
        parent.addView(title)
    }

    private fun addText(parent: LinearLayout, value: String, size: Float, color: Int, bold: Boolean = false) {
        val view = textView(value, size, color, bold)
        view.setPadding(0, dp(4), 0, dp(4))
        parent.addView(view)
    }

    private fun textView(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun addButton(
        parent: LinearLayout,
        label: String,
        background: Int = 0xFF303741.toInt(),
        action: () -> Unit
    ) {
        val view = Button(this).apply {
            text = label
            textSize = 13f
            isAllCaps = false
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(background)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            minHeight = dp(48)
            setOnClickListener { action() }
        }
        parent.addView(view, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(5) })
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return bytes.toString() + " B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    companion object {
        private const val REQUEST_APK = 401
        private const val REQUEST_MOD = 402
        private const val REQUEST_INSTALL_SOURCE = 403
        private const val OFFICIAL_GORILLA_TAG_PACKAGE = "com.AnotherAxiom.GorillaTag"
    }
}
