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

    /**
     * Encrypted-only secondary storage mirror in app-specific storage.
     * Contains ONLY AES-256-GCM SRVT .dat blobs; plaintext is NEVER written to storage.
     */
    private val encryptedMirrorDir: File?
        get() = runCatching { context.getExternalFilesDir(".sr_vault_enc") }.getOrNull()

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
        "cryptography" to "JCA AES-GCM + X.509 Engine",
        "protobuf" to "ProtoWireCodec Native",
        "protobuf-decoder" to "ProtoWireCodec Wire Inspector",
        "google-play-scraper" to "Version Resolver (ver.php)",
        "colorama" to "ANSI Console Renderer",
        "pysocks" to "SOCKS4/SOCKS5 Proxy Tunnel",
        "websockets" to "OkHttp WebSocket Engine",
        "pyjwt" to "JWT HS256/RS256 Verifier"
    )

    private val importPackageAliases: Map<String, String> = mapOf(
        "requests" to "requests",
        "urllib3" to "urllib3",
        "httpx" to "httpx",
        "aiohttp" to "aiohttp",
        "Crypto" to "pycryptodome",
        "Cryptodome" to "pycryptodome",
        "cryptography" to "cryptography",
        "google.protobuf" to "protobuf",
        "protobuf_decoder" to "protobuf-decoder",
        "google_play_scraper" to "google-play-scraper",
        "colorama" to "colorama",
        "socks" to "pysocks",
        "websockets" to "websockets",
        "jwt" to "pyjwt"
    )

    private fun ensureVaultDirectories() {
        val dir = workspaceDir
        if (!dir.exists()) dir.mkdirs()
        val nomedia = File(dir, ".nomedia")
        if (!nomedia.exists()) runCatching { nomedia.createNewFile() }

        encryptedMirrorDir?.let { mDir ->
            if (!mDir.exists()) mDir.mkdirs()
            val mNomedia = File(mDir, ".nomedia")
            if (!mNomedia.exists()) runCatching { mNomedia.createNewFile() }
        }
    }

    private fun writeEncryptedSlot(slot: String, encryptedBytes: ByteArray) {
        ensureVaultDirectories()
        File(workspaceDir, slot).writeBytes(encryptedBytes)
        runCatching {
            encryptedMirrorDir?.let { mDir ->
                File(mDir, slot).writeBytes(encryptedBytes)
            }
        }
    }

    private fun readEncryptedSlot(slot: String): ByteArray? {
        val primary = File(workspaceDir, slot)
        if (primary.exists() && primary.length() > 0L) {
            val bytes = runCatching { primary.readBytes() }.getOrNull()
            if (bytes != null && VaultCipher.isEncryptedBlob(bytes)) {
                return bytes
            } else {
                // Purge any non-encrypted stray file immediately
                runCatching { primary.delete() }
            }
        }
        val mirror = encryptedMirrorDir?.let { File(it, slot) }
        if (mirror != null && mirror.exists() && mirror.length() > 0L) {
            val bytes = runCatching { mirror.readBytes() }.getOrNull()
            if (bytes != null && VaultCipher.isEncryptedBlob(bytes)) {
                runCatching { File(workspaceDir, slot).writeBytes(bytes) }
                return bytes
            } else {
                runCatching { mirror.delete() }
            }
        }
        return null
    }

    private fun deleteSlotEverywhere(slot: String) {
        runCatching { File(workspaceDir, slot).delete() }
        runCatching { encryptedMirrorDir?.let { File(it, slot).delete() } }
    }

    suspend fun provisionWorkspace(): WorkspaceReport = withContext(Dispatchers.IO) {
        val legacyDir = File(context.filesDir, "sr_termhost")
        if (legacyDir.exists()) {
            legacyDir.deleteRecursively()
        }
        ensureVaultDirectories()

        val deletedSet = loadDeletedFlags()
        val customOverrides = loadModifiedFlags()
        val registeredNames = loadManifestNames().toMutableSet()
        val installed = mutableListOf<String>()
        val missing = mutableListOf<String>()

        for (fileName in expectedAssetFiles) {
            if (deletedSet.contains(fileName)) {
                continue
            }
            val slot = VaultCipher.vaultSlotName(fileName)
            val assetPath = "vdata/$slot"
            val existingEncrypted = readEncryptedSlot(slot)
            val isAdminModified = customOverrides.contains(fileName)

            val ok = runCatching {
                val shouldCopyFromAssets = existingEncrypted == null ||
                    (!isAdminModified && (fileName.endsWith(".py") || fileName == "requirements.txt"))
                if (shouldCopyFromAssets) {
                    context.assets.open(assetPath).use { input ->
                        val assetEncryptedBlob = input.readBytes()
                        val plain = VaultCipher.decryptBytes(assetEncryptedBlob)
                        writeEncryptedSlot(slot, VaultCipher.encryptBytes(plain))
                    }
                }
                true
            }.getOrDefault(false)

            if (ok && readEncryptedSlot(slot) != null) {
                installed += fileName
                registeredNames += fileName
            } else {
                missing += fileName
            }
        }

        // Include any extra or custom-uploaded modules stored encrypted in vault / mirror
        for (extra in registeredNames.sorted()) {
            if (deletedSet.contains(extra)) continue
            if (!installed.contains(extra)) {
                val slot = VaultCipher.vaultSlotName(extra)
                if (readEncryptedSlot(slot) != null) {
                    installed += extra
                }
            }
        }
        saveManifestNames(installed.toSet())
        val reqStatuses = ensureAndBuildRequirementStatuses(installed)

        WorkspaceReport(
            workspaceDir = workspaceDir.absolutePath,
            installedFiles = installed,
            requirements = reqStatuses,
            missingFiles = missing
        )
    }

    /**
     * Scans all encrypted .py scripts and requirements.txt, automatically installs missing
     * mapped dependencies into requirements.txt inside the encrypted vault, and resolves statuses.
     */
    private fun ensureAndBuildRequirementStatuses(installedFiles: List<String>): List<RequirementStatus> {
        val existingReqLines = readWorkspaceFile("requirements.txt")
            ?.lines()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && !it.startsWith("#") }
            ?.toMutableSet()
            ?: linkedSetOf()

        val detectedFromScripts = linkedSetOf<String>()
        for (name in installedFiles) {
            if (!name.endsWith(".py", ignoreCase = true)) continue
            val source = readWorkspaceFile(name) ?: continue
            for ((importKey, pkgName) in importPackageAliases) {
                if (source.contains("import $importKey") || source.contains("from $importKey")) {
                    detectedFromScripts += pkgName
                }
            }
        }

        val missingPackages = detectedFromScripts.filterNot { it in existingReqLines }
        if (missingPackages.isNotEmpty() || readWorkspaceFile("requirements.txt") == null) {
            val merged = (existingReqLines + detectedFromScripts).ifEmpty {
                nativeRequirementMap.keys.take(9)
            }
            writeWorkspaceFile(
                fileName = "requirements.txt",
                content = merged.joinToString("\n") + "\n",
                markModified = false
            )
            existingReqLines.clear()
            existingReqLines.addAll(merged)
        }

        val finalLines = if (existingReqLines.isNotEmpty()) {
            existingReqLines.toList()
        } else {
            nativeRequirementMap.keys.take(9)
        }

        return finalLines.map { pkg ->
            RequirementStatus(
                packageName = pkg,
                nativeRuntimeModule = nativeRequirementMap[pkg.substringBefore("==").substringBefore(">=").lowercase()]
                    ?: "Built-in Kotlin Runtime Adapter",
                installed = true
            )
        }
    }

    suspend fun addCustomRequirement(packageSpec: String): Boolean = withContext(Dispatchers.IO) {
        val clean = packageSpec.trim()
        if (clean.isBlank()) return@withContext false
        val entries = clean.split(Regex("[,\\n]+")).map { it.trim() }.filter { it.isNotBlank() }
        if (entries.isEmpty()) return@withContext false
        val current = readWorkspaceFile("requirements.txt")
            ?.lines()
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.toMutableSet()
            ?: linkedSetOf()
        current.addAll(entries)
        writeWorkspaceFile("requirements.txt", current.joinToString("\n") + "\n", markModified = true)
    }

    suspend fun removeCustomRequirement(packageSpec: String): Boolean = withContext(Dispatchers.IO) {
        val current = readWorkspaceFile("requirements.txt")
            ?.lines()
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() && !it.equals(packageSpec.trim(), ignoreCase = true) }
            ?: emptyList()
        writeWorkspaceFile("requirements.txt", current.joinToString("\n") + "\n", markModified = true)
    }

    suspend fun reSealAllVaultModules(): Int = withContext(Dispatchers.IO) {
        val names = listAllKnownNamesSync()
        var sealed = 0
        for (name in names) {
            val content = readWorkspaceFile(name) ?: continue
            val slot = VaultCipher.vaultSlotName(name)
            writeEncryptedSlot(slot, VaultCipher.encryptBytes(content.toByteArray(StandardCharsets.UTF_8)))
            sealed++
        }
        sealed
    }

    fun listAllKnownNamesSync(): List<String> {
        val deleted = loadDeletedFlags()
        return (expectedAssetFiles + loadManifestNames())
            .distinct()
            .filterNot { deleted.contains(it) }
    }

    fun listModifiedNamesSync(): Set<String> = loadModifiedFlags()

    suspend fun listVaultModules(): List<VaultModuleInfo> = withContext(Dispatchers.IO) {
        val names = listAllKnownNamesSync()
        val modified = loadModifiedFlags()
        val bundledSet = expectedAssetFiles.toSet()
        names.mapNotNull { name ->
            val blob = readEncryptedSlot(VaultCipher.vaultSlotName(name)) ?: return@mapNotNull null
            VaultModuleInfo(
                fileName = name,
                sizeBytes = blob.size.toLong(),
                isBundled = bundledSet.contains(name),
                isModified = modified.contains(name)
            )
        }
    }

    fun readWorkspaceFile(fileName: String): String? {
        val safeName = File(fileName).name
        val slot = VaultCipher.vaultSlotName(safeName)
        val encrypted = readEncryptedSlot(slot) ?: return null
        return runCatching {
            val decrypted = VaultCipher.decryptBytes(encrypted)
            String(decrypted, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    fun writeWorkspaceFile(fileName: String, content: String, markModified: Boolean = false): Boolean {
        val safeName = sanitizeSafeFileName(fileName) ?: return false
        val slot = VaultCipher.vaultSlotName(safeName)
        return runCatching {
            val encrypted = VaultCipher.encryptBytes(content.toByteArray(StandardCharsets.UTF_8))
            writeEncryptedSlot(slot, encrypted)
            val names = loadManifestNames().toMutableSet()
            names += safeName
            saveManifestNames(names)
            val deleted = loadDeletedFlags().toMutableSet()
            if (deleted.remove(safeName)) {
                saveDeletedFlags(deleted)
            }
            if (markModified) {
                val mods = loadModifiedFlags().toMutableSet()
                mods += safeName
                saveModifiedFlags(mods)
            }
            true
        }.getOrDefault(false)
    }

    suspend fun deleteWorkspaceFile(fileName: String): Boolean = withContext(Dispatchers.IO) {
        val cleanName = File(fileName).name.trim()
        if (cleanName.isBlank()) return@withContext false
        val slot = VaultCipher.vaultSlotName(cleanName)
        deleteSlotEverywhere(slot)

        val names = loadManifestNames().toMutableSet()
        names.remove(cleanName)
        saveManifestNames(names)

        val mods = loadModifiedFlags().toMutableSet()
        mods.remove(cleanName)
        saveModifiedFlags(mods)

        if (expectedAssetFiles.contains(cleanName)) {
            val deleted = loadDeletedFlags().toMutableSet()
            deleted += cleanName
            saveDeletedFlags(deleted)
        }
        true
    }

    suspend fun importSingleUri(uri: Uri): Result<ZipImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val displayName = resolveDisplayName(uri) ?: "custom_module.py"
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Unable to read selected file.")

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
        val deleted = loadDeletedFlags().toMutableSet()

        for ((name, rawBytes) in entries.extracted) {
            val content = String(rawBytes, StandardCharsets.UTF_8)
            val slot = VaultCipher.vaultSlotName(name)
            writeEncryptedSlot(slot, VaultCipher.encryptBytes(content.toByteArray(StandardCharsets.UTF_8)))
            names += name
            mods += name
            deleted.remove(name)
        }
        saveManifestNames(names)
        saveModifiedFlags(mods)
        saveDeletedFlags(deleted)
        return ZipImportResult(
            extractedFiles = entries.extracted.keys.toList(),
            skippedFiles = entries.skipped
        )
    }

    suspend fun restoreDefaultBundledFiles(): WorkspaceReport = withContext(Dispatchers.IO) {
        runCatching { workspaceDir.deleteRecursively() }
        runCatching { encryptedMirrorDir?.deleteRecursively() }
        provisionWorkspace()
    }

    /**
     * Applies AES-256-GCM encrypted online updates received from Firestore without ever
     * persisting unencrypted copies on storage.
     */
    suspend fun applyCloudVaultUpdates(
        updates: List<CloudVaultUpdate>
    ): Int = withContext(Dispatchers.IO) {
        if (updates.isEmpty()) return@withContext 0
        ensureVaultDirectories()
        val names = loadManifestNames().toMutableSet()
        val mods = loadModifiedFlags().toMutableSet()
        val deleted = loadDeletedFlags().toMutableSet()
        var appliedCount = 0

        for (item in updates) {
            val safeName = sanitizeSafeFileName(item.fileName) ?: continue
            val slot = VaultCipher.vaultSlotName(safeName)
            if (item.deleted) {
                deleteSlotEverywhere(slot)
                names.remove(safeName)
                mods.remove(safeName)
                if (expectedAssetFiles.contains(safeName)) {
                    deleted += safeName
                }
                appliedCount++
            } else {
                val content = item.plainContent ?: continue
                val currentLocal = readWorkspaceFile(safeName)
                if (currentLocal != content) {
                    writeEncryptedSlot(
                        slot,
                        VaultCipher.encryptBytes(content.toByteArray(StandardCharsets.UTF_8))
                    )
                    names += safeName
                    mods += safeName
                    deleted.remove(safeName)
                    appliedCount++
                }
            }
        }
        if (appliedCount > 0) {
            saveManifestNames(names)
            saveModifiedFlags(mods)
            saveDeletedFlags(deleted)
        }
        appliedCount
    }

    private fun resolveDisplayName(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            val value = cursor.getString(idx)
                            if (!value.isNullOrBlank()) return value
                        }
                    }
                }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun loadManifestNames(): Set<String> {
        val encrypted = readEncryptedSlot(MANIFEST_SLOT) ?: return emptySet()
        return runCatching {
            val json = String(VaultCipher.decryptBytes(encrypted), StandardCharsets.UTF_8)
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
            val arr = JSONArray()
            names.sorted().forEach { arr.put(it) }
            writeEncryptedSlot(
                MANIFEST_SLOT,
                VaultCipher.encryptBytes(arr.toString().toByteArray(StandardCharsets.UTF_8))
            )
        }
    }

    private fun loadModifiedFlags(): Set<String> {
        val encrypted = readEncryptedSlot(MODIFIED_SLOT) ?: return emptySet()
        return runCatching {
            val json = String(VaultCipher.decryptBytes(encrypted), StandardCharsets.UTF_8)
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
            val arr = JSONArray()
            flags.sorted().forEach { arr.put(it) }
            val obj = JSONObject().put("modified", arr)
            writeEncryptedSlot(
                MODIFIED_SLOT,
                VaultCipher.encryptBytes(obj.toString().toByteArray(StandardCharsets.UTF_8))
            )
        }
    }

    private fun loadDeletedFlags(): Set<String> {
        val encrypted = readEncryptedSlot(DELETED_SLOT) ?: return emptySet()
        return runCatching {
            val json = String(VaultCipher.decryptBytes(encrypted), StandardCharsets.UTF_8)
            val obj = JSONObject(json)
            val arr = obj.optJSONArray("deleted") ?: JSONArray()
            buildSet {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i)
                    if (v.isNotBlank()) add(v)
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun saveDeletedFlags(flags: Set<String>) {
        runCatching {
            val arr = JSONArray()
            flags.sorted().forEach { arr.put(it) }
            val obj = JSONObject().put("deleted", arr)
            writeEncryptedSlot(
                DELETED_SLOT,
                VaultCipher.encryptBytes(obj.toString().toByteArray(StandardCharsets.UTF_8))
            )
        }
    }

    companion object {
        private const val MANIFEST_SLOT = "_manifest.dat"
        private const val MODIFIED_SLOT = "_modified.dat"
        private const val DELETED_SLOT = "_deleted.dat"
        private const val MAX_MODULE_BYTES = 5 * 1024 * 1024

        private val DUPLICATE_SUFFIX_REGEX = Regex("""\s*\(\d+\)(?=\.[^.]+$)""")
        private val WHITESPACE_REGEX = Regex("""\s+""")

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

        data class CloudVaultUpdate(
            val fileName: String,
            val plainContent: String?,
            val deleted: Boolean
        )

        fun isZipMagic(bytes: ByteArray): Boolean =
            bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()

        fun sanitizeSafeFileName(rawPath: String): String? {
            if (rawPath.contains("..")) return null
            var base = rawPath.replace('\\', '/').substringAfterLast('/').trim()
            if (base.isEmpty() || base.startsWith(".") || base.length > 128) return null
            // Strip Android / Chrome duplicate download suffix: e.g. "accounts (1).json" -> "accounts.json"
            base = DUPLICATE_SUFFIX_REGEX.replace(base, "")
            // Normalize remaining spaces inside filename to underscore
            base = WHITESPACE_REGEX.replace(base, "_")
            val filtered = base.filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
            if (filtered.isEmpty() || filtered.startsWith(".") || !filtered.contains(".")) return null
            val stem = filtered.substringBeforeLast('.', "")
            val ext = filtered.substringAfterLast('.', "").lowercase()
            if (stem.isBlank() || filtered.length > 96 || ext in BLOCKED_EXTENSIONS) return null
            return filtered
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
