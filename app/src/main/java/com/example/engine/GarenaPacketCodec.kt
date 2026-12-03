package com.example.engine

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Binary protobuf, TCP frame, TEA-CBC + CRC7 UDP frame, and Garena endpoint packet codecs.
 * Ported directly from guest_generator.py, main.py, and br_engine.py.
 */
object GarenaPacketCodec {

    private val random = SecureRandom()

    const val DATADOME_SHARED_COOKIE =
        "datadome=nmP601L~4DvFBNemgIhE2d3Y~tR68_GHUaV8WhUdKLhjg74S_YsRWpOCnYL8cNtz" +
            "58Olr_SEm1GSttQImpJO1j15k2AGGY~bFDp0hfrk6p0Dv_JZSGXJUGhhY_QsQ~5H"

    val FIELD_22_GGRE_BYTES: ByteArray by lazy {
        CryptoUtils.hexToBytes(
            "47475245010101006d020000b260ee08e1f86b4c57f9c70f86bba26ed5d1436bcf52e142db3249d905eded757764991ca31a8373cdd26eab" +
                "91b80f3f1f6f262f4f10b895d7b6937ddba30a27197453890e9da49373f736c679b8254e2f8e1623e91084a5fdd5374fe478ff99e010834553fddeb" +
                "0bec4018d142e49df9bb236675b67e852f92a43586f7a7d4d0d7a197a1d4da32714dab4d069ad53214e2c33b3877420a12459738c4c619cbd815fa8" +
                "78bbd104776bb3e1ac7818d5397b04a666ac57f682763ff2df31bc2f846ddc7904f3dce1bda0c4b01f9698e9166f98c84f92640abe3f6317834a42e" +
                "5c12573b46842c1a6ea8fe6ca9c006dca48a2087e1f983dfb5692771e4a0b15b337ad669b1d08b40862b176bace5331b49a767375b1a8469012aa70" +
                "a67b55fe71b72478201d0b3ac7269c064c960361e92ee7ba8a42cc6b582bf9b965fb388fa9172ad44c4b073ac23c02080a6bcd106b691ffdf4c7cf7" +
                "1e42f2063fcf196e9bddc5e85be1fe5048eb1b31b460efbb46d76195eef9904c4cba326f2e17ff51fec17dd965aa06dadd4ab07d6966e4a7c38e8af" +
                "d66dfde56c872bb87516a8f7313c797e4d80e5ad4a5f7afad95c1e0449254adae052e71a3fb98399f93ab30848e0d23252dd45e6fd41bc5fa7303df" +
                "b846a8fd713a0032a0b0ae96dfba1bbe41d20abd8099e2cb7fccc329d25bd153029139ef05d090a5093ea557693c0a8d491395b8a23ca844b3887dd" +
                "5dfc29ac06f4b9be87883a793211b973465e2644c4f5de02b8ab01571401203fc2740423826858cc6da0194c195d27aac4ec4b9d23d506c1501d064" +
                "40aca3fc180926d75d4a004d3dff21eb4ea1e8c86e6c9627248eff953e1d192d5c8efc006a7e512388ef2ebdb72ee3ad42d719f28e8f994e12ebf4c" +
                "79f2ffe3abd7408ccd2236a7b89b2606247a732c10c4"
        )
    }

    private val BRR_14_1 =
        "08FBA33B0522052002041B0222220007000C00010004000547E265AE1080779546762514110104076fa2e8770e748c3f6a68ed75000000ff08080500cacfa16d"
    private val BRR_14_3 = CryptoUtils.hexToBytes("0107090a0b120f19202729")
    private val BRR_14_7 = CryptoUtils.hexToBytes("1002")
    private val BRR_14_11 = byteArrayOf(0x03) + "0362625351".toByteArray(StandardCharsets.US_ASCII)

    private val FIELD_102_BYTES = ProtoWireCodec.encodeFields(mapOf(8 to 3602980918476556118L))

    fun buildMajorRegisterPayload(
        nick: String,
        accessToken: String,
        openId: String,
        langCode: String,
        gameVersion: String
    ): ByteArray {
        val proto = ProtoWireCodec.encodeFields(
            mapOf(
                1 to nick,
                2 to accessToken,
                3 to openId,
                5 to 102000007,
                6 to 4,
                7 to 1,
                13 to 1,
                14 to CryptoUtils.encodeField14(openId),
                15 to langCode,
                16 to 2,
                20 to gameVersion,
                21 to 1,
                22 to FIELD_22_GGRE_BYTES
            )
        )
        return CryptoUtils.encryptAesCbc(proto)
    }

    /**
     * Returns pair of (majorLoginEncryptedPayload, getLoginDataEncryptedPayload)
     * matching live Garena BD/Global (_REAL_CLIENT_PROFILE) and IND (com.garena.game.ffi) profiles.
     */
    fun buildLoginAndDataPayloads(
        accessToken: String,
        openId: String,
        gameVersion: String,
        langCode: String,
        region: String,
        clientIp: String,
        deviceId: String,
        deviceModel: String? = null,
        vercfgSign: String = "1.ca0297f5195a4bdf"
    ): Pair<ByteArray, ByteArray> {
        val reg = region.uppercase().ifBlank { "BD" }
        val isIndia = reg == "IND" || reg == "IN"
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val nowStr = df.format(Date())

        val loginFields = if (isIndia) {
            linkedMapOf<Int, Any>(
                3 to nowStr,
                4 to "free fire",
                5 to 1,
                7 to gameVersion,
                8 to "Android OS 14 / API-34 (UP1A.231005.007/E156BXXS6AYD4)",
                9 to "Handheld",
                10 to "airtel",
                11 to "CarrierDataNetwork",
                12 to 2340,
                13 to 1080,
                14 to "295",
                15 to "ARM64 FP ASIMD AES | 2200 | 8",
                16 to 5586,
                17 to "Mali-G57 MC2",
                18 to "OpenGL ES 3.2 v1.r38p1",
                19 to deviceId,
                20 to clientIp,
                21 to "en",
                22 to openId,
                23 to "4",
                24 to "Handheld",
                25 to (deviceModel?.takeIf { it.isNotBlank() } ?: "samsung SM-A155F"),
                26 to "IND",
                29 to accessToken,
                30 to 1,
                41 to "airtel",
                42 to "4G",
                57 to "7428b253defc164018c604a1ebbfebdf",
                60 to 108009,
                61 to 3859,
                62 to 5023,
                64 to 3987,
                65 to 108009,
                66 to 3987,
                67 to 108009,
                70 to 4,
                73 to 3,
                74 to "/data/app/~~OlJmIW-Yzl-44x2WnJP4Nw==/com.garena.game.ffi-_eDk_pQQMiFk1YUeqwJBvQ==/lib/arm64",
                76 to 3,
                77 to "dd9d4c174e0472d34b7fd34bd5924bc9|/data/app/~~OlJmIW-Yzl-44x2WnJP4Nw==/com.garena.game.ffi-_eDk_pQQMiFk1YUeqwJBvQ==/base.apk",
                78 to 3,
                79 to 2,
                81 to "64",
                83 to "2019121269",
                85 to 3,
                86 to "OpenGLES2",
                87 to 8191,
                88 to 4,
                90 to "Coimbatore",
                91 to "TN",
                92 to (5000 + random.nextInt(4500)),
                93 to "android",
                94 to "KqsHT54jON6bxITmlrRyOrXWBqKqZ4BoqPzT/mhtriAfRt2dt7gC8pnAJfj11alcEUA5sD8BshSYQhxXT9RFmU6YzcI1FKK4MwxJcF4+kvelPD1H",
                95 to 111207,
                96 to """{"cur_rate":null,"support_etc2":false}""",
                97 to 1,
                99 to "4",
                100 to "4",
                104 to 11921,
                105 to 1,
                106 to "https://dl-tata.freefireind.in/live/ABHotUpdates/|https://core-tata.freefireind.in/live/ABHotUpdates/|dff941d41e6e3a9e76f05ed71fdc8d87",
                107 to vercfgSign.ifBlank { "1.763c4ba554933976" }
            )
        } else {
            linkedMapOf<Int, Any>(
                3 to nowStr,
                4 to "free fire",
                5 to 1,
                7 to gameVersion,
                8 to "Android OS 10 / API-29 (QQ3A.200805.001/135998ea76)",
                9 to "Handheld",
                11 to "WIFI",
                12 to 1666,
                13 to 750,
                14 to "400",
                15 to "ARM64 FP ASIMD AES | 2304 | 8",
                16 to 5602,
                17 to "Adreno (TM) 618",
                18 to "OpenGL ES 3.2 V@415.0 (GIT@29668c6, I386ada412e, 1599643163) (Date:09/09/20)",
                19 to deviceId,
                20 to clientIp,
                21 to langCode,
                22 to openId,
                23 to "4",
                24 to "Handheld",
                25 to (deviceModel?.takeIf { it.isNotBlank() } ?: "Xiaomi POCO X3"),
                29 to accessToken,
                30 to 1,
                42 to "WIFI",
                57 to "7428b253defc164018c604a1ebbfebdf",
                60 to 107339,
                61 to 98183,
                62 to 2477,
                63 to 673,
                64 to 98311,
                65 to 107339,
                66 to 98311,
                67 to 107339,
                73 to 2,
                74 to "/data/app/com.dts.freefireth-cXks8_q21Wm61sLpm1Mwkw==/lib/arm64",
                76 to 1,
                77 to "b8e0cd5e295eee42f5860d3c86e483dd|/data/app/com.dts.freefireth-cXks8_q21Wm61sLpm1Mwkw==/base.apk",
                78 to 3,
                79 to 2,
                81 to "64",
                83 to "2019121229",
                85 to 3,
                86 to "OpenGLES2",
                87 to 4095,
                88 to 4,
                90 to "Dhaka",
                91 to "A",
                92 to (5000 + random.nextInt(4000)),
                93 to "android",
                94 to "KqsHTwUcsotzm7T5wpHoa7zprR/0nb96MPMDflVhet3xaqMVtM9nR8cyff0bn0DL/AqN+M57YFwW+60+kUocBgoAwICMqslgRX9NHghmHqoVcF9O",
                95 to 111207,
                96 to """{"cur_rate":[50,30,60,90,120],"support_etc2":false}""",
                97 to 1,
                98 to 1,
                99 to "4",
                100 to "4",
                102 to FIELD_102_BYTES,
                104 to 25589,
                105 to 1,
                106 to "https://dl-bs.ggpolarbear.com/live/ABHotUpdates/|https://core-bs.ggpolarbear.com/live/ABHotUpdates/|a4332cb1c1a84e51dd77441e4856ed5a",
                107 to vercfgSign.ifBlank { "1.ca0297f5195a4bdf" }
            )
        }

        val getDataFields = linkedMapOf<Int, Any>().apply {
            putAll(loginFields)
            put(99, "0")
            put(103, 1)
        }

        val encMl = CryptoUtils.encryptAesCbc(ProtoWireCodec.encodeFields(loginFields))
        val encLd = CryptoUtils.encryptAesCbc(ProtoWireCodec.encodeFields(getDataFields))
        return encMl to encLd
    }

    fun buildChooseRegionPayload(region: String): ByteArray =
        CryptoUtils.encryptAesCbc(ProtoWireCodec.encodeFields(mapOf(1 to region.uppercase())))

    fun buildChooseNewbieChoicePayload(): ByteArray =
        CryptoUtils.encryptAesCbc(ProtoWireCodec.encodeFields(mapOf(1 to 1, 2 to 1, 3 to 1)))

    fun buildRequestJoinClanPayload(clanId: Long): ByteArray {
        val raw = ProtoWireCodec.encodeVarint(0x08) + ProtoWireCodec.encodeVarint(clanId)
        return CryptoUtils.encryptAesCbc(raw)
    }

    fun buildTcpStartupPacket(
        accountId: Long,
        jwtToken: String,
        serverTime: Long,
        key: ByteArray,
        iv: ByteArray,
        region: String
    ): ByteArray {
        val reg = region.uppercase()
        val prefix = when (reg) {
            "BD", "ID" -> "7219"
            "IND", "IN" -> "7214"
            else -> "7215"
        }
        val uidHex = String.format(Locale.US, "%016x", accountId)
        val tsHex = String.format(Locale.US, "%08x", serverTime and 0xFFFFFFFFL)
        val safeKey = if (key.size == 16) key else CryptoUtils.AES_KEY
        val safeIv = if (iv.size == 16) iv else CryptoUtils.AES_IV
        val enc = CryptoUtils.encryptAesCbc(jwtToken.toByteArray(StandardCharsets.UTF_8), safeKey, safeIv)
        val encLenHex = String.format(Locale.US, "%08x", enc.size)
        return CryptoUtils.hexToBytes("$prefix$uidHex$tsHex" + "00000000$encLenHex") + enc
    }

    fun keepAlivePacket(region: String): ByteArray {
        val hex = when (region.uppercase()) {
            "BD", "ID" -> "0219"
            "IND", "IN" -> "0214"
            else -> "0215"
        }
        return CryptoUtils.hexToBytes(hex)
    }

    private fun brCmdPrefix(region: String): String = when (region.uppercase()) {
        "IND", "IN" -> "0514"
        "BD", "ID" -> "0519"
        else -> "0515"
    }

    fun createFramePacket(protoBytes: ByteArray, prefixHex: String): ByteArray {
        val enc = CryptoUtils.encryptAesCbc(protoBytes)
        val lenHex = String.format(Locale.US, "%08x", enc.size)
        return CryptoUtils.hexToBytes(prefixHex + lenHex) + enc
    }

    fun createTeamPacket(gameVersion: String, region: String): ByteArray {
        val reg = region.uppercase()
        val fields = mapOf<Int, Any>(
            1 to 1,
            2 to mapOf<Int, Any>(
                2 to byteArrayOf(0x01),
                3 to 1,
                4 to 3,
                5 to "en",
                8 to listOf(
                    mapOf(1 to "IDC2", 3 to reg),
                    mapOf(1 to "IDC3", 3 to reg),
                    mapOf(1 to "IDC1", 3 to reg)
                ),
                9 to 2,
                10 to CryptoUtils.hexToBytes("01090a0b1219202729"),
                11 to 1,
                13 to 1,
                14 to mapOf<Int, Any>(
                    1 to BRR_14_1,
                    2 to 181,
                    3 to BRR_14_3,
                    4 to "vYY]",
                    6 to 12,
                    7 to BRR_14_7,
                    8 to gameVersion,
                    9 to 6,
                    10 to 1,
                    11 to BRR_14_11
                ),
                19 to 329,
                21 to CryptoUtils.hexToBytes("374f521955"),
                24 to listOf(
                    mapOf(1 to 3, 2 to 394),
                    mapOf(1 to 4, 2 to 391),
                    mapOf(1 to 5, 2 to 192),
                    mapOf(1 to 29, 2 to 204),
                    mapOf(1 to 22, 2 to 120),
                    mapOf(1 to 14, 2 to 175),
                    mapOf(1 to 21)
                )
            )
        )
        return createFramePacket(ProtoWireCodec.encodeFields(fields), brCmdPrefix(reg))
    }

    fun invitePlayerPacket(targetAccountId: Long, region: String): ByteArray {
        val reg = region.uppercase()
        val fields = mapOf(
            1 to 2,
            2 to mapOf(
                1 to targetAccountId,
                3 to mapOf(1 to "IDC1", 2 to 500, 3 to reg)
            )
        )
        return createFramePacket(ProtoWireCodec.encodeFields(fields), brCmdPrefix(reg))
    }

    fun acceptTeamInvitePacket(leaderAccountId: Long, groupId: String, region: String): ByteArray {
        val reg = region.uppercase()
        val fields = mapOf(
            1 to 3,
            2 to mapOf(
                1 to leaderAccountId,
                2 to groupId,
                3 to mapOf(1 to "IDC1", 2 to 500, 3 to reg)
            )
        )
        return createFramePacket(ProtoWireCodec.encodeFields(fields), brCmdPrefix(reg))
    }

    fun readyForGamePacket(accountId: Long, region: String): ByteArray {
        val reg = region.uppercase()
        val fields = mapOf(
            1 to 5,
            2 to mapOf(
                1 to accountId,
                2 to 1,
                3 to mapOf(1 to "IDC1", 2 to 500, 3 to reg)
            )
        )
        return createFramePacket(ProtoWireCodec.encodeFields(fields), brCmdPrefix(reg))
    }

    fun startTeamMatchPacket(accountId: Long, region: String): ByteArray {
        val reg = region.uppercase()
        val fields = mapOf(
            1 to 9,
            2 to mapOf(
                1 to accountId,
                7 to mapOf(1 to "IDC3", 2 to 410, 3 to reg)
            )
        )
        return createFramePacket(ProtoWireCodec.encodeFields(fields), brCmdPrefix(reg))
    }

    /**
     * Reads one framed response packet from Garena gateway TCP stream.
     */
    fun readNextGatewayFrame(input: InputStream, scratch: ByteArrayOutputStream): ByteArray {
        val buf = ByteArray(4096)
        while (true) {
            val cur = scratch.toByteArray()
            if (cur.size >= 5) {
                if (cur[1].toInt() == 0) {
                    val flen = ((cur[2].toInt() and 0xFF) shl 16) or
                        ((cur[3].toInt() and 0xFF) shl 8) or
                        (cur[4].toInt() and 0xFF)
                    val totalLen = 5 + flen
                    if (flen in 0..262144) {
                        if (cur.size >= totalLen) {
                            val frame = cur.copyOfRange(0, totalLen)
                            scratch.reset()
                            if (cur.size > totalLen) {
                                scratch.write(cur, totalLen, cur.size - totalLen)
                            }
                            return frame
                        }
                    } else {
                        scratch.reset()
                        return cur
                    }
                } else {
                    scratch.reset()
                    return cur
                }
            }
            val n = input.read(buf)
            if (n <= 0) return ByteArray(0)
            scratch.write(buf, 0, n)
        }
    }

    // ==================== UDP TEA-CBC + CRC7 MATCH FRAMES ====================

    private fun teaEncryptBlock(v0Init: Int, v1Init: Int, k: IntArray): Pair<Int, Int> {
        val delta = 0x9E3779B9.toInt()
        var sum = 0
        var v0 = v0Init
        var v1 = v1Init
        repeat(32) {
            sum += delta
            v0 += (((v1 shl 4) + k[0]) xor (v1 + sum) xor ((v1 ushr 5) + k[1]))
            v1 += (((v0 shl 4) + k[2]) xor (v0 + sum) xor ((v0 ushr 5) + k[3]))
        }
        return v0 to v1
    }

    fun teaCbcEncrypt(padded: ByteArray, keyBytes: ByteArray): ByteArray {
        val safeKey = ByteArray(16)
        System.arraycopy(keyBytes, 0, safeKey, 0, minOf(16, keyBytes.size))
        val keyBuf = ByteBuffer.wrap(safeKey).order(ByteOrder.BIG_ENDIAN)
        val k = intArrayOf(keyBuf.int, keyBuf.int, keyBuf.int, keyBuf.int)

        val out = ByteArrayOutputStream(padded.size)
        var iv0 = 0
        var iv1 = 0
        var i = 0
        while (i + 8 <= padded.size) {
            val blk = ByteBuffer.wrap(padded, i, 8).order(ByteOrder.BIG_ENDIAN)
            val v0 = blk.int xor iv0
            val v1 = blk.int xor iv1
            val (ev0, ev1) = teaEncryptBlock(v0, v1, k)
            ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putInt(ev0).putInt(ev1).array().also {
                out.write(it)
            }
            iv0 = ev0
            iv1 = ev1
            i += 8
        }
        return out.toByteArray()
    }

    fun crc7(buf: ByteArray, offset: Int = 0): Int {
        var crc = 0
        for (i in offset until buf.size) {
            crc = crc xor (buf[i].toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 1) != 0) (crc ushr 1) xor 0x8C else crc ushr 1
            }
        }
        return crc and 0x7F
    }

    fun buildSvFrame(
        msgKey: Int,
        cmd: Int,
        oid: Int?,
        flags: Int,
        content: ByteArray,
        udpKey: ByteArray,
        encrypted: Boolean = true
    ): ByteArray {
        val hdr = ByteArrayOutputStream()
        hdr.write(msgKey and 0xFF)
        hdr.write(0)
        hdr.write(cmd and 0xFF)
        hdr.write((cmd ushr 8) and 0xFF)
        if (oid != null) hdr.write(oid and 0xFF)
        hdr.write(flags and 0xFF)
        hdr.write(content.size and 0xFF)
        hdr.write((content.size ushr 8) and 0xFF)
        val raw = hdr.toByteArray() + content
        val padLen = (8 - (raw.size % 8)) % 8
        val padded = if (padLen > 0) raw + ByteArray(padLen) { padLen.toByte() } else raw
        val body = if (encrypted) teaCbcEncrypt(padded, udpKey) else padded

        val pkt = ByteArray(4 + body.size)
        pkt[0] = 0x5A
        pkt[1] = 0
        pkt[2] = (body.size and 0xFF).toByte()
        pkt[3] = ((body.size ushr 8) and 0xFF).toByte()
        System.arraycopy(body, 0, pkt, 4, body.size)
        pkt[1] = crc7(pkt, 2).toByte()
        return pkt
    }

    fun buildUdpHelloPacket(accountId: Long, udpKey: ByteArray): ByteArray {
        val text = "${accountId}_2585".toByteArray(StandardCharsets.UTF_8)
        return buildSvFrame(0x5B, 1, 0, 0, text, udpKey, encrypted = true)
    }

    fun buildUdpPingPacket(udpKey: ByteArray): ByteArray =
        buildSvFrame(0x6D, 1, 0, 0, byteArrayOf(0x01), udpKey, encrypted = true)

    fun buildUdpAntiAfkPacket(udpKey: ByteArray): ByteArray =
        buildSvFrame(0x68, 104, 0, 0, byteArrayOf(0x01, 0x00), udpKey, encrypted = true)

    // ==================== HOMOR RUDP (homor_rudp.py) ====================

    const val CMD_USE_ACTIVE_SKILL = 248
    const val SKILL_HOMOR = 5506

    private const val HOMOR_TEA_DELTA = 0x9E3779B9L
    private const val HOMOR_TEA_ROUNDS = 16
    private const val MASK_32 = 0xFFFFFFFFL

    private val HOMOR_CRC7_TABLE: IntArray by lazy {
        IntArray(256) { b ->
            var c = 0
            for (i in 0 until 8) {
                val top = ((c ushr 6) and 1) xor ((b ushr (7 - i)) and 1)
                c = (c shl 1) and 0x7F
                if (top != 0) c = c xor 0x09
            }
            c
        }
    }

    fun homorCrc7(data: ByteArray, offset: Int = 0): Int {
        var crc = 0
        for (i in offset until data.size) {
            crc = HOMOR_CRC7_TABLE[((crc shl 1) xor (data[i].toInt() and 0xFF)) and 0xFF]
        }
        return crc and 0x7F
    }

    private fun readU32LE(buf: ByteArray, offset: Int): Long {
        return ((buf[offset].toLong() and 0xFFL)) or
            ((buf[offset + 1].toLong() and 0xFFL) shl 8) or
            ((buf[offset + 2].toLong() and 0xFFL) shl 16) or
            ((buf[offset + 3].toLong() and 0xFFL) shl 24)
    }

    private fun writeU32LE(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = (value and 0xFFL).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
    }

    private fun homorTeaEncBlock(v0Init: Long, v1Init: Long, k: LongArray): Pair<Long, Long> {
        var s = 0L
        var v0 = v0Init and MASK_32
        var v1 = v1Init and MASK_32
        repeat(HOMOR_TEA_ROUNDS) {
            s = (s + HOMOR_TEA_DELTA) and MASK_32
            val t0 = (((v1 shl 4) + k[0]) and MASK_32) xor ((v1 + s) and MASK_32) xor (((v1 ushr 5) + k[1]) and MASK_32)
            v0 = (v0 + t0) and MASK_32
            val t1 = (((v0 shl 4) + k[2]) and MASK_32) xor ((v0 + s) and MASK_32) xor (((v0 ushr 5) + k[3]) and MASK_32)
            v1 = (v1 + t1) and MASK_32
        }
        return v0 to v1
    }

    private fun homorTeaDecBlock(v0Init: Long, v1Init: Long, k: LongArray): Pair<Long, Long> {
        var s = (HOMOR_TEA_DELTA * HOMOR_TEA_ROUNDS) and MASK_32
        var v0 = v0Init and MASK_32
        var v1 = v1Init and MASK_32
        repeat(HOMOR_TEA_ROUNDS) {
            val t1 = (((v0 shl 4) + k[2]) and MASK_32) xor ((v0 + s) and MASK_32) xor (((v0 ushr 5) + k[3]) and MASK_32)
            v1 = (v1 - t1) and MASK_32
            val t0 = (((v1 shl 4) + k[0]) and MASK_32) xor ((v1 + s) and MASK_32) xor (((v1 ushr 5) + k[1]) and MASK_32)
            v0 = (v0 - t0) and MASK_32
            s = (s - HOMOR_TEA_DELTA) and MASK_32
        }
        return v0 to v1
    }

    fun homorTeaEncode(payload: ByteArray, keyBytes: ByteArray): ByteArray {
        require(keyBytes.size == 16) { "homorTeaEncode requires a 16-byte key" }
        val padLen = (8 - ((payload.size + 10) % 8)) % 8
        val data = ByteArray(3 + padLen + payload.size + 7)
        data[0] = padLen.toByte()
        data[1] = 0
        data[2] = 0
        System.arraycopy(payload, 0, data, 3 + padLen, payload.size)

        val k = longArrayOf(
            readU32LE(keyBytes, 0),
            readU32LE(keyBytes, 4),
            readU32LE(keyBytes, 8),
            readU32LE(keyBytes, 12)
        )
        val out = ByteArray(data.size)
        val pi = ByteArray(8)
        val pc = ByteArray(8)
        val block = ByteArray(8)
        val enc = ByteArray(8)

        var i = 0
        while (i < data.size) {
            for (j in 0 until 8) {
                block[j] = ((data[i + j].toInt() and 0xFF) xor (pc[j].toInt() and 0xFF)).toByte()
            }
            val (e0, e1) = homorTeaEncBlock(readU32LE(block, 0), readU32LE(block, 4), k)
            writeU32LE(enc, 0, e0)
            writeU32LE(enc, 4, e1)
            for (j in 0 until 8) {
                out[i + j] = ((enc[j].toInt() and 0xFF) xor (pi[j].toInt() and 0xFF)).toByte()
            }
            System.arraycopy(block, 0, pi, 0, 8)
            System.arraycopy(out, i, pc, 0, 8)
            i += 8
        }
        return out
    }

    fun homorTeaDecode(data: ByteArray, keyBytes: ByteArray): ByteArray? {
        if (keyBytes.size != 16 || data.size < 8 || data.size % 8 != 0) return null
        val k = longArrayOf(
            readU32LE(keyBytes, 0),
            readU32LE(keyBytes, 4),
            readU32LE(keyBytes, 8),
            readU32LE(keyBytes, 12)
        )
        val out = ByteArray(data.size)
        val pi = ByteArray(8)
        val pc = ByteArray(8)
        val x = ByteArray(8)
        val dec = ByteArray(8)

        var i = 0
        while (i < data.size) {
            for (j in 0 until 8) {
                x[j] = ((data[i + j].toInt() and 0xFF) xor (pi[j].toInt() and 0xFF)).toByte()
            }
            val (d0, d1) = homorTeaDecBlock(readU32LE(x, 0), readU32LE(x, 4), k)
            writeU32LE(dec, 0, d0)
            writeU32LE(dec, 4, d1)
            for (j in 0 until 8) {
                out[i + j] = ((dec[j].toInt() and 0xFF) xor (pc[j].toInt() and 0xFF)).toByte()
            }
            System.arraycopy(data, i, pc, 0, 8)
            System.arraycopy(dec, 0, pi, 0, 8)
            i += 8
        }

        if (out.size < 10) return null
        for (j in 1..7) {
            if (out[out.size - j] != 0.toByte()) return null
        }
        val padLen = out[0].toInt() and 0x07
        val start = 3 + padLen
        val end = out.size - 7
        return if (start <= end) out.copyOfRange(start, end) else null
    }

    fun buildHomorSkillPayload(accountId: Long, skillId: Int = SKILL_HOMOR, tick: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ProtoWireCodec.encodeVarint(accountId.coerceAtLeast(0L)))
        out.write(ProtoWireCodec.encodeVarint(skillId.toLong().coerceAtLeast(0L)))
        out.write(ProtoWireCodec.encodeVarint(tick.toLong().coerceAtLeast(0L)))
        out.write(ByteArray(6))
        return out.toByteArray()
    }

    fun buildHomorSkillPacket(
        keyBytes: ByteArray,
        msgKey: Int,
        orderId: Int,
        accountId: Long,
        skillId: Int = SKILL_HOMOR,
        tick: Int = 0
    ): ByteArray {
        val rawPayload = buildHomorSkillPayload(accountId, skillId, tick)
        val encPayload = homorTeaEncode(rawPayload, keyBytes)
        val k = keyBytes[0].toInt() and 0xFF
        val kk = (k shl 8) or k
        val plen = encPayload.size

        val hdr = ByteArray(10)
        hdr[0] = (msgKey and 0xFF).toByte()
        hdr[1] = 0
        hdr[2] = (1 xor k).toByte() // sendOption = 1
        val cmdMasked = (CMD_USE_ACTIVE_SKILL xor kk) and 0xFFFF
        hdr[3] = (cmdMasked and 0xFF).toByte()
        hdr[4] = ((cmdMasked ushr 8) and 0xFF).toByte()
        val orderMasked = ((orderId and 0xFFFF) xor kk) and 0xFFFF
        hdr[5] = (orderMasked and 0xFF).toByte()
        hdr[6] = ((orderMasked ushr 8) and 0xFF).toByte()
        hdr[7] = (1 xor k).toByte() // flags = 1 (encrypted)
        val lenMasked = ((plen and 0xFFFF) xor kk) and 0xFFFF
        hdr[8] = (lenMasked and 0xFF).toByte()
        hdr[9] = ((lenMasked ushr 8) and 0xFF).toByte()

        val frame = ByteArray(hdr.size + encPayload.size)
        System.arraycopy(hdr, 0, frame, 0, hdr.size)
        System.arraycopy(encPayload, 0, frame, hdr.size, encPayload.size)
        frame[1] = (homorCrc7(frame, offset = 2) and 0x7F).toByte()
        return frame
    }

    fun buildGiveNewbieRolesPayload(): ByteArray =
        CryptoUtils.encryptAesCbc(ProtoWireCodec.encodeFields(mapOf(1 to 1)))

    fun buildSelectPresetLoadoutPayload(skillId: Int = SKILL_HOMOR): ByteArray {
        val fields = mapOf<Int, Any>(
            1 to mapOf(1 to 102000037),
            2 to mapOf(
                1 to 102000037,
                2 to 50462976,
                3 to 414929892933512066L,
                4 to 0
            ),
            6 to mapOf(
                1 to mapOf(
                    1 to 1,
                    2 to 102000037,
                    3 to mapOf(1 to 3, 2 to skillId),
                    6 to "PRESET 1",
                    7 to 1
                )
            ),
            11 to 1
        )
        return CryptoUtils.encryptAesCbc(ProtoWireCodec.encodeFields(fields))
    }
}
