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
    fun proxyManagerBuildsDirectClientWithNoProxy() {
        val manager = ProxyManager()
        val client = manager.buildDirectHttpClient()
        assertEquals(java.net.Proxy.NO_PROXY, client.proxy)
        assertEquals(java.net.Proxy.NO_PROXY, manager.buildHttpClient().proxy)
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
                URL_MAJOR_LOGIN = "https://custom.login.example/MajorLogin"
                START_MATCH_INTERVAL = 2
                _MINI_CLAN_JOIN_API = "https://custom-join.example/join"
            """.trimIndent()
        )
        val overrides = VaultScriptRuntime.parseOverridesFromSources(sources)
        assertEquals("OB56", overrides.releaseVersion)
        assertEquals("PRO", overrides.nickPrefix)
        assertEquals("IND", overrides.defaultRegionOverride)
        assertEquals(6, overrides.defaultBotCountOverride)
        assertEquals("3057112074", overrides.clanIdOverride)
        assertEquals("https://custom.login.example/MajorLogin", overrides.urlMajorLogin)
        assertEquals(2000L, overrides.startMatchIntervalMs)
        assertEquals("https://custom-join.example/join", overrides.clanJoinApiUrl)
    }

    @Test
    fun vaultScriptRuntimePrioritizesCustomBypassOverridesOverBundled() {
        val sources = mapOf(
            "br_engine.py" to """
                SAFE_PLAY_MODE = True
                SKILL_HOMOR = 5506
                ENABLE_AUTO_BANNER = True
                ENABLE_AUTO_BIO = True
            """.trimIndent(),
            "main.py" to """
                _MINI_COOKIE = "datadome=main_cookie"
                _MINI_SKILL_HOMOR = 5506
            """.trimIndent(),
            "custom_bypass.py" to """
                SAFE_PLAY_MODE = False
                _MINI_COOKIE = "datadome=custom_bypass_cookie"
                USER_AGENT = "GarenaMSDK/4.0.99(BypassDevice;Android 14;en;IND;app 1.134.21 2019121269;)"
                SKILL_HOMOR = 7708
                AUTO_BANNER = False
                _MINI_AUTO_BIO = False
            """.trimIndent()
        )
        val overrides = VaultScriptRuntime.parseOverridesFromSources(sources)
        assertFalse(overrides.safePlayMode)
        assertEquals("datadome=custom_bypass_cookie", overrides.customCookie)
        assertTrue(overrides.customUserAgent.contains("BypassDevice"))
        assertEquals(7708, overrides.homorSkillId)
        assertFalse(overrides.enableAutoBanner)
        assertFalse(overrides.enableAutoBio)
    }

    @Test
    fun packetCodecBuildsBannerAndBioPayloads() {
        assertTrue(GarenaPacketCodec.CLAIM_AVATAR_BYTES.isNotEmpty())
        assertTrue(GarenaPacketCodec.CHOOSE_HEAD_PIC_BYTES.isNotEmpty())
        val bioEnc = GarenaPacketCodec.buildUpdateSocialBioPayload("SR GAMER BOT")
        assertTrue(bioEnc.isNotEmpty())
        assertEquals(0, bioEnc.size % 16)
        val decoded = ProtoWireCodec.decodeRawFields(CryptoUtils.decryptAesCbc(bioEnc))
        assertEquals("SR GAMER BOT", String(decoded[8] as ByteArray))
    }

    @Test
    fun garenaPacketCodecBuildsTcpAndUdpFrames() {
        val regPayload = GarenaPacketCodec.buildMajorRegisterPayload(
            nick = "SR_TEST01",
            accessToken = "tok_123",
            openId = "00112233445566778899aabbccddeeff",
            langCode = "en",
            gameVersion = "1.134.14"
        )
        assertTrue(regPayload.isNotEmpty())
        assertTrue(regPayload.size % 16 == 0)
        val regDecoded = ProtoWireCodec.decodeRawFields(CryptoUtils.decryptAesCbc(regPayload))
        assertArrayEquals(GarenaPacketCodec.FIELD_22_GGRE_BYTES, regDecoded[22] as ByteArray)
        assertFalse(regDecoded.containsKey(20))
        assertFalse(regDecoded.containsKey(21))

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

        val chatStart = GarenaPacketCodec.buildTcpStartupPacket(
            accountId = 19308563698L,
            jwtToken = "jwt.header.sig",
            serverTime = 1712000000L,
            key = CryptoUtils.AES_KEY,
            iv = CryptoUtils.AES_IV,
            region = "BD",
            type = "ChaT"
        )
        assertEquals(0x92.toByte(), chatStart[0])
        assertEquals(0x19.toByte(), chatStart[1])

        val teamPkt = GarenaPacketCodec.createTeamPacket("1.134.14", "BD")
        assertEquals(0x05.toByte(), teamPkt[0])
        assertEquals(0x19.toByte(), teamPkt[1])

        val startTeamPkt = GarenaPacketCodec.startTeamMatchPacket(19308563698L, "IND")
        assertEquals(0x05.toByte(), startTeamPkt[0])
        assertEquals(0x14.toByte(), startTeamPkt[1])
        val startTeamDec = ProtoWireCodec.decodeRawFields(CryptoUtils.decryptAesCbc(startTeamPkt.copyOfRange(6, startTeamPkt.size)))
        val startInner = ProtoWireCodec.decodeRawFields(startTeamDec[2] as ByteArray)
        assertEquals(19308563698L, startInner[1])
        assertEquals(1L, startInner[3])
        assertEquals(3L, startInner[4])
        assertEquals(1L, startInner[8])
        assertEquals(1L, startInner[13])
        assertEquals(1L, startInner[14])

        val brSearch = GarenaPacketCodec.buildBrSearchPacket("BD", clientVersion = "1.134.14")
        assertEquals(0x03.toByte(), brSearch[0])
        assertEquals(0x19.toByte(), brSearch[1])
        val patchedRaw = CryptoUtils.decryptAesCbc(brSearch.copyOfRange(6, brSearch.size))
        val patchedUtf = patchedRaw.toString(java.nio.charset.StandardCharsets.UTF_8)
        assertFalse(patchedUtf.contains("EUROPE"))
        assertFalse(patchedUtf.contains("1.130.22"))
        assertTrue(patchedUtf.contains("BD"))
        assertTrue(patchedUtf.contains("1.134.14"))

        val fakeInviteProto = ProtoWireCodec.encodeFields(
            mapOf(
                4 to 1,
                5 to mapOf(
                    1 to 19308563698L,
                    6 to "srvgrp_9f8a7b6c5d4e3f2a10",
                    11 to "4829104"
                )
            )
        )
        val fakeInviteFrame = CryptoUtils.hexToBytes("051900000000") + fakeInviteProto
        val parsedInvite = GarenaPacketCodec.parseTeamInviteFrame(fakeInviteFrame)
        assertEquals("srvgrp_9f8a7b6c5d4e3f2a10", parsedInvite?.groupId)
        assertEquals(19308563698L, parsedInvite?.inviterUid)
        assertEquals("4829104", parsedInvite?.teamCode)

        val teaOut = GarenaPacketCodec.homorTeaEncode(ByteArray(16) { 0x41 }, CryptoUtils.AES_KEY)
        assertTrue(teaOut.size >= 16)
        assertEquals(0, teaOut.size % 8)

        val helloPkt = GarenaPacketCodec.buildUdpHelloPacket(19308563698L, CryptoUtils.AES_KEY, "30142")
        assertEquals(0x63.toByte(), helloPkt[0])
        val expectedCrc = (GarenaPacketCodec.homorCrc7(helloPkt, offset = 2) and 0x7F).toByte()
        assertEquals(expectedCrc, helloPkt[1])
        val decodedHello = GarenaPacketCodec.decodePacket(helloPkt, CryptoUtils.AES_KEY, "30142")
        assertTrue(decodedHello != null && decodedHello.crcOk && decodedHello.cmd == 1)

        val udpPing = GarenaPacketCodec.buildUdpPingPacket(CryptoUtils.AES_KEY, "30142")
        val decodedPing = GarenaPacketCodec.decodePacket(udpPing, CryptoUtils.AES_KEY, "30142")
        assertTrue(decodedPing != null && decodedPing.crcOk && decodedPing.cmd == 3)

        val homorMasked = GarenaPacketCodec.buildHomorSkillPacket(
            keyBytes = CryptoUtils.AES_KEY,
            msgKey = 0x6E,
            orderId = 0x8001,
            accountId = 19308563698L,
            matchCode = "30142"
        )
        val decodedHomor = GarenaPacketCodec.decodePacket(homorMasked, CryptoUtils.AES_KEY, "30142")
        assertTrue(decodedHomor != null && decodedHomor.crcOk && decodedHomor.cmd == GarenaPacketCodec.CMD_USE_ACTIVE_SKILL)

        val srSources = mapOf(
            "br_engine.py" to "GEN_NAME_PREFIX = \"sr24_\"\nSAFE_PLAY_MODE = True\n",
            "main.py" to "RELEASE_VERSION = \"OB55\"\n_MINI_SKILL_HOMOR = 5506\n"
        )
        assertEquals("SR", VaultScriptRuntime.parseOverridesFromSources(srSources).nickPrefix)

        val (thunder, sharma) = GarenaPacketCodec.buildMatchStartupPackets(
            token = "eyJhbGciOiJIUzI1NiJ9.payload.sig",
            udpKeyBytes = CryptoUtils.AES_KEY,
            matchCode = "30142",
            accountId = 19308563698L,
            blockVal = 123456L,
            serverIpPort = "127.0.0.1:10001",
            region = "BD"
        )
        val decThunder = GarenaPacketCodec.decodePacket(thunder, CryptoUtils.AES_KEY, "30142")
        val decSharma = GarenaPacketCodec.decodePacket(sharma, CryptoUtils.AES_KEY, "30142")
        assertTrue(decThunder != null && decThunder.crcOk && decThunder.cmd == 447)
        assertTrue(decSharma != null && decSharma.crcOk && decSharma.cmd == 448)

        val tick2000 = GarenaPacketCodec.buildPhaseTick2000Packet(CryptoUtils.AES_KEY, "30142", 0x6A, 42L)
        val dec2000 = GarenaPacketCodec.decodePacket(tick2000, CryptoUtils.AES_KEY, "30142")
        assertTrue(dec2000 != null && dec2000.crcOk && dec2000.cmd == 2000)

        val sync2001 = GarenaPacketCodec.buildPlayerStateSync2001Packet(
            udpKey = CryptoUtils.AES_KEY,
            matchCode = "30142",
            msgKey = 0x6B,
            slot = 1,
            pos = Triple(12000L, 1200L, 34000L),
            stick = Triple(100L, 0L, 0L),
            moveInput = 100L to 0L,
            vel = Triple(350L, 0L, 0L),
            physxState = 1,
            physxPose = 2,
            facing = Triple(1.0f, 0.0f, 0.0f),
            netTick = 45,
            counterMs = 1200L
        )
        val dec2001 = GarenaPacketCodec.decodePacket(sync2001, CryptoUtils.AES_KEY, "30142")
        assertTrue(dec2001 != null && dec2001.crcOk && dec2001.cmd == 2001)

        val httpPing = GarenaPacketCodec.buildHttpPingPayload(19308563698L, 1712000000L)
        assertEquals(16, httpPing.size)
    }

    @Test
    fun majorLoginBanDetectionIdentifiesBannedResponses() {
        val cleanProto = ProtoWireCodec.encodeFields(mapOf(1 to 19308563698L, 8 to ("eyJhbGciOi." + "a".repeat(48))))
        assertNull(ProtoWireCodec.detectMajorLoginBan(cleanProto))

        val bannedByCode = ProtoWireCodec.encodeFields(mapOf(1 to 0L, 2 to 8L))
        assertTrue(ProtoWireCodec.detectMajorLoginBan(bannedByCode)?.contains("status=8") == true)

        val bannedByText = "ERR: Account banned by protection bypass".toByteArray()
        assertTrue(ProtoWireCodec.detectMajorLoginBan(bannedByText)?.contains("protection bypass") == true)
    }

    @Test
    fun garenaLoginPayloadsMatchBdAndIndProfiles() {
        val (bdLoginEnc, bdDataEnc) = GarenaPacketCodec.buildLoginAndDataPayloads(
            accessToken = "acc_tok",
            openId = "open_id_bd",
            gameVersion = "1.134.14",
            langCode = "en",
            region = "BD",
            clientIp = "103.145.210.12",
            deviceId = "Google|bd-123",
            vercfgSign = "1.7808b26c4b1c200c"
        )
        val bdFields = ProtoWireCodec.decodeRawFields(CryptoUtils.decryptAesCbc(bdLoginEnc))
        assertEquals("BD", String(bdFields[26] as ByteArray))
        assertEquals("HONOR LGN-LX2", String(bdFields[25] as ByteArray))
        assertEquals(1610L, bdFields[12])
        assertEquals(720L, bdFields[13])
        assertEquals("1.7808b26c4b1c200c", String(bdFields[107] as ByteArray))
        assertArrayEquals(bdLoginEnc, bdDataEnc)

        val (indLoginEnc, _) = GarenaPacketCodec.buildLoginAndDataPayloads(
            accessToken = "acc_tok_in",
            openId = "open_id_in",
            gameVersion = "1.134.14",
            langCode = "en",
            region = "IND",
            clientIp = "103.212.144.20",
            deviceId = "Google|ind-123",
            vercfgSign = "1.6168622e0868ddbd"
        )
        val indFields = ProtoWireCodec.decodeRawFields(CryptoUtils.decryptAesCbc(indLoginEnc))
        assertEquals("IND", String(indFields[26] as ByteArray))
        assertEquals("samsung SM-A155F", String(indFields[25] as ByteArray))
        assertTrue(String(indFields[74] as ByteArray).contains("com.garena.game.ffi"))
        assertEquals("1.6168622e0868ddbd", String(indFields[107] as ByteArray))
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
