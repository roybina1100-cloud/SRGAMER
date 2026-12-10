package com.example

import com.example.data.local.LicenseManager
import com.example.data.local.SandboxConfig
import com.example.data.remote.AdminControlPolicy
import com.example.data.remote.BlockedDeviceRecord
import com.example.data.remote.BotFailoverLease
import com.example.data.remote.DevicePresenceInfo
import com.example.data.remote.RealtimeVaultSyncRepository
import com.example.data.remote.RtdbEncryptedLicense
import com.example.data.remote.RtdbEncryptedVaultModule
import com.example.data.remote.TamperAlertRecord
import com.example.engine.CryptoUtils
import com.example.engine.GarenaPacketCodec
import com.example.engine.ProtoWireCodec
import com.example.engine.ProxyManager
import com.example.engine.TelegramBotEngine
import com.example.engine.TelegramInlineButton
import com.example.engine.VaultScriptRuntime
import com.example.engine.WorkspaceProvisioner
import com.example.security.VaultCipher
import com.google.gson.reflect.TypeToken
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SrTermHostUnitTest {

    @Test
    fun aesRoundTripMatchesExpected() {
        val original = ProtoWireCodec.encodeFields(mapOf(1 to "SR123456", 5 to 102000007))
        val encrypted = CryptoUtils.encryptAesCbc(original)
        val decrypted = CryptoUtils.decryptAesCbc(encrypted)
        assertArrayEquals(original, decrypted)
    }

    @Test
    fun protoDecodeExtractsFieldsCorrectly() {
        val encoded = ProtoWireCodec.encodeFields(mapOf(1 to 19308563698L, 8 to "jwt.payload.sig"))
        val decoded = ProtoWireCodec.decodeRawFields(encoded)
        assertEquals(19308563698L, decoded[1])
        assertEquals("jwt.payload.sig", String(decoded[8] as ByteArray))
    }

    @Test
    fun formatCountdownFormatsMinutesAndHours() {
        assertEquals("01:00", LicenseManager.formatCountdown(60_000L))
        assertEquals("01:00:00", LicenseManager.formatCountdown(3_600_000L))
        assertEquals("1m", LicenseManager.formatDurationCompact(1L))
        assertTrue(LicenseManager.formatDurationCompact(120L) == "2h")
    }

    @Test
    fun parseCustomProxyHandlesHostPortAndScheme() {
        val manager = ProxyManager()
        val parsed = manager.parseCustomProxy("http://103.152.112.162:8080")
        assertEquals("103.152.112.162", parsed?.host)
        assertEquals(8080, parsed?.port)
        assertEquals(java.net.Proxy.Type.HTTP, parsed?.type)

        val socks = manager.parseCustomProxy("socks5://user:pass@43.134.68.153:1080")
        assertEquals("43.134.68.153", socks?.host)
        assertEquals(1080, socks?.port)
        assertEquals(java.net.Proxy.Type.SOCKS, socks?.type)

        val plain = manager.parseCustomProxy("103.174.102.127:3128")
        assertEquals("103.174.102.127", plain?.host)
        assertEquals(3128, plain?.port)

        assertNull(manager.parseCustomProxy("invalid_proxy"))
    }

    @Test
    fun vaultCipherDecryptsEncryptedAssetBlobs() {
        val payload = "secret-vault-data-123".toByteArray()
        val encrypted = VaultCipher.encryptBytes(payload)
        assertFalse(encrypted.contentEquals(payload))
        val decrypted = VaultCipher.decryptBytes(encrypted)
        assertArrayEquals(payload, decrypted)

        val slot = VaultCipher.vaultSlotName("requirements.txt")
        val assetBlob = File("src/main/assets/vdata/$slot")
        if (assetBlob.exists()) {
            val restored = String(VaultCipher.decryptBytes(assetBlob.readBytes()))
            assertTrue(restored.contains("requests") || restored.contains("urllib3"))
        }
    }

    @Test
    fun zipExtractionExtractsValidCodeAndBlocksUnsafeEntries() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("bundle/main.py"))
            zos.write("print('ok')".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("../../evil.dex"))
            zos.write(byteArrayOf(1, 2, 3))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("accounts.json"))
            zos.write("[]".toByteArray())
            zos.closeEntry()
        }
        val result = WorkspaceProvisioner.extractSafeZipEntries(ByteArrayInputStream(baos.toByteArray()))
        assertTrue(result.extracted.containsKey("main.py"))
        assertTrue(result.extracted.containsKey("accounts.json"))
        assertFalse(result.extracted.containsKey("evil.dex"))
        assertEquals(1, result.skipped.size)
    }

    @Test
    fun normalizeTelegramUrlHandlesHandlesAndUrls() {
        assertEquals("https://t.me/sr_bots", SandboxConfig.normalizeTelegramUrl("@sr_bots"))
        assertEquals("https://t.me/sr_bots", SandboxConfig.normalizeTelegramUrl("t.me/sr_bots"))
        assertEquals("https://t.me/sr_bots", SandboxConfig.normalizeTelegramUrl("https://t.me/sr_bots"))
        assertEquals("https://t.me/sr_bots", SandboxConfig.normalizeTelegramUrl("sr_bots"))
        assertEquals("", SandboxConfig.normalizeTelegramUrl("   "))
    }

    @Test
    fun sanitizeSafeFileNameHandlesDuplicateAndSpacedNames() {
        assertEquals("accounts.json", WorkspaceProvisioner.sanitizeSafeFileName("accounts (1).json"))
        assertEquals("main.py", WorkspaceProvisioner.sanitizeSafeFileName("main (2).py"))
        assertEquals("my_bot_script.py", WorkspaceProvisioner.sanitizeSafeFileName("my bot script.py"))
        assertNull(WorkspaceProvisioner.sanitizeSafeFileName("../evil.py"))
        assertNull(WorkspaceProvisioner.sanitizeSafeFileName("payload.dex"))
    }

    @Test
    fun vaultCipherRejectsUnencryptedBlobs() {
        val plaintext = "{\"plain\":true}".toByteArray()
        assertFalse(VaultCipher.isEncryptedBlob(plaintext))
        var threw = false
        try {
            VaultCipher.decryptBytes(plaintext)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun vaultScriptRuntimeParsesCustomOverrides() {
        val sources = mapOf(
            "custom_cfg.py" to """
                RELEASE_VERSION = "OB56"
                prefix = "PRO_"
                region = "ind"
                bot_count = 6
                guild_id = 3057112074
                PROXY = "103.152.112.162:8080"
                URL_MAJOR_LOGIN = "https://custom.login.example/MajorLogin"
                START_MATCH_INTERVAL = 2
            """.trimIndent(),
            "proxies.txt" to "43.134.68.153:3128\n"
        )
        val overrides = VaultScriptRuntime.parseOverridesFromSources(sources)
        assertEquals("OB56", overrides.releaseVersion)
        assertEquals("PRO", overrides.nickPrefix)
        assertEquals("IND", overrides.defaultRegionOverride)
        assertEquals(6, overrides.defaultBotCountOverride)
        assertEquals("3057112074", overrides.clanIdOverride)
        assertTrue(overrides.customProxies.contains("103.152.112.162:8080"))
        assertTrue(overrides.customProxies.contains("43.134.68.153:3128"))
        assertEquals("https://custom.login.example/MajorLogin", overrides.urlMajorLogin)
        assertEquals(2000L, overrides.startMatchIntervalMs)
    }

    @Test
    fun garenaPacketCodecBuildsTcpAndUdpFrames() {
        val regPayload = GarenaPacketCodec.buildMajorRegisterPayload(
            nick = "SR_TEST01",
            accessToken = "tok_123",
            openId = "00112233445566778899aabbccddeeff",
            langCode = "en",
            gameVersion = "1.132.21"
        )
        assertTrue(regPayload.isNotEmpty())
        assertTrue(regPayload.size % 16 == 0)

        val tcpStart = GarenaPacketCodec.buildTcpStartupPacket(
            accountId = 19308563698L,
            jwtToken = "jwt.header.sig",
            serverTime = 1712000000L,
            key = CryptoUtils.AES_KEY,
            iv = CryptoUtils.AES_IV,
            region = "IND"
        )
        assertEquals(0x72.toByte(), tcpStart[0])
        assertEquals(0x14.toByte(), tcpStart[1])

        val teamPkt = GarenaPacketCodec.createTeamPacket("1.132.21", "BD")
        assertEquals(0x05.toByte(), teamPkt[0])
        assertEquals(0x19.toByte(), teamPkt[1])

        val teaOut = GarenaPacketCodec.teaCbcEncrypt(ByteArray(16) { 0x41 }, CryptoUtils.AES_KEY)
        assertEquals(16, teaOut.size)

        val helloPkt = GarenaPacketCodec.buildUdpHelloPacket(19308563698L, CryptoUtils.AES_KEY)
        assertEquals(0x5A.toByte(), helloPkt[0])
        val expectedCrc = GarenaPacketCodec.crc7(helloPkt, 2).toByte()
        assertEquals(expectedCrc, helloPkt[1])
    }

    @Test
    fun garenaLoginPayloadsMatchBdAndIndProfiles() {
        val (bdLoginEnc, bdDataEnc) = GarenaPacketCodec.buildLoginAndDataPayloads(
            accessToken = "acc_tok",
            openId = "open_id_bd",
            gameVersion = "1.132.21",
            langCode = "bn",
            region = "BD",
            clientIp = "103.145.210.12",
            deviceId = "Google|bd-123",
            vercfgSign = "1.ca0297f5195a4bdf"
        )
        val bdFields = ProtoWireCodec.decodeRawFields(CryptoUtils.decryptAesCbc(bdLoginEnc))
        assertFalse(bdFields.containsKey(26))
        assertEquals(1666L, bdFields[12])
        assertEquals(750L, bdFields[13])
        assertEquals("1.ca0297f5195a4bdf", String(bdFields[107] as ByteArray))

        val bdDataFields = ProtoWireCodec.decodeRawFields(CryptoUtils.decryptAesCbc(bdDataEnc))
        assertEquals("0", String(bdDataFields[99] as ByteArray))
        assertEquals(1L, bdDataFields[103])

        val (indLoginEnc, _) = GarenaPacketCodec.buildLoginAndDataPayloads(
            accessToken = "acc_tok_in",
            openId = "open_id_in",
            gameVersion = "1.134.21",
            langCode = "hi",
            region = "IND",
            clientIp = "103.212.144.20",
            deviceId = "Google|ind-123",
            vercfgSign = "1.763c4ba554933976"
        )
        val indFields = ProtoWireCodec.decodeRawFields(CryptoUtils.decryptAesCbc(indLoginEnc))
        assertEquals("IND", String(indFields[26] as ByteArray))
        assertTrue(String(indFields[74] as ByteArray).contains("com.garena.game.ffi"))
        assertEquals("1.763c4ba554933976", String(indFields[107] as ByteArray))
    }

    @Test
    fun homorTeaCbcAndActiveSkillFrameMatchProtocol() {
        val key = ByteArray(16) { idx -> ((idx + 1) * 19).toByte() }
        val raw = GarenaPacketCodec.buildHomorSkillPayload(
            accountId = 19308563698L,
            skillId = GarenaPacketCodec.SKILL_HOMOR,
            tick = 7
        )
        val encoded = GarenaPacketCodec.homorTeaEncode(raw, key)
        assertTrue(encoded.size >= 16)
        assertEquals(0, encoded.size % 8)

        val decoded = GarenaPacketCodec.homorTeaDecode(encoded, key)
        assertArrayEquals(raw, decoded)

        val frame = GarenaPacketCodec.buildHomorSkillPacket(
            keyBytes = key,
            msgKey = 0x6E,
            orderId = 0x8001,
            accountId = 19308563698L,
            skillId = GarenaPacketCodec.SKILL_HOMOR,
            tick = 7
        )
        assertEquals(0x6E.toByte(), frame[0])
        assertEquals((GarenaPacketCodec.homorCrc7(frame, offset = 2) and 0x7F).toByte(), frame[1])

        val k = key[0].toInt() and 0xFF
        val kk = (k shl 8) or k
        val decodedCmd = ((frame[3].toInt() and 0xFF) or ((frame[4].toInt() and 0xFF) shl 8)) xor kk
        assertEquals(GarenaPacketCodec.CMD_USE_ACTIVE_SKILL, decodedCmd)

        val newbieRoles = GarenaPacketCodec.buildGiveNewbieRolesPayload()
        assertTrue(newbieRoles.isNotEmpty())
        assertEquals(0, newbieRoles.size % 16)

        val preset = GarenaPacketCodec.buildSelectPresetLoadoutPayload(GarenaPacketCodec.SKILL_HOMOR)
        val presetFields = ProtoWireCodec.decodeRawFields(CryptoUtils.decryptAesCbc(preset))
        assertEquals(1L, presetFields[11])
    }

    @Test
    fun bypassFlagsAndSubScriptsAreExtractedAccurately() {
        val sources = mapOf(
            "custom_bypass.py" to """
                import auto_deps
                from homor_rudp import init_homor_roles
                exec(open("br_engine.py").read())
                subprocess.run(["python", "guest_generator.py"])
                SAFE_PLAY_MODE = True
                BYPASS_TIMING_JITTER = True
                BYPASS_PACKET_JITTER = False
                BYPASS_HELLO_DELAY = True
                BYPASS_KA_JITTER = True
                ENABLE_HTTP_PING = True
                PING_URL = "https://custom.ping.example/Ping"
                ENABLE_HOMOR_SKILL = True
                SKILL_HOMOR = 5506
                ANTI_AFK_MIN_INTERVAL = 2.0
                ANTI_AFK_MAX_INTERVAL = 4.5
                COOKIE = "datadome=custom_test_cookie"
                USER_AGENT = "GarenaMSDK/4.0.44(Custom;Android 14;en;IND;app 1.134.21 2019121269;)"
            """.trimIndent()
        )
        val overrides = VaultScriptRuntime.parseOverridesFromSources(sources)
        assertTrue(overrides.safePlayMode)
        assertTrue(overrides.bypassTimingJitter)
        assertFalse(overrides.bypassPacketJitter)
        assertTrue(overrides.bypassHelloDelay)
        assertTrue(overrides.bypassKaJitter)
        assertTrue(overrides.enableHttpPing)
        assertEquals("https://custom.ping.example/Ping", overrides.pingUrl)
        assertTrue(overrides.enableHomorSkill)
        assertEquals(5506, overrides.homorSkillId)
        assertEquals(2000L, overrides.antiAfkMinMs)
        assertEquals(4500L, overrides.antiAfkMaxMs)
        assertEquals("datadome=custom_test_cookie", overrides.customCookie)
        assertTrue(overrides.customUserAgent.contains("GarenaMSDK/4.0.44"))

        val refs = VaultScriptRuntime.extractReferencedVaultFiles(
            scriptContent = sources.getValue("custom_bypass.py"),
            availableFiles = listOf("auto_deps.py", "homor_rudp.py", "br_engine.py", "guest_generator.py", "custom_bypass.py"),
            selfFileName = "custom_bypass.py"
        )
        assertEquals(listOf("auto_deps.py", "homor_rudp.py", "br_engine.py", "guest_generator.py"), refs)
    }

    @Test
    fun adminHashVerificationWorksCleanly() {
        val candidate = "admin-1298".trim().uppercase()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(("sr_termhost_admin_vault_salt_9f3a::$candidate").toByteArray(java.nio.charset.StandardCharsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        assertEquals("17406e2e6aab8ea48d87685023e3f5f9c5209f25fab3bf3ceefd0ec7bcf9fa1f", hex)
    }

    @Test
    fun gsonRtdbModelsAndTypeTokenRoundTripWorksCleanly() {
        val gson = RealtimeVaultSyncRepository.createConfiguredGson()
        val listType = object : TypeToken<List<String>>() {}.type
        val devicesJson = gson.toJson(listOf("android-dev1", "android-dev2"), listType)
        val parsedDevices: List<String> = gson.fromJson(devicesJson, listType)
        assertEquals(listOf("android-dev1", "android-dev2"), parsedDevices)

        val licenseDto = RtdbEncryptedLicense(
            keyCode = "SR-ABCD-1234-EFGH-5678",
            maxDevices = 5,
            durationMinutes = 1440L,
            createdAtMs = 1712000000L,
            firstActivatedAtMs = 1712000500L,
            expiresAtMs = 1712086900L,
            boundDevicesEnc = "enc1:mockCipherPayload",
            revoked = false,
            noteEnc = "enc1:mockNote",
            updatedAtMs = 1712000600L
        )
        val licenseJson = gson.toJson(licenseDto)
        val restoredLicense = gson.fromJson(licenseJson, RtdbEncryptedLicense::class.java)
        assertEquals(licenseDto, restoredLicense)

        val vaultDto = RtdbEncryptedVaultModule(
            slotId = "v_1234567890abcdef",
            encryptedName = "enc1:name",
            encryptedPayload = "enc1:payload",
            sizeBytes = 1024,
            deleted = false,
            updatedAtMs = 1712000700L
        )
        val restoredVault = gson.fromJson(gson.toJson(vaultDto), RtdbEncryptedVaultModule::class.java)
        assertEquals(vaultDto, restoredVault)
    }

    @Test
    fun adminControlPolicyEncryptsTokensAndRoundTripsCleanly() {
        val gson = RealtimeVaultSyncRepository.createConfiguredGson()
        val policy = AdminControlPolicy(
            vipOnlyMode = false,
            terminalInputLock = true,
            pauseRuntimeLaunches = true,
            maintenanceEnabled = true,
            forceUpdateGate = true,
            minVersionCode = 5,
            userPanelAiAssistant = true,
            encryptionEnabled = true,
            autoInstallRequirements = true,
            telegramBotUsername = "FFLIKESR_BOT",
            telegramBotRunning = true,
            multiDeviceFailover = true,
            userAllowedDurationMinutes = 2880L,
            userMaxDevices = 3,
            userMaxKeysPerUser = 2,
            allowUserKeyReset = true,
            userMaxResetsPerKey = 4,
            keyPrefix = "SR-GAMER",
            adminChatIds = listOf(8282279620L, 123456789L)
        )
            .withBotToken("123456:ABC-DEF-test-token")
            .withWebhookEndpoint("https://bot.example.com/api/telegram")

        assertTrue(policy.telegramBotTokenEnc.startsWith("enc1:"))
        assertFalse(policy.telegramBotTokenEnc.contains("ABC-DEF-test-token"))
        assertEquals("123456:ABC-DEF-test-token", policy.decodedBotToken())
        assertEquals("https://bot.example.com/api/telegram", policy.decodedWebhookEndpoint())

        val serialized = gson.toJson(policy)
        val restored = gson.fromJson(serialized, AdminControlPolicy::class.java)
        assertEquals(policy, restored)
        assertEquals("123456:ABC-DEF-test-token", restored.decodedBotToken())
        assertEquals(listOf(8282279620L, 123456789L), restored.adminChatIds)
    }

    @Test
    fun shieldIdDerivationIsDeterministicAndFormattedCorrectly() {
        val shieldA = LicenseManager.computeShieldId("android-abc12345")
        val shieldA2 = LicenseManager.computeShieldId("android-abc12345")
        val shieldB = LicenseManager.computeShieldId("android-xyz99999")
        assertEquals(shieldA, shieldA2)
        assertTrue(shieldA.matches(Regex("^SHIELD-[0-9A-F]{5}$")))
        assertTrue(shieldB.matches(Regex("^SHIELD-[0-9A-F]{5}$")))
        assertFalse(shieldA == shieldB)
        assertEquals("SHIELD-00000", LicenseManager.computeShieldId(""))
    }

    @Test
    fun telegramInlineKeyboardBuildsValidMarkupJson() {
        val markup = TelegramBotEngine.buildReplyMarkupJson(
            listOf(
                listOf(
                    TelegramInlineButton("⚡ Generate Key", callbackData = TelegramBotEngine.CB_GEN_KEY),
                    TelegramInlineButton("📢 Channel", url = "https://t.me/srgamer")
                )
            )
        )
        val kb = markup.getAsJsonArray("inline_keyboard")
        assertEquals(1, kb.size())
        val row = kb[0].asJsonArray
        assertEquals(2, row.size())
        assertEquals("⚡ Generate Key", row[0].asJsonObject.get("text").asString)
        assertEquals(TelegramBotEngine.CB_GEN_KEY, row[0].asJsonObject.get("callback_data").asString)
        assertEquals("https://t.me/srgamer", row[1].asJsonObject.get("url").asString)
    }

    @Test
    fun devicePresenceBlockedAndFailoverDtosRoundTripViaGson() {
        val gson = RealtimeVaultSyncRepository.createConfiguredGson()
        val dev = DevicePresenceInfo(
            shieldId = "SHIELD-C3FF0",
            deviceId = "android-test",
            deviceModel = "Pixel 9",
            activeKeyCode = "SR-GAMER-8829AX",
            isVip = true,
            isOnline = true,
            lastSeenMs = 1712000900L
        )
        assertEquals(dev, gson.fromJson(gson.toJson(dev), DevicePresenceInfo::class.java))

        val blk = BlockedDeviceRecord(shieldId = "SHIELD-DEAD1", reason = "Violation", blockedAtMs = 1712000950L)
        assertEquals(blk, gson.fromJson(gson.toJson(blk), BlockedDeviceRecord::class.java))

        val alert = TamperAlertRecord(id = "alert_1", shieldId = "SHIELD-DEAD1", reason = "Invalid key", timestampMs = 1712000999L, read = false)
        assertEquals(alert, gson.fromJson(gson.toJson(alert), TamperAlertRecord::class.java))

        val lease = BotFailoverLease(leaderShieldId = "SHIELD-C3FF0", leaderModel = "Pixel 9", expiresAtMs = 1712005000L, updatedAtMs = 1712001000L)
        assertEquals(lease, gson.fromJson(gson.toJson(lease), BotFailoverLease::class.java))
    }
}
