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
    val missingFiles: List<String>,
    val autoInstalledPackages: List<String> = emptyList()
)

data class PipInstallOutcome(
    val installedPackages: List<RequirementStatus>,
    val newlyAdded: List<String>
)

data class DecryptedVaultModule(
    val fileName: String,
    val encryptedSizeBytes: Int,
    val decryptedContent: String,
    val wasEncrypted: Boolean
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
        "pycryptodomex" to "JCA AES-128-CBC + HMAC-SHA256",
        "cryptography" to "JCA AES-GCM + X.509 Engine",
        "protobuf" to "ProtoWireCodec Native",
        "protobuf-decoder" to "ProtoWireCodec Wire Inspector",
        "google-play-scraper" to "Version Resolver (ver.php)",
        "colorama" to "ANSI Console Renderer",
        "rich" to "Console Styled Renderer",
        "pysocks" to "SOCKS4/SOCKS5 Proxy Tunnel",
        "websockets" to "OkHttp WebSocket Engine",
        "websocket-client" to "OkHttp WebSocket Engine",
        "pyjwt" to "JWT HS256/RS256 Verifier",
        "certifi" to "Android TrustManager CA Bundle",
        "charset-normalizer" to "UTF-8/Charset Codec",
        "idna" to "JVM IDN Hostname Resolver",
        "packaging" to "Version Specifier Resolver",
        "python-telegram-bot" to "TelegramBotEngine Adapter",
        "pytelegrambotapi" to "TelegramBotEngine Adapter",
        "psutil" to "Android ProcessTelemetry",
        "dnspython" to "OkHttp DNS Resolver"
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
        "rich" to "rich",
        "socks" to "pysocks",
        "websockets" to "websockets",
        "websocket" to "websocket-client",
        "jwt" to "pyjwt",
        "certifi" to "certifi",
        "charset_normalizer" to "charset-normalizer",
        "idna" to "idna",
        "packaging" to "packaging",
        "telegram" to "python-telegram-bot",
        "telebot" to "pyTelegramBotAPI",
        "psutil" to "psutil",
        "dns" to "dnspython"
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
        val (reqStatuses, newlyAdded) = ensureAndBuildRequirementStatuses(installed)

        WorkspaceReport(
            workspaceDir = workspaceDir.absolutePath,
            installedFiles = installed,
            requirements = reqStatuses,
            missingFiles = missing,
            autoInstalledPackages = newlyAdded
        )
    }

    /**
     * Scans all encrypted .py scripts and requirements.txt, automatically installs missing
     * mapped or third-party dependencies into requirements.txt inside the encrypted vault, and resolves statuses.
     */
    private fun ensureAndBuildRequirementStatuses(
        installedFiles: List<String>,
        extraRequestedPackages: List<String> = emptyList()
    ): Pair<List<RequirementStatus>, List<String>> {
        val existingReqLines = readWorkspaceFile("requirements.txt")
            ?.lines()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && !it.startsWith("#") }
            ?.toMutableSet()
            ?: linkedSetOf()

        val localPyStems = installedFiles
            .filter { it.endsWith(".py", ignoreCase = true) }
            .map { it.substringBeforeLast('.').lowercase() }
            .toSet()

        val detectedFromScripts = linkedSetOf<String>()
        for (name in installedFiles) {
            if (!name.endsWith(".py", ignoreCase = true)) continue
            val rawSource = readWorkspaceFile(name) ?: continue
            val (source, _) = VaultScriptRuntime.unwrapPythonObfuscationIfAny(rawSource)
            detectedFromScripts += detectImportsFromPythonSource(
                source = source,
                localPyStems = localPyStems,
                importAliases = importPackageAliases
            )
        }
        detectedFromScripts.addAll(
            extraRequestedPackages.map { it.trim() }.filter { it.isNotEmpty() }
        )

        val existingBaseNames = existingReqLines.map { basePkgName(it) }.toSet()
        val missingPackages = detectedFromScripts.filter { basePkgName(it) !in existingBaseNames }
        if (missingPackages.isNotEmpty() || readWorkspaceFile("requirements.txt") == null) {
            val merged = if (existingReqLines.isEmpty() && missingPackages.isEmpty()) {
                nativeRequirementMap.keys.take(10)
            } else {
                existingReqLines + missingPackages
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
            nativeRequirementMap.keys.take(10)
        }

        val statuses = finalLines.map { pkg ->
            val cleanBase = basePkgName(pkg)
            RequirementStatus(
                packageName = pkg,
                nativeRuntimeModule = nativeRequirementMap[cleanBase]
                    ?: "Built-in Kotlin Runtime Adapter",
                installed = true
            )
        }
        return statuses to missingPackages
    }

    suspend fun installPipCommand(rawArgs: String): PipInstallOutcome = withContext(Dispatchers.IO) {
        val tokens = rawArgs.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val reqFileArgs = mutableListOf<String>()
        val requestedPkgs = mutableListOf<String>()
        var idx = 0
        while (idx < tokens.size) {
            val tok = tokens[idx]
            when {
                tok == "install" || tok == "--upgrade" || tok == "-U" || tok == "-q" || tok == "--quiet" -> Unit
                tok == "-r" || tok == "--requirement" -> {
                    val fileArg = tokens.getOrNull(idx + 1)
                    if (!fileArg.isNullOrBlank()) {
                        reqFileArgs += File(fileArg).name
                        idx++
                    }
                }
                tok.startsWith("-") -> Unit
                else -> requestedPkgs += tok
            }
            idx++
        }

        for (reqFile in reqFileArgs) {
            readWorkspaceFile(reqFile)?.lineSequence()?.forEach { line ->
                val clean = line.substringBefore("#").trim()
                if (clean.isNotEmpty()) requestedPkgs += clean
            }
        }

        val installed = listAllKnownNamesSync()
        val (statuses, newlyAdded) = ensureAndBuildRequirementStatuses(installed, requestedPkgs)
        PipInstallOutcome(installedPackages = statuses, newlyAdded = newlyAdded)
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

    fun decryptVaultModuleInMemory(fileName: String): DecryptedVaultModule? {
        val safeName = File(fileName).name
        val slot = VaultCipher.vaultSlotName(safeName)
        val encrypted = readEncryptedSlot(slot) ?: return null
        return runCatching {
            val (plainBytes, wasEncrypted) = VaultCipher.decryptAnyToPlaintextBytes(encrypted)
            val text = String(plainBytes, StandardCharsets.UTF_8)
            DecryptedVaultModule(
                fileName = safeName,
                encryptedSizeBytes = encrypted.size,
                decryptedContent = text,
                wasEncrypted = wasEncrypted
            )
        }.getOrNull()
    }

    fun readWorkspaceFile(fileName: String): String? =
        decryptVaultModuleInMemory(fileName)?.decryptedContent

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
                error("Only .py, .json, .txt, config, or encrypted (.enc/.dat/.srvt) files are allowed.")
            }
            if (bytes.size > MAX_MODULE_BYTES) {
                error("File exceeds 5 MB vault limit.")
            }
            val (plainBytes, wasEncrypted) = VaultCipher.decryptAnyToPlaintextBytes(bytes)
            if (safeName.substringAfterLast('.', "").lowercase() in ENCRYPTED_WRAPPER_EXTENSIONS && !wasEncrypted) {
                // Only accept .enc/.dat/.srvt if it is a valid SRVT/enc1 vault file or readable text
                val hasBinaryGarbage = plainBytes.any { b -> b.toInt() == 0 }
                if (hasBinaryGarbage) {
                    error("Encrypted file format unrecognized or key mismatch.")
                }
            }
            val content = String(plainBytes, StandardCharsets.UTF_8)
            val resolvedName = resolveImportedModuleName(safeName, content)
            check(writeWorkspaceFile(resolvedName, content, markModified = true)) {
                "Failed to write encrypted vault module."
            }
            ZipImportResult(extractedFiles = listOf(resolvedName), skippedFiles = emptyList())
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
            error("ZIP archive contained no supported .py/.json/.txt/.enc files.")
        }
        val names = loadManifestNames().toMutableSet()
        val mods = loadModifiedFlags().toMutableSet()
        val deleted = loadDeletedFlags().toMutableSet()
        val importedNames = mutableListOf<String>()

        for ((rawName, rawBytes) in entries.extracted) {
            val (plainBytes, _) = VaultCipher.decryptAnyToPlaintextBytes(rawBytes)
            val content = String(plainBytes, StandardCharsets.UTF_8)
            val resolvedName = resolveImportedModuleName(rawName, content)
            val slot = VaultCipher.vaultSlotName(resolvedName)
            writeEncryptedSlot(slot, VaultCipher.encryptBytes(content.toByteArray(StandardCharsets.UTF_8)))
            names += resolvedName
            mods += resolvedName
            deleted.remove(resolvedName)
            importedNames += resolvedName
        }
        saveManifestNames(names)
        saveModifiedFlags(mods)
        saveDeletedFlags(deleted)
        return ZipImportResult(
            extractedFiles = importedNames,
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

        private val ENCRYPTED_WRAPPER_EXTENSIONS = setOf("enc", "dat", "srvt", "vault")
        private val ALLOWED_EXTENSIONS = setOf(
            "py", "json", "txt", "cfg", "ini", "yaml", "yml", "toml", "md",
            "enc", "dat", "srvt", "vault"
        )
        private val BLOCKED_EXTENSIONS = setOf(
            "dex", "jar", "so", "apk", "exe", "dll", "class", "sh", "bin"
        )

        fun resolveImportedModuleName(safeName: String, decryptedContent: String): String {
            val ext = safeName.substringAfterLast('.', "").lowercase()
            if (ext !in ENCRYPTED_WRAPPER_EXTENSIONS) return safeName
            val stem = safeName.substringBeforeLast('.')
            val innerExt = stem.substringAfterLast('.', "").lowercase()
            if (innerExt in setOf("py", "json", "txt", "cfg", "ini", "yaml", "yml", "toml", "md")) {
                return stem
            }
            val trimmed = decryptedContent.trimStart()
            return when {
                trimmed.startsWith("{") || trimmed.startsWith("[") -> "$stem.json"
                trimmed.contains("=") && !trimmed.contains("import ") && !trimmed.contains("def ") -> "$stem.txt"
                else -> "$stem.py"
            }
        }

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

        private val PYTHON_STDLIB_MODULES = setOf(
            "os", "sys", "json", "time", "math", "random", "asyncio", "threading",
            "concurrent", "urllib", "http", "ssl", "socket", "struct", "hashlib",
            "hmac", "base64", "binascii", "re", "datetime", "pathlib", "typing",
            "secrets", "shutil", "subprocess", "traceback", "logging", "io",
            "itertools", "functools", "collections", "dataclasses", "enum", "uuid",
            "copy", "zlib", "gzip", "zipfile", "tempfile", "platform", "inspect",
            "importlib", "signal", "queue", "string", "textwrap", "argparse",
            "getpass", "ctypes", "abc", "contextlib", "warnings", "weakref", "gc",
            "csv", "xml", "html", "email", "mimetypes", "codecs", "locale", "glob",
            "fnmatch", "stat", "errno", "select", "selectors", "mmap", "array",
            "bisect", "heapq", "decimal", "fractions", "numbers", "operator",
            "pprint", "reprlib", "types", "unittest", "__future__", "builtins",
            "pip", "venv", "ensurepip", "distutils", "pkg_resources"
        )

        private val IMPORT_LINE_REGEX = Regex("""^\s*import\s+([A-Za-z_][A-Za-z0-9_.,\s]*)""")
        private val FROM_IMPORT_REGEX = Regex("""^\s*from\s+([A-Za-z_][A-Za-z0-9_.]*)\s+import\b""")

        internal fun basePkgName(spec: String): String =
            spec.trim()
                .substringBefore("==")
                .substringBefore(">=")
                .substringBefore("<=")
                .substringBefore("~=")
                .substringBefore("!=" )
                .substringBefore("[")
                .trim()
                .lowercase()

        internal fun detectImportsFromPythonSource(
            source: String,
            localPyStems: Set<String> = emptySet(),
            importAliases: Map<String, String> = mapOf(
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
                "rich" to "rich",
                "socks" to "pysocks",
                "websockets" to "websockets",
                "jwt" to "pyjwt",
                "certifi" to "certifi",
                "telebot" to "pyTelegramBotAPI",
                "telegram" to "python-telegram-bot"
            )
        ): Set<String> {
            val found = linkedSetOf<String>()
            source.lineSequence().forEach { rawLine ->
                val clean = rawLine.substringBefore("#").trim()
                if (clean.isEmpty()) return@forEach

                IMPORT_LINE_REGEX.find(clean)?.let { m ->
                    m.groupValues[1].split(",").forEach { seg ->
                        val fullMod = seg.trim().substringBefore(" as ").trim()
                        val topMod = fullMod.substringBefore('.')
                        val alias = importAliases[fullMod] ?: importAliases[topMod]
                        if (alias != null) {
                            found += alias
                        } else if (topMod.isNotBlank() &&
                            topMod.lowercase() !in PYTHON_STDLIB_MODULES &&
                            topMod.lowercase() !in localPyStems &&
                            !topMod.startsWith("_")
                        ) {
                            found += topMod.lowercase()
                        }
                    }
                }

                FROM_IMPORT_REGEX.find(clean)?.let { m ->
                    val fullMod = m.groupValues[1].trim()
                    val topMod = fullMod.substringBefore('.')
                    val alias = importAliases[fullMod] ?: importAliases[topMod]
                    if (alias != null) {
                        found += alias
                    } else if (topMod.isNotBlank() &&
                        topMod.lowercase() !in PYTHON_STDLIB_MODULES &&
                        topMod.lowercase() !in localPyStems &&
                        !topMod.startsWith("_")
                    ) {
                        found += topMod.lowercase()
                    }
                }
            }
            return found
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
