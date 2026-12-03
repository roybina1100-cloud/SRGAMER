package com.example.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.security.VaultCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream

data class RequirementStatus(
    val packageName: String,
    val nativeRuntimeModule: String,
    val installed: Boolean
)

data class VaultModuleInfo(
    val fileName: String,
    val sizeBytes: Long,
    val isBundled: Boolean,
    val isModified: Boolean
)

data class ZipImportResult(
    val extractedFiles: List<String>,
    val skippedFiles: List<String>
)

data class WorkspaceReport(
    val workspaceDir: String,
    val installedFiles: List<String>,
    val requirements: List<RequirementStatus>,
    val missingFiles: List<String>
)

class WorkspaceProvisioner(private val context: Context) {

    val workspaceDir: File
        get() = File(context.filesDir, ".sys_vault")

    val expectedAssetFiles: List<String> = listOf(
        "main.py",
        "br_engine.py",
        "guest_generator.py",
        "auto_deps.py",
        "homor_rudp.py",
        "message_ids.py",
        "data_pb2.py",
        "infoClan_pb2.py",
        "reqClan_pb2.py",
        "StartMatch_pb2.py",
        "thunderFF_pb2.py",
        "requirements.txt",
        "accounts.json",
        "devices.json",
        "token_cache.json",
        "glory.json",
        "clan_history.json",
        "clan_state.json"
    )

    private val nativeRequirementMap: Map<String, String> = mapOf(
        "urllib3" to "OkHttp 4.10 TLS/Pool",
        "requests" to "OkHttp Client Engine",
        "httpx" to "OkHttp HTTP/2 Async",
        "aiohttp" to "Kotlin Coroutines + OkHttp",
        "pycryptodome" to "JCA AES-128-CBC + HMAC-SHA256",
        "protobuf" to "ProtoWireCodec Native",
        "protobuf-decoder" to "ProtoWireCodec Wire Inspector",
        "google-play-scraper" to "Version Resolver (ver.php)",
        "colorama" to "ANSI Console Renderer"
    )

    suspend fun provisionWorkspace(): WorkspaceReport = withContext(Dispatchers.IO) {
        val legacyDir = File(context.filesDir, "sr_termhost")
        if (legacyDir.exists()) {
            legacyDir.deleteRecursively()
        }

        val dir = workspaceDir
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val nomedia = File(dir, ".nomedia")
        if (!nomedia.exists()) {
            runCatching { nomedia.createNewFile() }
        }

        val customOverrides = loadModifiedFlags()
        val registeredNames = loadManifestNames().toMutableSet()
        val installed = mutableListOf<String>()
        val missing = mutableListOf<String>()

        for (fileName in expectedAssetFiles) {
            val slot = VaultCipher.vaultSlotName(fileName)
            val assetPath = "vdata/$slot"
            val targetFile = File(dir, slot)
            val isAdminModified = customOverrides.contains(fileName)
            val copied = runCatching {
                val shouldCopy = !targetFile.exists() || targetFile.length() == 0L ||
                    (!isAdminModified && (fileName.endsWith(".py") || fileName == "requirements.txt"))
                if (shouldCopy) {
                    context.assets.open(assetPath).use { input ->
                        val encryptedBlob = input.readBytes()
                        val plain = VaultCipher.decryptBytes(encryptedBlob)
                        targetFile.writeBytes(VaultCipher.encryptBytes(plain))
                    }
                }
                true
            }.getOrDefault(false)

            if (copied && targetFile.exists()) {
                installed += fileName
                registeredNames += fileName
            } else {
                missing += fileName
            }
        }

        // Include any extra files extracted from Admin ZIP uploads or single-file uploads
        for (extra in registeredNames.sorted()) {
            if (!installed.contains(extra)) {
                val slotFile = File(dir, VaultCipher.vaultSlotName(extra))
                if (slotFile.exists()) {
                    installed += extra
                }
            }
        }
        saveManifestNames(installed.toSet())

        val reqText = readWorkspaceFile("requirements.txt")
        val reqLines = if (!reqText.isNullOrBlank()) {
            reqText.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        } else {
            nativeRequirementMap.keys.toList()
        }

        val reqStatuses = reqLines.map { pkg ->
            RequirementStatus(
                packageName = pkg,
                nativeRuntimeModule = nativeRequirementMap[pkg] ?: "Built-in Runtime Module",
                installed = true
            )
        }

        WorkspaceReport(
            workspaceDir = dir.absolutePath,
            installedFiles = installed,
            requirements = reqStatuses,
            missingFiles = missing
        )
    }

    suspend fun listVaultModules(): List<VaultModuleInfo> = withContext(Dispatchers.IO) {
        val names = (expectedAssetFiles + loadManifestNames()).distinct()
        val modified = loadModifiedFlags()
        val bundledSet = expectedAssetFiles.toSet()
        names.mapNotNull { name ->
            val file = File(workspaceDir, VaultCipher.vaultSlotName(name))
            if (!file.exists()) return@mapNotNull null
            VaultModuleInfo(
                fileName = name,
                sizeBytes = file.length(),
                isBundled = bundledSet.contains(name),
                isModified = modified.contains(name)
            )
        }
    }

    fun readWorkspaceFile(fileName: String): String? {
        val safeName = File(fileName).name
        val slot = VaultCipher.vaultSlotName(safeName)
        val file = File(workspaceDir, slot)
        if (!file.exists()) return null
        return runCatching {
            val decrypted = VaultCipher.decryptBytes(file.readBytes())
            String(decrypted, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    fun writeWorkspaceFile(fileName: String, content: String, markModified: Boolean = false): Boolean {
        val safeName = sanitizeSafeFileName(fileName) ?: return false
        val slot = VaultCipher.vaultSlotName(safeName)
        val dir = workspaceDir
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, slot)
        return runCatching {
            val encrypted = VaultCipher.encryptBytes(content.toByteArray(StandardCharsets.UTF_8))
            file.writeBytes(encrypted)
            val names = loadManifestNames().toMutableSet()
            names += safeName
            saveManifestNames(names)
            if (markModified) {
                val mods = loadModifiedFlags().toMutableSet()
                mods += safeName
                saveModifiedFlags(mods)
            }
            true
        }.getOrDefault(false)
    }

    suspend fun importSingleUri(uri: Uri): Result<ZipImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val displayName = resolveDisplayName(uri) ?: "custom_module.py"
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Unable to read selected file.")

            // Auto-detect ZIP archive even if picked via single-file button
            if (displayName.endsWith(".zip", ignoreCase = true) || isZipMagic(bytes)) {
                return@runCatching importZipBytes(bytes)
            }

            val safeName = sanitizeSafeFileName(displayName)
                ?: error("Unsupported or unsafe file type: $displayName")
            if (!isAllowedModuleExtension(safeName)) {
                error("Only .py, .json, .txt, or config files are allowed.")
            }
            if (bytes.size > MAX_MODULE_BYTES) {
                error("File exceeds 5 MB vault limit.")
            }
            val content = String(bytes, StandardCharsets.UTF_8)
            check(writeWorkspaceFile(safeName, content, markModified = true)) {
                "Failed to write encrypted vault module."
            }
            ZipImportResult(extractedFiles = listOf(safeName), skippedFiles = emptyList())
        }
    }

    suspend fun importZipUri(uri: Uri): Result<ZipImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val stream = context.contentResolver.openInputStream(uri)
                ?: error("Unable to open ZIP archive.")
            stream.use { input ->
                val bytes = input.readBytes()
                importZipBytes(bytes)
            }
        }
    }

    private fun importZipBytes(zipBytes: ByteArray): ZipImportResult {
        val entries = extractSafeZipEntries(ByteArrayInputStream(zipBytes))
        if (entries.extracted.isEmpty()) {
            error("ZIP archive contained no supported .py/.json/.txt files.")
        }
        val names = loadManifestNames().toMutableSet()
        val mods = loadModifiedFlags().toMutableSet()
        for ((name, rawBytes) in entries.extracted) {
            val content = String(rawBytes, StandardCharsets.UTF_8)
            val slot = VaultCipher.vaultSlotName(name)
            val dir = workspaceDir
            if (!dir.exists()) dir.mkdirs()
            File(dir, slot).writeBytes(VaultCipher.encryptBytes(content.toByteArray(StandardCharsets.UTF_8)))
            names += name
            mods += name
        }
        saveManifestNames(names)
        saveModifiedFlags(mods)
        return ZipImportResult(
            extractedFiles = entries.extracted.keys.toList(),
            skippedFiles = entries.skipped
        )
    }

    suspend fun restoreDefaultBundledFiles(): WorkspaceReport = withContext(Dispatchers.IO) {
        val dir = workspaceDir
        if (dir.exists()) {
            dir.deleteRecursively()
        }
        provisionWorkspace()
    }

    private fun resolveDisplayName(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) return cursor.getString(idx)
                    }
                }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun loadManifestNames(): Set<String> {
        val file = File(workspaceDir, MANIFEST_SLOT)
        if (!file.exists()) return emptySet()
        return runCatching {
            val json = String(VaultCipher.decryptBytes(file.readBytes()), StandardCharsets.UTF_8)
            val arr = JSONArray(json)
            buildSet {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i)
                    if (v.isNotBlank()) add(v)
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun saveManifestNames(names: Set<String>) {
        runCatching {
            val dir = workspaceDir
            if (!dir.exists()) dir.mkdirs()
            val arr = JSONArray()
            names.sorted().forEach { arr.put(it) }
            File(dir, MANIFEST_SLOT).writeBytes(
                VaultCipher.encryptBytes(arr.toString().toByteArray(StandardCharsets.UTF_8))
            )
        }
    }

    private fun loadModifiedFlags(): Set<String> {
        val file = File(workspaceDir, MODIFIED_SLOT)
        if (!file.exists()) return emptySet()
        return runCatching {
            val json = String(VaultCipher.decryptBytes(file.readBytes()), StandardCharsets.UTF_8)
            val obj = JSONObject(json)
            val arr = obj.optJSONArray("modified") ?: JSONArray()
            buildSet {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i)
                    if (v.isNotBlank()) add(v)
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun saveModifiedFlags(flags: Set<String>) {
        runCatching {
            val dir = workspaceDir
            if (!dir.exists()) dir.mkdirs()
            val arr = JSONArray()
            flags.sorted().forEach { arr.put(it) }
            val obj = JSONObject().put("modified", arr)
            File(dir, MODIFIED_SLOT).writeBytes(
                VaultCipher.encryptBytes(obj.toString().toByteArray(StandardCharsets.UTF_8))
            )
        }
    }

    companion object {
        private const val MANIFEST_SLOT = "_manifest.dat"
        private const val MODIFIED_SLOT = "_modified.dat"
        private const val MAX_MODULE_BYTES = 5 * 1024 * 1024

        private val ALLOWED_EXTENSIONS = setOf(
            "py", "json", "txt", "cfg", "ini", "yaml", "yml", "toml", "md"
        )
        private val BLOCKED_EXTENSIONS = setOf(
            "dex", "jar", "so", "apk", "exe", "dll", "class", "sh", "bin"
        )

        data class ExtractedZipPayload(
            val extracted: Map<String, ByteArray>,
            val skipped: List<String>
        )

        fun isZipMagic(bytes: ByteArray): Boolean =
            bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()

        fun sanitizeSafeFileName(rawPath: String): String? {
            if (rawPath.contains("..")) return null
            val base = rawPath.replace('\\', '/').substringAfterLast('/').trim()
            if (base.isEmpty() || base.startsWith(".") || base.length > 96) return null
            return if (base.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }) base else null
        }

        fun isAllowedModuleExtension(fileName: String): Boolean {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            if (ext in BLOCKED_EXTENSIONS) return false
            return ext in ALLOWED_EXTENSIONS
        }

        fun extractSafeZipEntries(rawStream: InputStream): ExtractedZipPayload {
            val extracted = linkedMapOf<String, ByteArray>()
            val skipped = mutableListOf<String>()
            ZipInputStream(BufferedInputStream(rawStream)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val rawName = entry.name
                    if (!entry.isDirectory && !rawName.contains("__MACOSX")) {
                        val safeName = sanitizeSafeFileName(rawName)
                        if (safeName != null && isAllowedModuleExtension(safeName)) {
                            val out = ByteArrayOutputStream()
                            val buf = ByteArray(8192)
                            var total = 0
                            var overflow = false
                            while (true) {
                                val read = zis.read(buf)
                                if (read <= 0) break
                                total += read
                                if (total > MAX_MODULE_BYTES) {
                                    overflow = true
                                    break
                                }
                                out.write(buf, 0, read)
                            }
                            if (!overflow) {
                                extracted[safeName] = out.toByteArray()
                            } else {
                                skipped += safeName
                            }
                        } else {
                            skipped += rawName
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            return ExtractedZipPayload(extracted, skipped)
        }
    }
}
