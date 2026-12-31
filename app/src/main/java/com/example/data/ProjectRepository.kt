package com.example.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import com.example.imaging.ImageDecodePipeline
import com.example.imaging.ImportDecodeException
import com.example.model.AppJson
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Look
import com.example.model.Preset
import com.example.model.PresetsFile
import com.example.model.ProjectMeta
import com.example.model.SharedPresetFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID

data class ProjectSummary(
    val id: String,
    val updatedAt: Long,
    val createdAt: Long,
    val thumbFile: File,
    val meta: ProjectMeta?,
    val isCorrupt: Boolean
)

data class LoadedProject(
    val id: String,
    val folder: File,
    val sourceFile: File,
    val maskFile: File,
    val thumbFile: File,
    val params: EditParams,
    val meta: ProjectMeta
)

class ProjectRepository(private val context: Context) {

    companion object {
        // Shared across all ProjectRepository instances so AtomicFile.openRead()
        // cannot delete another instance's in-flight .new temp file during a write.
        private val writeLock = Any()
    }

    private val projectsDir: File
        get() = File(context.filesDir, "projects").apply { mkdirs() }

    private val presetsFile: File
        get() = File(context.filesDir, "presets.json")

    fun projectFolder(id: String): File = File(projectsDir, id)

    suspend fun listProjects(): List<ProjectSummary> = withContext(Dispatchers.IO) {
        val dirs = projectsDir.listFiles()?.filter { it.isDirectory } ?: return@withContext emptyList()
        dirs.map { dir ->
            val id = dir.name
            val source = File(dir, "source")
            val metaFile = File(dir, "meta.json")
            val paramsFile = File(dir, "params.json")
            val thumbFile = File(dir, "thumb.jpg")
            val meta = runCatching {
                readAtomicTextOrNull(metaFile)?.let {
                    AppJson.decodeFromString(ProjectMeta.serializer(), it)
                }
            }.getOrNull()
            val paramsOk = runCatching {
                readAtomicTextOrNull(paramsFile)?.let {
                    AppJson.decodeFromString(EditParams.serializer(), it).schemaVersion >= 1
                } ?: false
            }.getOrDefault(false)
            val isCorrupt = !source.exists() || source.length() == 0L || meta == null || !paramsOk
            ProjectSummary(
                id = id,
                updatedAt = meta?.updatedAt ?: dir.lastModified(),
                createdAt = meta?.createdAt ?: dir.lastModified(),
                thumbFile = thumbFile,
                meta = meta,
                isCorrupt = isCorrupt
            )
        }.sortedByDescending { it.updatedAt }
    }

    suspend fun createProjectFromUri(uri: Uri, initialLook: Look, appliedPresetId: String?): LoadedProject =
        withContext(Dispatchers.IO) {
            val id = UUID.randomUUID().toString()
            val dir = projectFolder(id).apply { mkdirs() }
            val sourceFile = File(dir, "source")
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(sourceFile).use { output ->
                        input.copyTo(output)
                    }
                } ?: throw ImportDecodeException.CorruptOrUnsupported()

                val size = ImageDecodePipeline.validateAndNormalizeImportedSource(sourceFile)
                val now = System.currentTimeMillis()
                val params = EditParams(look = initialLook)
                val meta = ProjectMeta(
                    id = id,
                    createdAt = now,
                    updatedAt = now,
                    sourceWidth = size.width,
                    sourceHeight = size.height,
                    appliedPresetId = appliedPresetId
                )
                writeAtomicText(File(dir, "params.json"), AppJson.encodeToString(EditParams.serializer(), params))
                writeAtomicText(File(dir, "meta.json"), AppJson.encodeToString(ProjectMeta.serializer(), meta))

                // Save an immediate quick thumbnail from preview decode so Home grid always has a valid thumb
                val quickBmp = ImageDecodePipeline.decodeBounded(sourceFile, 540)
                try {
                    saveThumbBitmap(id, quickBmp)
                } finally {
                    quickBmp.recycle()
                }

                LoadedProject(
                    id = id,
                    folder = dir,
                    sourceFile = sourceFile,
                    maskFile = File(dir, "mask.png"),
                    thumbFile = File(dir, "thumb.jpg"),
                    params = params,
                    meta = meta
                )
            } catch (t: Throwable) {
                dir.deleteRecursively()
                when (t) {
                    is ImportDecodeException -> throw t
                    is IOException -> throw ImportDecodeException.StorageFull(t)
                    else -> throw ImportDecodeException.CorruptOrUnsupported(t)
                }
            }
        }

    suspend fun createProjectFromBitmap(bitmap: Bitmap, initialLook: Look, appliedPresetId: String?): LoadedProject =
        withContext(Dispatchers.IO) {
            val id = UUID.randomUUID().toString()
            val dir = projectFolder(id).apply { mkdirs() }
            val sourceFile = File(dir, "source")
            try {
                FileOutputStream(sourceFile).use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        throw IOException("Failed to write synthetic image")
                    }
                }
                val now = System.currentTimeMillis()
                val params = EditParams(look = initialLook)
                val meta = ProjectMeta(
                    id = id,
                    createdAt = now,
                    updatedAt = now,
                    sourceWidth = bitmap.width,
                    sourceHeight = bitmap.height,
                    appliedPresetId = appliedPresetId
                )
                writeAtomicText(File(dir, "params.json"), AppJson.encodeToString(EditParams.serializer(), params))
                writeAtomicText(File(dir, "meta.json"), AppJson.encodeToString(ProjectMeta.serializer(), meta))
                saveThumbBitmap(id, bitmap)
                LoadedProject(
                    id = id,
                    folder = dir,
                    sourceFile = sourceFile,
                    maskFile = File(dir, "mask.png"),
                    thumbFile = File(dir, "thumb.jpg"),
                    params = params,
                    meta = meta
                )
            } catch (t: Throwable) {
                dir.deleteRecursively()
                throw t
            }
        }

    suspend fun loadProject(id: String): LoadedProject? = withContext(Dispatchers.IO) {
        val dir = projectFolder(id)
        val sourceFile = File(dir, "source")
        val paramsFile = File(dir, "params.json")
        val metaFile = File(dir, "meta.json")
        if (!dir.exists() || !sourceFile.exists() || sourceFile.length() == 0L) return@withContext null

        val params = runCatching {
            readAtomicTextOrNull(paramsFile)?.let {
                AppJson.decodeFromString(EditParams.serializer(), it)
            }
        }.getOrNull() ?: return@withContext null

        val meta = runCatching {
            readAtomicTextOrNull(metaFile)?.let {
                AppJson.decodeFromString(ProjectMeta.serializer(), it)
            }
        }.getOrNull() ?: return@withContext null

        LoadedProject(
            id = id,
            folder = dir,
            sourceFile = sourceFile,
            maskFile = File(dir, "mask.png"),
            thumbFile = File(dir, "thumb.jpg"),
            params = params,
            meta = meta
        )
    }

    suspend fun saveParams(id: String, params: EditParams) = withContext(Dispatchers.IO) {
        val dir = projectFolder(id)
        if (!dir.exists()) return@withContext
        writeAtomicText(File(dir, "params.json"), AppJson.encodeToString(EditParams.serializer(), params))
    }

    suspend fun saveMeta(id: String, meta: ProjectMeta) = withContext(Dispatchers.IO) {
        val dir = projectFolder(id)
        if (!dir.exists()) return@withContext
        writeAtomicText(File(dir, "meta.json"), AppJson.encodeToString(ProjectMeta.serializer(), meta))
    }

    suspend fun saveMaskBitmap(id: String, mask: Bitmap) = withContext(Dispatchers.IO) {
        val dir = projectFolder(id)
        if (!dir.exists()) return@withContext
        val maskFile = File(dir, "mask.png")
        writeAtomic(maskFile) { out ->
            if (!mask.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw IOException("Failed to encode mask.png")
            }
        }
    }

    suspend fun saveThumbBitmap(id: String, rendered: Bitmap) = withContext(Dispatchers.IO) {
        val scaled = ImageDecodePipeline.ensureMaxLongSide(rendered, 540)
        try {
            val dir = projectFolder(id)
            if (!dir.exists()) return@withContext
            val thumbFile = File(dir, "thumb.jpg")
            writeAtomic(thumbFile) { out ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)) {
                    throw IOException("Failed to encode thumb.jpg")
                }
            }
        } finally {
            if (scaled !== rendered) scaled.recycle()
        }
    }

    suspend fun duplicateProject(id: String): String? = withContext(Dispatchers.IO) {
        val srcDir = projectFolder(id)
        val srcSource = File(srcDir, "source")
        if (!srcDir.exists() || !srcSource.exists() || srcSource.length() == 0L) return@withContext null
        val newId = UUID.randomUUID().toString()
        val dstDir = projectFolder(newId).apply { mkdirs() }
        try {
            srcDir.listFiles()?.forEach { file ->
                if (file.isFile &&
                    !file.name.endsWith(".tmp") &&
                    !file.name.endsWith(".new") &&
                    !file.name.endsWith(".bak")
                ) {
                    file.copyTo(File(dstDir, file.name), overwrite = true)
                }
            }
            val now = System.currentTimeMillis()
            val metaFile = File(dstDir, "meta.json")
            val oldMetaText = readAtomicTextOrNull(metaFile)
            if (oldMetaText != null) {
                val oldMeta = AppJson.decodeFromString(ProjectMeta.serializer(), oldMetaText)
                val newMeta = oldMeta.copy(id = newId, createdAt = now, updatedAt = now)
                writeAtomicText(metaFile, AppJson.encodeToString(ProjectMeta.serializer(), newMeta))
            }
            newId
        } catch (t: Throwable) {
            dstDir.deleteRecursively()
            if (t is kotlinx.coroutines.CancellationException) throw t
            null
        }
    }

    suspend fun deleteProject(id: String) = withContext(Dispatchers.IO) {
        synchronized(writeLock) {
            projectFolder(id).deleteRecursively()
        }
    }

    suspend fun deleteAllProjects() = withContext(Dispatchers.IO) {
        synchronized(writeLock) {
            projectsDir.listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    suspend fun totalStorageBytes(): Long = withContext(Dispatchers.IO) {
        projectsDir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
    }

    suspend fun loadUserPresets(): List<Preset> = withContext(Dispatchers.IO) {
        synchronized(writeLock) {
            loadUserPresetsLocked()
        }
    }

    suspend fun getAllPresets(): List<Preset> = BuiltInPresets.ALL + loadUserPresets()

    suspend fun saveUserPreset(name: String, look: Look): Preset = withContext(Dispatchers.IO) {
        synchronized(writeLock) {
            val current = loadUserPresetsLocked().toMutableList()
            val preset = Preset(
                id = "user_${UUID.randomUUID()}",
                name = name.trim(),
                isBuiltIn = false,
                look = look
            )
            current.add(preset)
            writeAtomicTextLocked(
                presetsFile,
                AppJson.encodeToString(PresetsFile.serializer(), PresetsFile(presets = current))
            )
            preset
        }
    }

    suspend fun renameUserPreset(id: String, newName: String) = withContext(Dispatchers.IO) {
        synchronized(writeLock) {
            val updated = loadUserPresetsLocked().map {
                if (it.id == id) it.copy(name = newName.trim()) else it
            }
            writeAtomicTextLocked(
                presetsFile,
                AppJson.encodeToString(PresetsFile.serializer(), PresetsFile(presets = updated))
            )
        }
    }

    suspend fun deleteUserPreset(id: String) = withContext(Dispatchers.IO) {
        synchronized(writeLock) {
            val updated = loadUserPresetsLocked().filterNot { it.id == id }
            writeAtomicTextLocked(
                presetsFile,
                AppJson.encodeToString(PresetsFile.serializer(), PresetsFile(presets = updated))
            )
        }
    }

    private fun loadUserPresetsLocked(): List<Preset> {
        val bakFile = File("${presetsFile.path}.bak")
        if (!presetsFile.exists() && !bakFile.exists()) return emptyList()
        val bytes = try {
            AtomicFile(presetsFile).readFully()
        } catch (_: IOException) {
            if (presetsFile.exists()) {
                runCatching { presetsFile.readBytes() }.getOrNull()?.let { backupCorruptPresetsLocked(it) }
            }
            return emptyList()
        }
        return runCatching {
            val text = String(bytes, StandardCharsets.UTF_8)
            AppJson.decodeFromString(PresetsFile.serializer(), text).presets
        }.getOrElse {
            backupCorruptPresetsLocked(bytes)
            emptyList()
        }
    }

    private fun backupCorruptPresetsLocked(rawBytes: ByteArray) {
        val parent = presetsFile.parentFile ?: return
        if (!parent.exists()) return
        val primaryBackup = File(parent, "presets.json.corrupt")
        if (!primaryBackup.exists()) {
            runCatching { writeAtomicBytesLocked(primaryBackup, rawBytes) }
            return
        }
        val existingBytes = runCatching { AtomicFile(primaryBackup).readFully() }.getOrNull()
        if (existingBytes == null || !existingBytes.contentEquals(rawBytes)) {
            val versioned = File(parent, "presets.json.corrupt.${System.currentTimeMillis()}")
            runCatching { writeAtomicBytesLocked(versioned, rawBytes) }
        }
    }

    suspend fun exportSharedPresetFile(name: String, look: Look): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "shared_presets").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        dir.listFiles()?.forEach { existing ->
            if (existing.isFile && existing.lastModified() < cutoff) {
                existing.delete()
            }
        }
        val trimmedName = name.trim().ifEmpty { "Shared Preset" }
        val safeFileStem = trimmedName
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .ifEmpty { "preset" }
            .take(40)
        val target = File(dir, "$safeFileStem.${SharedPresetFile.FILE_EXTENSION}")
        val payload = SharedPresetFile(name = trimmedName, look = look)
        writeAtomicText(target, AppJson.encodeToString(SharedPresetFile.serializer(), payload))
        target
    }

    suspend fun importPresetFromUri(uri: Uri): Preset = withContext(Dispatchers.IO) {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val maxBytes = 512 * 1024
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(chunk)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException("Preset file too large")
                }
                buffer.write(chunk, 0, read)
            }
            buffer.toByteArray()
        } ?: throw IllegalArgumentException("Could not open preset file")

        val text = String(rawBytes, StandardCharsets.UTF_8)
        val displayName = resolvePresetFallbackName(uri)
        val parsed = parseSharedPreset(text, displayName)
        val existingNames = getAllPresets().map { it.name }
        val uniqueName = uniquePresetName(parsed.name, existingNames)
        saveUserPreset(uniqueName, parsed.look)
    }

    suspend fun isLikelyPresetUri(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()?.lowercase()
        if (mime != null) {
            if (mime.startsWith("image/")) return@withContext false
            if (mime == "application/vnd.vignettewall.preset" || mime == "application/json" || mime == "text/json") {
                return@withContext true
            }
        }
        val nameOrPath = (resolveUriDisplayName(uri) ?: uri.lastPathSegment ?: uri.toString()).lowercase()
        if (nameOrPath.endsWith(".${SharedPresetFile.FILE_EXTENSION}") || nameOrPath.endsWith(".json")) {
            return@withContext true
        }
        val head = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(512)
                val n = input.read(buf)
                if (n <= 0) "" else String(buf, 0, n, StandardCharsets.UTF_8).trimStart()
            }
        }.getOrNull().orEmpty()
        head.startsWith("{") && (
            head.contains(SharedPresetFile.SHARE_FORMAT_ID) ||
                head.contains("\"look\"") ||
                head.contains("\"vignette\"")
            )
    }

    fun parseSharedPreset(rawText: String, fallbackName: String = "Shared Preset"): SharedPresetFile {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("Empty preset file")
        val root = AppJson.parseToJsonElement(trimmed) as? JsonObject
            ?: throw IllegalArgumentException("Expected JSON object")
        val cleanFallback = fallbackName.trim().ifEmpty { "Shared Preset" }

        val lookEl = root["look"]
        if (lookEl != null) {
            val look = AppJson.decodeFromJsonElement(Look.serializer(), lookEl)
            val parsedName = (root["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            return SharedPresetFile(
                name = parsedName.ifEmpty { cleanFallback },
                look = look
            )
        }

        if (root.containsKey("presets")) {
            val file = AppJson.decodeFromJsonElement(PresetsFile.serializer(), root)
            val first = file.presets.firstOrNull()
                ?: throw IllegalArgumentException("No presets found in file")
            return SharedPresetFile(
                name = first.name.trim().ifEmpty { cleanFallback },
                look = first.look
            )
        }

        val hasLookSection = root.containsKey("vignette") ||
            root.containsKey("blur") ||
            root.containsKey("adjust") ||
            root.containsKey("subject")
        if (!hasLookSection) {
            throw IllegalArgumentException("Unrecognized preset JSON")
        }
        val look = AppJson.decodeFromJsonElement(Look.serializer(), root)
        val parsedName = (root["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        return SharedPresetFile(
            name = parsedName.ifEmpty { cleanFallback },
            look = look
        )
    }

    fun uniquePresetName(desiredName: String, existingNames: List<String>): String {
        val base = desiredName.trim().ifEmpty { "Shared Preset" }.take(60)
        if (existingNames.none { it.equals(base, ignoreCase = true) }) {
            return base
        }
        for (i in 2..999) {
            val candidate = "$base ($i)"
            if (existingNames.none { it.equals(candidate, ignoreCase = true) }) {
                return candidate
            }
        }
        return "$base (${UUID.randomUUID().toString().take(4)})"
    }

    private fun resolveUriDisplayName(uri: Uri): String? {
        if (uri.scheme == "content") {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && c.moveToFirst()) {
                        return c.getString(idx)
                    }
                }
            }
        }
        return uri.lastPathSegment
    }

    private fun resolvePresetFallbackName(uri: Uri): String {
        val raw = resolveUriDisplayName(uri)?.trim().orEmpty()
        val stripped = raw
            .removeSuffix(".${SharedPresetFile.FILE_EXTENSION}")
            .removeSuffix(".vwpreset")
            .removeSuffix(".VWPRESET")
            .removeSuffix(".json")
            .removeSuffix(".JSON")
            .replace('_', ' ')
            .trim()
        return stripped.ifEmpty { "Shared Preset" }
    }

    private fun readAtomicTextOrNull(target: File): String? {
        val bakFile = File("${target.path}.bak")
        if (!target.exists() && !bakFile.exists()) return null
        return synchronized(writeLock) {
            if (!target.exists() && !bakFile.exists()) return@synchronized null
            String(AtomicFile(target).readFully(), StandardCharsets.UTF_8)
        }
    }

    internal fun writeAtomic(target: File, write: (FileOutputStream) -> Unit) {
        synchronized(writeLock) {
            writeAtomicLocked(target, write)
        }
    }

    private fun writeAtomicLocked(target: File, write: (FileOutputStream) -> Unit) {
        val parent = target.parentFile ?: return
        if (!parent.exists()) return
        val atomicFile = AtomicFile(target)
        var out: FileOutputStream? = null
        try {
            out = atomicFile.startWrite()
            write(out)
            if (!parent.exists()) {
                atomicFile.failWrite(out)
                return
            }
            atomicFile.finishWrite(out)
        } catch (t: Throwable) {
            atomicFile.failWrite(out)
            throw t
        }
    }

    private fun writeAtomicBytesLocked(target: File, bytes: ByteArray) {
        writeAtomicLocked(target) { out -> out.write(bytes) }
    }

    private fun writeAtomicTextLocked(target: File, text: String) {
        writeAtomicBytesLocked(target, text.toByteArray(StandardCharsets.UTF_8))
    }

    private fun writeAtomicText(target: File, text: String) {
        synchronized(writeLock) {
            writeAtomicTextLocked(target, text)
        }
    }
}
