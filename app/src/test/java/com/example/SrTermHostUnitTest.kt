package com.example

import com.example.data.local.LicenseManager
import com.example.data.local.SandboxConfig
import com.example.engine.CryptoUtils
import com.example.engine.GarenaPacketCodec
import com.example.engine.ProtoWireCodec
import com.example.engine.ProxyManager
import com.example.engine.VaultScriptRuntime
import com.example.engine.WorkspaceProvisioner
import com.example.security.VaultCipher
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
                NICK_PREFIX = "PRO_"
                PROXY = "103.152.112.162:8080"
                URL_MAJOR_LOGIN = "https://custom.login.example/MajorLogin"
                START_MATCH_INTERVAL = 2
            """.trimIndent()
        )
        val overrides = VaultScriptRuntime.parseOverridesFromSources(sources)
        assertEquals("OB56", overrides.releaseVersion)
        assertEquals("PRO", overrides.nickPrefix)
        assertTrue(overrides.customProxies.contains("103.152.112.162:8080"))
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
}
