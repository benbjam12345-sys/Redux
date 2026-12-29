#!/usr/bin/env python3
"""Apply the Questloader native .so import/load fix to a clean GamePort source checkout."""
from pathlib import Path
import re
import sys

root = Path(sys.argv[1]).resolve()

def read(rel):
    path = root / rel
    if not path.is_file():
        raise SystemExit("Missing expected source file: " + rel)
    return path.read_text(encoding="utf-8")

def write(rel, value):
    path = root / rel
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(value, encoding="utf-8")

def replace_once(rel, old, new, label):
    value = read(rel)
    count = value.count(old)
    if count != 1:
        raise SystemExit("Patch anchor for " + label + " expected once in " + rel + ", found " + str(count))
    write(rel, value.replace(old, new, 1))

# Preserve the uploaded Questloader package name and move the version code forward.
replace_once("app/build.gradle.kts", 'applicationId = "app.gameport"', 'applicationId = "nkhhi.questloader.fixedmods"', "Questloader application ID")
replace_once("app/build.gradle.kts", "versionCode = 1100", "versionCode = 22", "Questloader version code")
replace_once("app/build.gradle.kts", 'versionName = "0.11.0"', 'versionName = "1.8.5"', "Questloader version name")
replace_once("app/build.gradle.kts", 'applicationIdSuffix = ".dev"', 'applicationIdSuffix = ""', "keep Questloader package ID")
replace_once("app/src/main/res/values/strings.xml", '<string name="app_name">GamePort</string>', '<string name="app_name">Questloader Mod Loader</string>', "Questloader launcher label")

# The selected imported libraries are part of the patch context; paths are stored privately per game.
rel = "core/patch/src/main/kotlin/app/gameport/core/patch/ApkPatch.kt"
replace_once(
    rel,
    '    val owner: String = DEFAULT_OWNER,\n',
    '    /** Native Quest mod libraries imported for this game. Streamed into the patched APK; never held in memory. */\n    val modLibraryFiles: List<File> = emptyList(),\n    val owner: String = DEFAULT_OWNER,\n',
    "PatchContext mod library files",
)

rel = "core/patch/src/main/kotlin/app/gameport/core/patch/GamePatcher.kt"
replace_once(
    rel,
    "import app.gameport.core.patch.patches.CloudHookPatch\n",
    "import app.gameport.core.patch.patches.CloudHookPatch\nimport app.gameport.core.patch.patches.ModLibraryPatch\n",
    "ModLibraryPatch import",
)
replace_once(
    rel,
    "SteamShimPatch, CloudHookPatch",
    "SteamShimPatch, ModLibraryPatch, CloudHookPatch",
    "ModLibraryPatch catalog entry",
)

# Imported files accompany both normal installs/repatches and early patching during a download.
rel = "core/install/src/main/kotlin/app/gameport/core/install/GameInstallRepository.kt"
replace_once(
    rel,
    "owner = context.packageName, storeDisguise = disguiseInForce(game.appId), allFilesAccess = gameSettings.get(game.appId).allFilesAccess)",
    "owner = context.packageName, storeDisguise = disguiseInForce(game.appId), allFilesAccess = gameSettings.get(game.appId).allFilesAccess, modLibraryFiles = ModLibraryStore.selectedForPatch(context, game.appId))",
    "normal patch context",
)
replace_once(
    rel,
    "allFilesAccess = gameSettings.get(appId).allFilesAccess), patches)",
    "allFilesAccess = gameSettings.get(appId).allFilesAccess, modLibraryFiles = ModLibraryStore.selectedForPatch(context, appId)), patches)",
    "repatch context",
)
replace_once(
    rel,
    'check(stillToCome + SpaceNeeds.toPatch(input.length()) <= directory.usableSpace) { "no room to patch early" }',
    'check(stillToCome + SpaceNeeds.toPatch(input.length()) + ModLibraryStore.totalBytes(context, game.appId) <= directory.usableSpace) { "no room to patch early" }',
    "early-patch native-library storage estimate",
)
replace_once(
    rel,
    'if (!patchedEarly) notEnoughSpaceToPatch(directory, downloaded)?.let { return@launch fail(game.appId, it) }',
    'if (!patchedEarly) notEnoughSpaceToPatch(directory, downloaded, ModLibraryStore.totalBytes(context, game.appId))?.let { return@launch fail(game.appId, it) }',
    "normal-patch native-library storage estimate",
)
replace_once(
    rel,
    'private fun notEnoughSpaceToPatch(directory: File, apks: List<File>): InstallError? {\n        val needed = SpaceNeeds.toPatch(apks.sumOf { it.length() })',
    'private fun notEnoughSpaceToPatch(directory: File, apks: List<File>, extraBytes: Long = 0L): InstallError? {\n        val needed = SpaceNeeds.toPatch(apks.sumOf { it.length() }) + extraBytes',
    "repatch native-library storage estimate",
)

# A changed hook requires already-patched games to be repatched.
rel = "core/patch/src/main/kotlin/app/gameport/core/patch/PatchVersioning.kt"
value = read(rel)
value, count = re.subn(r"const val GENERATION = (\d+)", lambda m: "const val GENERATION = " + str(int(m.group(1)) + 1), value, count=1)
if count != 1:
    raise SystemExit("Could not bump patch generation")
write(rel, value)

# Add the native loader to the in-game hook before the Unity activity begins.
rel = "hook/src/android/java/app/gameport/hook/GamePortHookProvider.java"
replace_once(
    rel,
    "        if (context == null) return false;\n",
    "        if (context == null) return false;\n        ModNativeLibraryLoader.schedule(context);\n",
    "startup native library loader hook",
)

store = r'''package app.gameport.core.install;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Imports ARM64 shared objects without loading a complete file into memory. */
public final class ModLibraryStore {
    public static final long MAX_IMPORT_BYTES = 1024L * 1024L * 1024L;
    private static final int BUFFER_BYTES = 64 * 1024;

    private ModLibraryStore() { }

    private static File directory(Context context, int appId) throws IOException {
        File directory = new File(context.getFilesDir(), "mod-libraries/" + appId);
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("Could not create the mod library folder.");
        }
        return directory;
    }

    /** The original QLImport component kept uploads here; continue reading that folder after upgrading. */
    private static File legacyDirectory(Context context) {
        return new File(context.getFilesDir(), "mod_imports");
    }

    public static List<File> list(Context context, int appId) {
        try {
            java.util.Map<String, File> byName = new java.util.LinkedHashMap<>();
            File[] legacy = legacyDirectory(context).listFiles();
            if (legacy != null) {
                for (File entry : legacy) {
                    if (entry.isFile() && validName(entry.getName()) && entry.length() > 0 && entry.length() <= MAX_IMPORT_BYTES) {
                        byName.put(entry.getName(), entry);
                    }
                }
            }
            File[] current = directory(context, appId).listFiles();
            if (current != null) {
                for (File entry : current) {
                    if (entry.isFile() && validName(entry.getName()) && entry.length() > 0 && entry.length() <= MAX_IMPORT_BYTES) {
                        byName.put(entry.getName(), entry);
                    }
                }
            }
            List<File> result = new ArrayList<>(byName.values());
            result.sort(Comparator.comparing(file -> file.getName().toLowerCase(Locale.ROOT)));
            return result;
        } catch (IOException ignored) {
            return new ArrayList<>();
        }
    }

    public static long totalBytes(Context context, int appId) {
        long total = 0L;
        for (File file : list(context, appId)) {
            long size = file.length();
            if (Long.MAX_VALUE - total < size) return Long.MAX_VALUE;
            total += size;
        }
        return total;
    }

    private static File selectionFile(Context context, int appId) throws IOException {
        return new File(directory(context, appId), ".selected-library");
    }

    private static String selectedName(Context context, int appId) {
        try {
            File file = selectionFile(context, appId);
            if (!file.isFile()) return null;
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(file),
                            java.nio.charset.StandardCharsets.UTF_8))) {
                String name = reader.readLine();
                return validName(name) ? name : null;
            }
        } catch (IOException ignored) {
            return null;
        }
    }

    /** Select exactly one imported library for the next patch/install. */
    public static boolean selectLibrary(Context context, int appId, String name) {
        if (!validName(name)) return false;
        boolean found = false;
        for (File candidate : list(context, appId)) {
            if (candidate.getName().equals(name) && candidate.isFile() && candidate.length() > 0) {
                found = true;
                break;
            }
        }
        if (!found) return false;
        try (FileOutputStream output = new FileOutputStream(selectionFile(context, appId), false)) {
            output.write((name + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            output.flush();
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    /** Return the chosen library only; if several old imports exist, require the user to choose one. */
    public static List<File> selectedForPatch(Context context, int appId) {
        List<File> all = list(context, appId);
        if (all.isEmpty()) return all;
        String selected = selectedName(context, appId);
        if (selected != null) {
            for (File file : all) {
                if (file.getName().equals(selected)) {
                    List<File> result = new ArrayList<>();
                    result.add(file);
                    return result;
                }
            }
        }
        if (all.size() == 1) {
            selectLibrary(context, appId, all.get(0).getName());
            return all;
        }
        return new ArrayList<>();
    }

    public static boolean delete(Context context, int appId, String name) {
        if (!validName(name)) return false;
        try {
            File file = new File(directory(context, appId), name);
            File legacy = new File(legacyDirectory(context), name);
            boolean localOk = !file.exists() || file.delete();
            boolean legacyOk = !legacy.exists() || legacy.delete();
            if (name.equals(selectedName(context, appId))) {
                File marker = selectionFile(context, appId);
                if (marker.exists() && !marker.delete()) return false;
            }
            return localOk && legacyOk;
        } catch (IOException ignored) {
            return false;
        }
    }

    /** Insert a single .so or every valid ARM64 .so found inside a ZIP archive. */
    public static List<File> insertSelection(Context context, int appId, Uri uri) throws IOException {
        String displayName = null;
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(uri,
                    new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) displayName = cursor.getString(column);
            }
        } finally {
            if (cursor != null) cursor.close();
        }
        if (displayName != null && displayName.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            return importArchive(context, appId, uri);
        }
        List<File> result = new ArrayList<>();
        result.add(importLibrary(context, appId, uri));
        return result;
    }

    public static List<File> importArchive(Context context, int appId, Uri uri) throws IOException {
        final long maxArchiveExpandedBytes = MAX_IMPORT_BYTES;
        File folder = directory(context, appId);
        List<File> imported = new ArrayList<>();
        long expanded = 0L;
        try (InputStream raw = context.getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new IOException("Could not open the selected ZIP file.");
            try (ZipInputStream zip = new ZipInputStream(raw)) {
                ZipEntry entry;
                byte[] buffer = new byte[BUFFER_BYTES];
                while ((entry = zip.getNextEntry()) != null) {
                    if (entry.isDirectory()) {
                        zip.closeEntry();
                        continue;
                    }
                    String entryPath = entry.getName();
                    String base = entryPath.substring(Math.max(entryPath.lastIndexOf('/'), entryPath.lastIndexOf('\\')) + 1);
                    if (!base.toLowerCase(Locale.ROOT).endsWith(".so")) {
                        zip.closeEntry();
                        continue;
                    }
                    String name = normalizeLibraryName(base);
                    if (name == null) {
                        zip.closeEntry();
                        continue;
                    }
                    File temporary = new File(folder, "." + name + ".partial");
                    File destination = new File(folder, name);
                    byte[] header = new byte[20];
                    int headerCount = 0;
                    long size = 0L;
                    boolean tooLarge = false;
                    try (FileOutputStream output = new FileOutputStream(temporary, false)) {
                        int count;
                        while ((count = zip.read(buffer)) != -1) {
                            if (count == 0) continue;
                            if (size + count > MAX_IMPORT_BYTES || expanded + size + count > maxArchiveExpandedBytes) {
                                tooLarge = true;
                                break;
                            }
                            if (headerCount < header.length) {
                                int take = Math.min(count, header.length - headerCount);
                                System.arraycopy(buffer, 0, header, headerCount, take);
                                headerCount += take;
                            }
                            output.write(buffer, 0, count);
                            size += count;
                        }
                        output.flush();
                    }
                    if (tooLarge) {
                        temporary.delete();
                        // Do not call closeEntry() for an oversized entry: it drains the remaining
                        // decompressed data and can defeat the archive size limit.
                        throw new IOException("The ZIP expands past the 1 GiB import limit.");
                    }
                    zip.closeEntry();
                    expanded += size;
                    if (size < header.length || !isArm64Elf(header)) {
                        temporary.delete();
                        continue;
                    }
                    if (destination.exists() && !destination.delete()) {
                        temporary.delete();
                        throw new IOException("Could not replace " + name + " from the ZIP.");
                    }
                    if (!temporary.renameTo(destination)) {
                        temporary.delete();
                        throw new IOException("Could not finish inserting " + name + ".");
                    }
                    imported.add(destination);
                }
            }
        } catch (Throwable failure) {
            if (failure instanceof IOException) throw (IOException) failure;
            throw new IOException("Could not read the ZIP archive.", failure);
        }
        if (imported.isEmpty()) throw new IOException("The ZIP did not contain any valid 64-bit ARM .so files.");
        return imported;
    }

    public static File importLibrary(Context context, int appId, Uri uri) throws IOException {
        String name = null;
        Long declaredSize = null;
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(uri,
                    new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE }, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (nameColumn >= 0) name = cursor.getString(nameColumn);
                if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) declaredSize = cursor.getLong(sizeColumn);
            }
        } finally {
            if (cursor != null) cursor.close();
        }

        if (name == null || name.trim().isEmpty()) throw new IOException("The selected file has no usable filename.");
        name = name.substring(name.lastIndexOf('/') + 1);
        name = name.substring(name.lastIndexOf('\\') + 1);
        name = normalizeLibraryName(name);
        if (name == null) throw new IOException("Choose a shared-library file ending in .so.");
        if (declaredSize != null && declaredSize > MAX_IMPORT_BYTES) {
            throw new IOException("A .so file must be smaller than or equal to 1 GiB.");
        }

        File directory = directory(context, appId);
        File temporary = new File(directory, "." + name + ".partial");
        File destination = new File(directory, name);
        byte[] header = new byte[20];
        int headerCount = 0;
        long total = 0L;
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("Could not open the selected file.");
            try (FileOutputStream output = new FileOutputStream(temporary, false)) {
                byte[] buffer = new byte[BUFFER_BYTES];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (count == 0) continue;
                    if (total + count > MAX_IMPORT_BYTES) throw new IOException("A .so file must be smaller than or equal to 1 GiB.");
                    if (headerCount < header.length) {
                        int take = Math.min(count, header.length - headerCount);
                        System.arraycopy(buffer, 0, header, headerCount, take);
                        headerCount += take;
                    }
                    output.write(buffer, 0, count);
                    total += count;
                }
                output.flush();
            }
        } catch (Throwable failure) {
            // A failed copy must not leave a partial library available to the patcher.
            // The original exception is preserved below.
            temporary.delete();
            if (failure instanceof IOException) throw (IOException) failure;
            throw new IOException("Could not copy the .so file.", failure);
        }

        try {
            if (total < header.length || !isArm64Elf(header)) {
                throw new IOException("This is not a 64-bit ARM (Quest) ELF shared library.");
            }
            if (destination.exists() && !destination.delete()) throw new IOException("Could not replace the existing file.");
            if (!temporary.renameTo(destination)) throw new IOException("Could not finish importing the .so file.");
            if (!selectLibrary(context, appId, destination.getName())) {
                destination.delete();
                throw new IOException("The file was copied, but could not be selected for installation.");
            }
            return destination;
        } finally {
            if (temporary.exists()) temporary.delete();
        }
    }

    private static final String[] BUNDLED_MENU_FILENAMES = new String[] {
            "libforevercosmetx.so", "libgorillacraft.so", "libiireborn.so",
            "libmangomodmenu.so", "libsakuraa.so", "libutilla.so", "libjarvis.so"
    };

    /** Select one bundled menu at a time, preventing multiple menu hooks from competing in-game. */
    public static File importBundledMenu(Context context, int appId, String assetPath, String filename) throws IOException {
        boolean allowed = false;
        for (String name : BUNDLED_MENU_FILENAMES) {
            if (name.equals(filename)) { allowed = true; break; }
        }
        if (!allowed) throw new IOException("That bundled library is not in the menu catalog.");

        // Remove the previously selected built-in menu only; unrelated user-imported libraries stay available.
        for (String name : BUNDLED_MENU_FILENAMES) delete(context, appId, name);

        File folder = directory(context, appId);
        File temporary = new File(folder, "." + filename + ".partial");
        File destination = new File(folder, filename);
        byte[] header = new byte[20];
        int headerCount = 0;
        long total = 0L;
        try (InputStream input = context.getAssets().open(assetPath)) {
            try (FileOutputStream output = new FileOutputStream(temporary, false)) {
                byte[] buffer = new byte[BUFFER_BYTES];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (count == 0) continue;
                    if (total + count > MAX_IMPORT_BYTES) throw new IOException("Bundled .so exceeds the 1 GiB limit.");
                    if (headerCount < header.length) {
                        int take = Math.min(count, header.length - headerCount);
                        System.arraycopy(buffer, 0, header, headerCount, take);
                        headerCount += take;
                    }
                    output.write(buffer, 0, count);
                    total += count;
                }
                output.flush();
            }
        } catch (Throwable failure) {
            temporary.delete();
            if (failure instanceof IOException) throw (IOException) failure;
            throw new IOException("Could not copy the bundled menu library.", failure);
        }

        try {
            if (total < header.length || !isArm64Elf(header)) {
                throw new IOException("The bundled file is not a 64-bit ARM Quest library.");
            }
            if (destination.exists() && !destination.delete()) throw new IOException("Could not replace the selected menu.");
            if (!temporary.renameTo(destination)) throw new IOException("Could not finish selecting the bundled menu.");
            if (!selectLibrary(context, appId, destination.getName())) {
                destination.delete();
                throw new IOException("The menu was copied, but could not be selected for installation.");
            }
            return destination;
        } finally {
            if (temporary.exists()) temporary.delete();
        }
    }

    private static String normalizeLibraryName(String original) {
        if (original == null) return null;
        String name = original.trim();
        if (!name.toLowerCase(Locale.ROOT).endsWith(".so")) return null;
        String base = name.substring(0, name.length() - 3);
        if (base.startsWith("lib")) base = base.substring(3);
        base = base.replaceAll("[^A-Za-z0-9_.+-]", "_");
        base = base.replaceAll("_+", "_");
        base = base.replaceAll("^[^A-Za-z0-9]+", "");
        if (base.isEmpty()) return null;
        String normalized = "lib" + base + ".so";
        return validName(normalized) ? normalized : null;
    }

    private static boolean validName(String name) {
        return name != null && name.matches("lib[A-Za-z0-9_.+-]+\\.so");
    }

    private static boolean isArm64Elf(byte[] header) {
        return header.length >= 20
                && (header[0] & 0xff) == 0x7f && header[1] == 'E' && header[2] == 'L' && header[3] == 'F'
                && header[4] == 2 // ELFCLASS64
                && header[5] == 1 // little-endian
                && (header[18] & 0xff) == 0xb7 && header[19] == 0; // EM_AARCH64
    }
}
'''
write("core/install/src/main/java/app/gameport/core/install/ModLibraryStore.java", store)

mod_patch = r'''package app.gameport.core.patch.patches

import app.gameport.core.patch.ApkPatch
import app.gameport.core.patch.PatchAssets
import app.gameport.core.patch.PatchContext
import app.gameport.core.patch.PatchSession
import java.io.File
import java.util.zip.CRC32

/** Inserts user-imported ARM64 mod libraries and records which ones the game hook should load. */
object ModLibraryPatch : ApkPatch {
    override val id = "native_mod_libraries"
    override val recommended = true
    override val locked = true

    private const val INDEX = "assets/questloader/mod-libraries.txt"
    private const val MAX_BYTES = 1024L * 1024L * 1024L
    private val namePattern = Regex("lib[A-Za-z0-9_.+-]+\\.so")

    override fun apply(session: PatchSession, context: PatchContext, assets: PatchAssets) {
        val previous = session.readFile(INDEX)
            ?.toString(Charsets.UTF_8)
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { namePattern.matches(it) }
            ?.toSet()
            .orEmpty()

        val included = mutableListOf<String>()
        val uniqueFiles = context.modLibraryFiles
            .filter { it.isFile && it.length() in 1..MAX_BYTES && namePattern.matches(it.name) }
            .distinctBy { it.name }
            .sortedBy { it.name }

        for (file in uniqueFiles) {
            if (!isArm64Elf(file)) continue
            val path = "lib/arm64-v8a/" + file.name
            // Do not replace a game's own native library by accident. A path from our previous index is ours to refresh.
            if (session.hasFile(path) && file.name !in previous) continue

            val crc = CRC32()
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    crc.update(buffer, 0, read)
                }
            }
            session.replaceFileWithFile(path, file, file.length(), crc.value)
            included += file.name
        }

        previous.filterNot { it in included }.forEach { oldName ->
            session.removeFile("lib/arm64-v8a/" + oldName)
        }
        if (included.isEmpty()) {
            session.removeFile(INDEX)
        } else {
            session.addFile(INDEX, included.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8))
        }
    }

    private fun isArm64Elf(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(20)
            var offset = 0
            while (offset < header.size) {
                val read = input.read(header, offset, header.size - offset)
                if (read < 0) return false
                offset += read
            }
            header[0] == 0x7f.toByte() && header[1] == 'E'.code.toByte()
                    && header[2] == 'L'.code.toByte() && header[3] == 'F'.code.toByte()
                    && header[4] == 2.toByte() && header[5] == 1.toByte()
                    && (header[18].toInt() and 0xff) == 0xb7 && header[19] == 0.toByte()
        }
    }.getOrDefault(false)
}
'''
write("core/patch/src/main/kotlin/app/gameport/core/patch/patches/ModLibraryPatch.kt", mod_patch)

loader = r'''package app.gameport.hook;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/** Loads the selected native menu libraries from the patched game's native library directory. */
public final class ModNativeLibraryLoader {
    private static final String TAG = "QLModLoader";
    private static final String INDEX_ASSET = "questloader/mod-libraries.txt";
    private static final AtomicBoolean SCHEDULED = new AtomicBoolean(false);

    private ModNativeLibraryLoader() { }

    public static void schedule(Context context) {
        if (!SCHEDULED.compareAndSet(false, true)) return;
        final Context appContext = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        // Start as soon as Android creates the hook provider, before Unity starts.
        // The worker waits for libil2cpp.so to appear in this game's process.
        startWorker(appContext);
    }

    private static void startWorker(final Context context) {
        Thread worker = new Thread(new Runnable() {
            @Override public void run() {
                // Importers previously attempted JNI_OnLoad before libil2cpp.so existed in the
                // target process. Give Unity time to initialize its native runtime first.
                final long deadline = SystemClock.elapsedRealtime() + 60000L;
                while (SystemClock.elapsedRealtime() < deadline && !isUnityMapped()) {
                    SystemClock.sleep(100L);
                }
                if (!isUnityMapped()) {
                    log(context, "FAILED: libil2cpp.so was not mapped within 60 seconds; no native menus loaded.");
                    return;
                }
                SystemClock.sleep(500L);
                log(context, "Unity IL2CPP detected; attempting selected native library.");
                loadSelected(context);
            }
        }, "QLModLoader");
        worker.setDaemon(true);
        worker.start();
    }

    private static boolean isUnityMapped() {
        try (BufferedReader maps = new BufferedReader(new java.io.FileReader("/proc/self/maps"))) {
            String line;
            while ((line = maps.readLine()) != null) {
                if (line.contains("libil2cpp.so")) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static void loadSelected(Context context) {
        try (InputStream stream = context.getAssets().open(INDEX_ASSET);
             BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String filename;
            while ((filename = reader.readLine()) != null) {
                filename = filename.trim();
                if (filename.isEmpty()) continue;
                if (!filename.matches("lib[A-Za-z0-9_.+-]+\\.so")) {
                    log(context, "SKIP invalid library name: " + filename);
                    continue;
                }
                String libraryName = filename.substring(3, filename.length() - 3);
                try {
                    File extracted = new File(context.getApplicationInfo().nativeLibraryDir, filename);
                    if (extracted.isFile()) {
                        System.load(extracted.getAbsolutePath());
                    } else {
                        System.loadLibrary(libraryName);
                    }
                    Log.i(TAG, "Loaded native mod library " + filename);
                    log(context, "LOADED " + filename);
                } catch (Throwable failure) {
                    Log.e(TAG, "Could not load native mod library " + filename, failure);
                    log(context, "FAILED " + filename + ": " + failure.getClass().getName() + ": " + String.valueOf(failure.getMessage()));
                }
            }
        } catch (java.io.FileNotFoundException noMods) {
            // No imported mods is a normal case.
        } catch (Throwable failure) {
            Log.e(TAG, "Could not read the mod library list", failure);
            log(context, "FAILED to read library index: " + failure);
        }
    }

    private static synchronized void log(Context context, String line) {
        try {
            File folder = new File(context.getFilesDir(), "questloader");
            if (!folder.isDirectory() && !folder.mkdirs()) return;
            FileOutputStream output = new FileOutputStream(new File(folder, "mod-loader.log"), true);
            try {
                output.write((System.currentTimeMillis() + " " + line + "\n").getBytes(StandardCharsets.UTF_8));
                output.flush();
            } finally {
                output.close();
            }
        } catch (Throwable ignored) { }
    }
}
'''
write("hook/src/android/java/app/gameport/hook/ModNativeLibraryLoader.java", loader)

# Add a native-mod manager to the game page. Imports are stored per game and are added at the next repatch.
manager = r'''package app.gameport.feature.game

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.gameport.core.install.ModLibraryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun NativeModManagerDialog(appId: Int, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember(appId) { mutableStateOf(ModLibraryStore.list(context, appId)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                busy = true
                val result = withContext(Dispatchers.IO) {
                    runCatching { ModLibraryStore.insertSelection(context, appId, uri) }
                }
                files = withContext(Dispatchers.IO) { ModLibraryStore.list(context, appId) }
                status = result.fold(
                    { inserted ->
                        val names = inserted.joinToString(", ") { it.name }
                        "Inserted " + inserted.size + " library/libraries: " + names + ". Tap Done, then select one in the Install list."
                    },
                    { error -> "Insert failed: " + (error.message ?: "unknown error") },
                )
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Insert .so files") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Insert a 64-bit ARM .so file, or select the ZIP pack containing multiple .so files. Maximum: 1 GiB expanded per insert.")
                Text("After inserting a file, tap Done, return to Install, and choose that filename from the menu list. It will be included in the next patched install.")
                Button(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    if (busy) CircularProgressIndicator() else Text("Insert .so")
                }
                status?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                if (files.isEmpty()) {
                    Text("No imported libraries for this game yet.")
                } else {
                    files.forEach { file ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                when (file.name) {
                                    "libforevercosmetx.so" -> "ForeverCosmetx (" + file.name + ")"
                                    "libgorillacraft.so" -> "GorillaCraft (" + file.name + ")"
                                    "libiireborn.so" -> "II Reborn (" + file.name + ")"
                                    "libmangomodmenu.so" -> "Mangos Menu (" + file.name + ")"
                                    "libsakuraa.so" -> "Sakuraas (" + file.name + ")"
                                    "libutilla.so" -> "Utilla (" + file.name + ")"
                                    "libjarvis.so" -> "Jarvis (" + file.name + ")"
                                    "libdumbass.so" -> "Mercury Menu (" + file.name + ")"
                                    "libFlowClient.so" -> "Flow Client (" + file.name + ")"
                                    "libVyxClient.so" -> "Vyx Client (" + file.name + ")"
                                    else -> file.name
                                },
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) { ModLibraryStore.delete(context, appId, file.name) }
                                    files = withContext(Dispatchers.IO) { ModLibraryStore.list(context, appId) }
                                    status = "Removed " + file.name + ". Choose Patch Again to remove it from the patched game."
                                }
                            }, enabled = !busy) { Text("Remove") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}
'''
write("feature/game/src/main/kotlin/app/gameport/feature/game/NativeModManager.kt", manager)

# Wire the manager into the game detail screen.
rel = "feature/game/src/main/kotlin/app/gameport/feature/game/GameScreen.kt"
replace_once(
    rel,
    "package app.gameport.feature.game\n",
    "package app.gameport.feature.game\n\nimport app.gameport.core.install.ModLibraryStore\nimport kotlinx.coroutines.launch\n",
    "bundled menu imports",
)
replace_once(
    rel,
    "import androidx.compose.runtime.remember\n",
    "import androidx.compose.runtime.remember\nimport androidx.compose.runtime.rememberCoroutineScope\n",
    "mod menu coroutine scope import",
)
replace_once(
    rel,
    "    var explainingStorage by remember { mutableStateOf(false) }\n",
    "    var explainingStorage by remember { mutableStateOf(false) }\n    var showingNativeMods by remember { mutableStateOf(false) }\n    var showingModSelection by remember { mutableStateOf(false) }\n    var pendingModInstall by remember { mutableStateOf<Pair<Game, Set<Int>?>?>(null) }\n    var modSelectionStatus by remember { mutableStateOf<String?>(null) }\n    var modMenuInstallBusy by remember { mutableStateOf(false) }\n    val modMenuScope = rememberCoroutineScope()\n",
    "native mods dialog state",
)
replace_once(
    rel,
    "    val shownGame = (uiState as? GameUiState.Content)?.game\n",
    """    val shownGame = (uiState as? GameUiState.Content)?.game
    if (showingNativeMods && shownGame != null) {
        NativeModManagerDialog(appId = shownGame.appId, onDismiss = { showingNativeMods = false; if (pendingModInstall != null) showingModSelection = true })
    }
    if (showingModSelection && pendingModInstall != null) {
        val availableBundledChoices = listOf(
            Triple("ForeverCosmetx", "modmenu/arm64-v8a/libforevercosmetx.so", "libforevercosmetx.so"),
            Triple("GorillaCraft", "modmenu/arm64-v8a/libgorillacraft.so", "libgorillacraft.so"),
            Triple("II Reborn", "modmenu/arm64-v8a/libiireborn.so", "libiireborn.so"),
            Triple("Mangos Menu", "modmenu/arm64-v8a/libmangomodmenu.so", "libmangomodmenu.so"),
            Triple("Sakuraas", "modmenu/arm64-v8a/libsakuraa.so", "libsakuraa.so"),
            Triple("Utilla", "modmenu/arm64-v8a/libutilla.so", "libutilla.so"),
            Triple("Jarvis", "modmenu/arm64-v8a/libjarvis.so", "libjarvis.so"),
        )
        val choices = availableBundledChoices.filter { (_, assetPath, _) ->
            runCatching { context.assets.open(assetPath).use { } }.isSuccess
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {
                if (!modMenuInstallBusy) {
                    showingModSelection = false
                    pendingModInstall = null
                    modSelectionStatus = null
                }
            },
            title = { Text("Select mod menu / mods") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Choose one menu below, or tap Insert .so to add a .so file or a ZIP pack. After inserting, tap Done to return here and select the menu you want.")
                    if (modMenuInstallBusy) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator()
                            Text("Preparing selected library…")
                        }
                    }
                    modSelectionStatus?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    choices.forEach { (label, assetPath, filename) ->
                        TextButton(
                            onClick = {
                                val request = pendingModInstall
                                if (request != null && !modMenuInstallBusy) {
                                    modMenuInstallBusy = true
                                    modSelectionStatus = null
                                    modMenuScope.launch {
                                        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            runCatching {
                                                ModLibraryStore.importBundledMenu(context, request.first.appId, assetPath, filename)
                                            }
                                        }
                                        modMenuInstallBusy = false
                                        val failure = result.exceptionOrNull()
                                        if (failure == null) {
                                            showingModSelection = false
                                            pendingModInstall = null
                                            viewModel.onInstall(request.first, request.second)
                                        } else {
                                            modSelectionStatus = "Could not prepare " + label + ": " + (failure.message ?: "unknown error") + "."
                                        }
                                    }
                                }
                            },
                            enabled = !modMenuInstallBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(label) }
                    }
                    val importedLibraries = ModLibraryStore.list(context, pendingModInstall!!.first.appId)
                    if (importedLibraries.isNotEmpty()) {
                        androidx.compose.material3.HorizontalDivider()
                        Text("Inserted libraries — tap one to use it")
                        importedLibraries.forEach { file ->
                            val label = when (file.name) {
                                "libforevercosmetx.so" -> "ForeverCosmetx"
                                "libgorillacraft.so" -> "GorillaCraft"
                                "libiireborn.so" -> "II Reborn"
                                "libmangomodmenu.so" -> "Mangos Menu"
                                "libsakuraa.so" -> "Sakuraas"
                                "libutilla.so" -> "Utilla"
                                "libjarvis.so" -> "Jarvis"
                                "libdumbass.so" -> "Mercury Menu"
                                "libFlowClient.so" -> "Flow Client"
                                "libVyxClient.so" -> "Vyx Client"
                                else -> file.name.removePrefix("lib").removeSuffix(".so")
                                    .replace(Regex("([a-z])([A-Z])"), "$1 $2")
                            }
                            TextButton(
                                onClick = {
                                    val request = pendingModInstall
                                    if (request != null && !modMenuInstallBusy) {
                                        modMenuInstallBusy = true
                                        modSelectionStatus = null
                                        modMenuScope.launch {
                                            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                runCatching {
                                                    check(ModLibraryStore.selectLibrary(context, request.first.appId, file.name)) {
                                                        "Could not select " + file.name
                                                    }
                                                }
                                            }
                                            modMenuInstallBusy = false
                                            val failure = result.exceptionOrNull()
                                            if (failure == null) {
                                                showingModSelection = false
                                                pendingModInstall = null
                                                viewModel.onInstall(request.first, request.second)
                                            } else {
                                                modSelectionStatus = "Could not use " + label + ": " + (failure.message ?: "unknown error") + "."
                                            }
                                        }
                                    }
                                },
                                enabled = !modMenuInstallBusy,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(label) }
                        }
                    }
                    androidx.compose.material3.HorizontalDivider()
                    TextButton(
                        onClick = {
                            if (!modMenuInstallBusy) {
                                showingModSelection = false
                                showingNativeMods = true
                            }
                        },
                        enabled = !modMenuInstallBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Insert .so") }
                }
            },
            confirmButton = { TextButton(onClick = { if (!modMenuInstallBusy) { showingModSelection = false; pendingModInstall = null; modSelectionStatus = null } }, enabled = !modMenuInstallBusy) { Text("Cancel") } },
        )
    }
""",
    "native mods dialog",
)
replace_once(
    rel,
    "        onBack = onBack,\n        onInstall = viewModel::onInstall,\n",
    "        onBack = onBack,\n        onOpenNativeMods = { showingNativeMods = true },\n        onInstall = { game, dlcs -> pendingModInstall = game to dlcs; showingModSelection = true; modSelectionStatus = null; modMenuInstallBusy = false },\n",
    "open native mods callback",
)
replace_once(
    rel,
    "    onBack: () -> Unit,\n    onInstall: (Game, Set<Int>?) -> Unit,\n",
    "    onBack: () -> Unit,\n    onOpenNativeMods: () -> Unit = {},\n    onInstall: (Game, Set<Int>?) -> Unit,\n",
    "native mods callback parameter",
)
replace_once(
    rel,
    "            Row(\n                // (The status bar is already left free by the page's scaffold: it is not counted twice.)\n",
    "            if (uiState is GameUiState.Content) {\n                Row(Modifier.align(Alignment.TopEnd).padding(end = 24.dp, top = 16.dp)) {\n                    GlassButton(onClick = onOpenNativeMods) { Text(\"NATIVE MODS\") }\n                }\n            }\n            Row(\n                // (The status bar is already left free by the page's scaffold: it is not counted twice.)\n",
    "native mods page button",
)

# Ensure this is a development build visibly based on the updated source. The workflow builds debug, not a release-signed app.
print("Applied native-mod import and load fixes to " + str(root))
