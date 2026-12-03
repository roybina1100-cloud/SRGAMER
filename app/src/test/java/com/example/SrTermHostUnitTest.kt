package com.example

import com.example.data.local.LicenseManager
import com.example.data.local.SandboxConfig
import com.example.engine.CryptoUtils
import com.example.engine.ProtoWireCodec
import com.example.engine.ProxyManager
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
}
