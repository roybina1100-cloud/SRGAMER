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

data class DecodedUdpFrame(
    val kind: String,
    val layout: List<Int>,
    val headerLen: Int,
    val msgKey: Int,
    val cmd: Int,
    val flags: Int,
    val sendOption: Int,
    val orderId: Int?,
    val length: Int,
    val content: ByteArray,
    val crcOk: Boolean
)

/**
 * Binary protobuf, TCP frame, OICQ 16-round LE TEA-CBC + CRC7 (0x09) UDP frame, and Garena
 * endpoint packet codecs ported 1:1 from main.py, br_engine.py, and homor_rudp.py.
 */
object GarenaPacketCodec {

    private val random = SecureRandom()

    // Exact _MINI_COOKIE from main.py
    const val DATADOME_SHARED_COOKIE =
        "datadome=y23Z3X17pgkMHEt5zY8dqxC6BIf7WJMgC0RXNbqifHT7t9zajKe_hegFb1Ie9_7Jix" +
            "Xpz7FRGVodOn~mWPk_NrqIIhUOXDYqKOahzoRQcyEy77GWEMcdA9_MqPJeM5qv"

    // Exact _MINI_FIELD_22 from main.py
    val FIELD_22_GGRE_BYTES: ByteArray by lazy {
        CryptoUtils.hexToBytes(
            "4747524501010100620200001052aa0d669c6a368f08338060d2ee0690053af84a41edcd3558556ec10f24f4" +
                "6c93ac64ca41a16732c46a2cb071246a79b8929032f9e1b6f4ef331bd53cabf29b09b97349a46e9863c0314e" +
                "1a0d80819fef8aabf03876b3d037db354a7ccb5c1bce96411fb3753f6f50e44c69c4ed617fa30efb8ffc0517" +
                "ff2f636739be1f304d999cfd6fd48bf69454199794c3dc88f55a4bdbd66534d5a061359cdfd1fb680cd37918" +
                "df9fdb3cf7d80067b0a3506c90063cf62b2ccec11e23913a2fd7c4ef091331967bb518a5ad1e551146b90821" +
                "be800883abadde39d6c80a5d798611466c748f075481806c5842ce45e6bd4e3368ec08fe2ec41ceb880cd862" +
                "49eb71693f79f0bccf9e590c3fae12519fe08c7a1905d0927690109e0df28574bb14847225db1a59230e6662" +
                "ed7730e15ff9a6c815cb41b420edeada735a4b03e181037c37c2c850257311df2f07b0a56e759372cbd0268e" +
                "3f13a292ee4373e38ab5096e0342a5e0d7fec6da2bbc265d74baadd2b24ee4f74862f82c21d6694bac53f8ce" +
                "80312a30068a6276a641c19b11d0305c6fe2f531ac7de578b29f543697f5c73663e6f23aa15277b6122dcd4d" +
                "4171e38f9ac0b173f39c58416a16c5c1f4a35acd065ce78f449cf538a249339e763272d458e4ed86c976591a" +
                "9c066b3a37111e44091eb6b5a795249f3e5145db022a6055f2cc675936391312f688f89627845df222a91156" +
                "555225be36f9714a0ba50246d0f003bda3c9c1292ab73b4f79635ddd023218eda93a302d79e023404c143965" +
                "44a930b98ed54771aca7fec10d095587685b473e81a9619764fad9256529dcd6e911f4f4629612287d4ee3ec" +
                "5389f6ec4ec020b0e2aac017232a9197be9e46239ce690fe5d4872b2e98e651510c971667f3aca8b59f3e9d5" +
                "0e43"
        )
    }

    // Exact BR Ranked attestation constants from br_engine.py (lines 1380-1402 & 1259-1261)
    private const val BRR_14_1 =
        "088B823F5EADA61E020101000000000000130002001100014F7328B60F0000004676251400000000000000000000000000000000000000ff00000000cacfa16d"
    private const val JOIN_14_1 =
        "08FBA33B0522052002041B0222220007000C00010004000547E265AE1080779546762514110104076fa2e8770e748c3f6a68ed75000000ff08080500cacfa16d"

    private val BRR_14_3: ByteArray by lazy {
        CryptoUtils.hexToBytes(
            "7e585b531407064e5c060f5c545605510454060e0f565a0855000f5700035a530501545107070f061109074b7d5c47424e1e" +
                "061e091f1409034b0651787401576e46627e7d644e407464567f730e770f637c047f7f051506447b5a645670557f4279637f" +
                "76515773704f597657585a5b565764410b115e59594c1e647e1a714642094a606a66470644425348544360134b7f4e400f6f" +
                "7d705d426a1e410e0a150701447c7d404954417d7c43047e42537d64797c07467f780c5c6e0e797e0b140e4a460f66185362" +
                "65196d0f7241625c4453437e5d4e1d7819574e44790c14044b1d704a5c70461740565e78586c404f455a5a03070f634e0640" +
                "517f0a1b084b734f02707b5b4f79080300447a664575624c725b7d5552565b5c02051506004d060f475f4e737f7d5f0c6773" +
                "42414c7066536701705f70615d4c510f1b054b701a0652646507764e1d055e055f600257431957057013771c61070b150644" +
                "504e7f50407c6e770763610345696871036442551d4b4c007f74720b1404064e49710113505e4479517a405363634a434207" +
                "004e78014d5f784f700a15024a59444b5f7f5e5f5c774554435f1362705041547c6641190b6c6c4005"
        )
    }

    private val BRR_14_7: ByteArray by lazy {
        CryptoUtils.hexToBytes("1c07444b420505050507161c627f716373697b5f547150535453")
    }

    private const val BRR_14_11_B64 =
        "bbSQ68RnTqvPAtV2KyoVlUpGpMXJXdsTiFVIfJ+7BSOgmZQUjUvIfl0abSNF8A1HaobXTtLCKIlke271rUesYIqWs6tBxcqptWSE" +
            "Nyp+OpIiHEebgPPkp8mJfTKx7/xyTOd5+r5nUtDiWOsvk4x70kFRzYYsXslFyxgcs7i+Gd8pistEh4oIKBhK/pqObAPonP2MRfyk" +
            "XVlwr2aqYNWaiKvwg160yg5QMrxBhKPEktDUEREOLOOqTn7BgyPCchOSmO3O8665pTjHzZx4wKV+Hz7KcuPNqZMWBrsFwcw8/eAC" +
            "ZfvSWDZKhXivvchspGQatFjdQV83z+czsP+ALOPx2Rvf1Yw1LAp5PgOw2clCOQ9hOxyyv8mq4RDK1cJDGOT/L8xrv08eZpExjA7g" +
            "5P6uf0B8To3U8sKTKHevbdoRAC/lUfWL9PaS6jLp9cN9VLgpe1/xpLkc8dw9X4PpGswKOeeuR2Vm8oX15lhOWj3oLMfzgXssimHx" +
            "rAQrRG/nHre5Nn4cXhnA/MAG3SrDErspw+lquHeq4ZGjUpxo+fjKk2SymcYgAO2RW0IsyV9b9vJ5j771OZd2PJs05ThGtVgFA/hW" +
            "g/tAmYv5S0y4y52b1AOiaqtkmp6HNjguqYIaE90v5uOmlBOBeMwMD/Lb3mRs9vQRTZNxN3nsQ/2FZwMbt52n3pUNmSvfLyacmJ1n" +
            "Zy2LDTIXAbRXgk561x4="

    private val BRR_14_11: ByteArray by lazy {
        byteArrayOf(0x03) + BRR_14_11_B64.toByteArray(StandardCharsets.US_ASCII)
    }

    private val OB55_MAP_RESOURCES: List<Map<Int, Int>> = listOf(
        mapOf(1 to 3, 2 to 394),
        mapOf(1 to 4, 2 to 391),
        mapOf(1 to 5, 2 to 192),
        mapOf(1 to 29, 2 to 204),
        mapOf(1 to 22, 2 to 120),
        mapOf(1 to 14, 2 to 175),
        mapOf(1 to 21)
    )

    private val FIELD_102_MINI_BD: ByteArray by lazy {
        CryptoUtils.hexToBytes("4a00124f025c0f0231")
    }

    // Exact BR_HEX (StartMatch_pb2 serialized bytes) from br_engine.py line 1999
    private const val BR_HEX_RAW =
        "080112800a0a010110013a110a044944433110aa011a064555524f50453a100a044944433210311a064555524f5045" +
            "40014a0801090a0b1219202758016291090a80013038384638324246303241393637363730323031303130303030" +
            "30303030303030303031363030303130303135303030323232463937454545304630303030303034363736323531" +
            "3430303030303030303030303030303030303030303030303030303030303030303030303030306666303030303030" +
            "3030636163666131366410241afb02735d5e571400024a775d45414d1a041b1c001f11010449715f4243481a001e" +
            "1d071c1703004b1a4066785c524570735c51486775421b5c5a4c07504042685a63610816054e19025e7519600147" +
            "7c015165406370195f5547404e4550640103020f1304064863754268676c755f65576e40467e5f0a417a4701026d" +
            "675d6e73670b1108495a4c6a0b78470b740065645e525a057258425f584a447d4e6759440c11044e7c596d7f4b62" +
            "5f7d04055a47505c4e1d6b5b4107447d7201057d7f0f14084e430457674f7e517d72015172415d027473577c4d61" +
            "5f79535256780911030f4d5e027a797f614165067806505d53777750475e75064257076500460817014e741e7e50" +
            "78487e7a7c465e7669767153497064605a7376677773550d160148037e18675966787f4c42607a645f577e7b44" +
            "1b460776026b18685d0b110205490060020f70676175654674706671797f41067346677c4e06585e780f15074c57" +
            "047b40517075415f6364027259674b5b0166407f7340600407770a22047a5d5c52300b3a0a167305067162727516" +
            "134208312e3133302e3232480350015ae90403626253513635686e556f4e36416456324b796f566c636f47777648" +
            "4f624e56526c4d727073504b4f43654177616848494176795556497273743752737149734a7a786b324752526837" +
            "7a2f637664626d504f6a73552f79626d38547a4c69586d2f474351696d494b53486833447955726f39515152756c" +
            "34545350626d6d624b7949565937545671577059455372323646572f59624578507338514f706d317372785455736c" +
            "30796a434144444d4f34616a654b615753366361496c554b4963797a494e396d52516f715277687939797257476d" +
            "337a644345337a6a61436f492f5a585233656f65365a42647a64677654636b6b665733356e4d4c6a6a56507256" +
            "4b6433523172756174394e50514150724a5546627859696c4c5a3859707336654d5447666b6649793574666a526c" +
            "314d4648706b51774c6373374439656378566c41636f374e664f6d2b30654756466c443474447870677138553359" +
            "5973587645384842502f70666c767a737138316a32524f4d7857437556445442492f684735625462773166456e42" +
            "49725162762b636144775147696f74554e316d4c4b77734379456f4766706746614251457645672b736a764c4c78" +
            "704743334c304a5344532f74526169504354553344374e6249306547516651622f5a466f4c36455630775a324d6f" +
            "583932414c572f5049752f56634663584e70596b356f7966326151416a536971486a2f363276354843644f525551" +
            "303578754e6171795251625653704654303137655237675255636b4966366c6f447476342b514e4a4670766d7475" +
            "7077707774396a5a5974437a4b56743657726d6e36785837706658456251555434684f3758a201050803108703a2" +
            "01050804108103a20105080510c001a20105081d10cc01a2010408161078a20105080e10af01a201020815"

    /**
     * Exact MajorRegister payload from main.py (lines 3965-3968):
     * {1: name, 2: access_token, 3: open_id, 5: 102000007, 6: 4, 7: 1, 13: 1, 14: f14, 15: lang_reg, 16: 1, 22: _MINI_FIELD_22}
     */
    fun buildMajorRegisterPayload(
        nick: String,
        accessToken: String,
        openId: String,
        langCode: String,
        @Suppress("UNUSED_PARAMETER") gameVersion: String = "1.134.14"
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
                16 to 1,
                22 to FIELD_22_GGRE_BYTES
            )
        )
        return CryptoUtils.encryptAesCbc(proto)
    }

    /**
     * Returns pair of (majorLoginEncryptedPayload, getLoginDataEncryptedPayload)
     * matching main.py & br_engine.py (_build_real_login_fields) with per-account hardware profile diversity.
     */
    fun buildLoginAndDataPayloads(
        accessToken: String,
        openId: String,
        gameVersion: String,
        @Suppress("UNUSED_PARAMETER") langCode: String,
        region: String,
        clientIp: String,
        deviceId: String,
        deviceModel: String? = null,
        vercfgSign: String = "",
        deviceProfile: DeviceProfile? = null,
        serverTimeStrUtc: String? = null
    ): Pair<ByteArray, ByteArray> {
        val reg = region.uppercase().ifBlank { "BD" }
        val isIndia = reg == "IND" || reg == "IN"
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val nowStr = serverTimeStrUtc?.takeIf { it.isNotBlank() } ?: df.format(Date())

        val sw = deviceProfile?.let { maxOf(it.screenWidth, it.screenHeight) }
        val sh = deviceProfile?.let { minOf(it.screenWidth, it.screenHeight) }
        val resolvedModel = deviceProfile?.fullModelName?.takeIf { it.isNotBlank() }
            ?: deviceModel?.takeIf { it.isNotBlank() }
        val resolvedProc = deviceProfile?.processorDetails?.takeIf { it.isNotBlank() }
        val isArm64 = resolvedProc?.contains("ARM64", ignoreCase = true) ?: true

        val loginFields = if (isIndia) {
            linkedMapOf<Int, Any>(
                3 to nowStr,
                4 to "free fire",
                5 to 1,
                7 to gameVersion.ifBlank { "1.134.14" },
                8 to (deviceProfile?.systemSoftware?.takeIf { it.isNotBlank() }
                    ?: "Android OS 14 / API-34 (UP1A.231005.007/E156BXXS6AYD4)"),
                9 to "Handheld",
                10 to "airtel",
                11 to "CarrierDataNetwork",
                12 to (sw ?: 2340),
                13 to (sh ?: 1080),
                14 to (deviceProfile?.screenDpi?.takeIf { it.isNotBlank() } ?: "295"),
                15 to (resolvedProc ?: "ARM64 FP ASIMD AES | 2200 | 8"),
                16 to (deviceProfile?.memoryMb?.takeIf { it > 0 } ?: 5586),
                17 to (deviceProfile?.gpuRenderer?.takeIf { it.isNotBlank() } ?: "Mali-G57 MC2"),
                18 to (deviceProfile?.gpuVersion?.takeIf { it.isNotBlank() } ?: "OpenGL ES 3.2 v1.r38p1"),
                19 to deviceId,
                20 to clientIp,
                21 to "en",
                22 to openId,
                23 to "4",
                24 to "Handheld",
                25 to (resolvedModel ?: "samsung SM-A155F"),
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
                73 to if (isArm64) 3 else 2,
                74 to "/data/app/~~OlJmIW-Yzl-44x2WnJP4Nw==/com.garena.game.ffi-_eDk_pQQMiFk1YUeqwJBvQ==/lib/" +
                    if (isArm64) "arm64" else "arm",
                76 to 3,
                77 to "dd9d4c174e0472d34b7fd34bd5924bc9|/data/app/~~OlJmIW-Yzl-44x2WnJP4Nw==/com.garena.game.ffi-_eDk_pQQMiFk1YUeqwJBvQ==/base.apk",
                78 to 3,
                79 to if (isArm64) 2 else 1,
                81 to if (isArm64) "64" else "32",
                83 to "2019121269",
                85 to 3,
                86 to "OpenGLES2",
                87 to 8191,
                88 to 4,
                90 to "Coimbatore",
                91 to "TN",
                92 to 9570,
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
                107 to vercfgSign.ifBlank { "1.6168622e0868ddbd" }
            )
        } else {
            linkedMapOf<Int, Any>(
                3 to nowStr,
                4 to "free fire",
                5 to 1,
                7 to gameVersion.ifBlank { "1.132.21" },
                8 to (deviceProfile?.systemSoftware?.takeIf { it.isNotBlank() }
                    ?: "Android OS 15 / API-35 (HONORLGN-L42/9.0.0.226C636E10R2P2)"),
                9 to "Handheld",
                10 to "airtel",
                11 to "CarrierDataNetwork",
                12 to (sw ?: 1610),
                13 to (sh ?: 720),
                14 to (deviceProfile?.screenDpi?.takeIf { it.isNotBlank() } ?: "272"),
                15 to (resolvedProc ?: "ARM64 FP ASIMD AES | 5606 | 8"),
                16 to (deviceProfile?.memoryMb?.takeIf { it > 0 } ?: 7659),
                17 to (deviceProfile?.gpuRenderer?.takeIf { it.isNotBlank() } ?: "Adreno (TM) 610"),
                18 to (deviceProfile?.gpuVersion?.takeIf { it.isNotBlank() }
                    ?: "OpenGL ES 3.2 V@0615.98 (GIT@0c393b63cf, I94e2bd5684, 1746191168) (Date:05/02/25)"),
                19 to deviceId,
                20 to clientIp,
                21 to "en",
                22 to openId,
                23 to "8",
                24 to "Handheld",
                25 to (resolvedModel ?: "HONOR LGN-LX2"),
                26 to "BD",
                29 to accessToken,
                30 to 1,
                41 to "airtel",
                42 to "2G",
                57 to "7428b253defc164018c604a1ebbfebdf",
                60 to 105308,
                61 to 77339,
                62 to 2425,
                64 to 77467,
                65 to 105308,
                66 to 77467,
                67 to 105308,
                73 to if (isArm64) 2 else 1,
                74 to "/data/app/~~vedwAbbHwtiShSYZg7WYSg==/com.dts.freefireth-wUl0d9zHDdl9ByuesHW2xQ==/lib/" +
                    if (isArm64) "arm64" else "arm",
                76 to 1,
                77 to "b8e0cd5e295eee42f5860d3c86e483dd|/data/app/~~vedwAbbHwtiShSYZg7WYSg==/com.dts.freefireth-wUl0d9zHDdl9ByuesHW2xQ==/base.apk",
                78 to 3,
                79 to if (isArm64) 2 else 1,
                81 to if (isArm64) "64" else "32",
                83 to "2019121229",
                85 to 3,
                86 to "OpenGLES2",
                87 to 4095,
                88 to 8,
                90 to "Dhaka",
                91 to "C",
                92 to 8275,
                93 to "android",
                94 to "KqsHTykz1XBsfccARJSxYfdKw6dK6AInm/WiC1b9HlKGY07MKTY1Ox4IlqPSh0HL7zhh8rOXQaA5iQO8RQnaFYqWqVMogItwQCHAtpYtwIyhWJzQ",
                95 to 111207,
                96 to """{"cur_rate":[60,90,120],"support_etc2":false}""",
                97 to 1,
                99 to "4",
                100 to "4",
                102 to FIELD_102_MINI_BD,
                103 to 1,
                104 to 44246,
                105 to 1,
                106 to "https://dl-bs.ggpolarbear.com/live/ABHotUpdates/|https://core-bs.ggpolarbear.com/live/ABHotUpdates/|ac2c27398b1d5d95a4b6b6e04fa94066",
                107 to vercfgSign.ifBlank { "1.7808b26c4b1c200c" }
            )
        }

        val encMl = CryptoUtils.encryptAesCbc(ProtoWireCodec.encodeFields(loginFields))
        // main.py posts the exact enc_login to GetLoginData too
        return encMl to encMl
    }

    fun buildChooseRegionPayload(region: String): ByteArray =
        CryptoUtils.encryptAesCbc(ProtoWireCodec.encodeFields(mapOf(1 to region.uppercase())))

    fun buildChooseNewbieChoicePayload(): ByteArray =
        CryptoUtils.encryptAesCbc(ProtoWireCodec.encodeFields(mapOf(1 to 1, 2 to 1, 3 to 1)))

    fun buildRequestJoinClanPayload(clanId: Long): ByteArray {
        val raw = ProtoWireCodec.encodeVarint(0x08) + ProtoWireCodec.encodeVarint(clanId)
        return CryptoUtils.encryptAesCbc(raw)
    }

    /**
     * Exact HTTP /Ping payload from br_engine.py:send_ping (<QQ little-endian).
     */
    fun buildHttpPingPayload(accountId: Long, nowMs: Long = System.currentTimeMillis()): ByteArray {
        return ByteBuffer.allocate(16)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putLong(accountId)
            .putLong(nowMs)
            .array()
    }

    fun buildTcpStartupPacket(
        accountId: Long,
        jwtToken: String,
        serverTime: Long,
        key: ByteArray,
        iv: ByteArray,
        region: String,
        type: String = "OnLine"
    ): ByteArray {
        val reg = region.uppercase().ifBlank { "BD" }
        val isOnline = type.equals("OnLine", ignoreCase = true)
        val prefix = if (isOnline) {
            when (reg) {
                "BD", "ID" -> "7219"
                "IND", "IN" -> "7214"
                else -> "7215"
            }
        } else {
            when (reg) {
                "BD", "ID" -> "9219"
                "IND", "IN" -> "9214"
                else -> "9215"
            }
        }
        val uidHex = String.format(Locale.US, "%016x", accountId)
        val tsHex = String.format(Locale.US, "%08x", serverTime and 0xFFFFFFFFL)
        val safeKey = if (key.size == 16) key else CryptoUtils.AES_KEY
        val safeIv = if (iv.size == 16) iv else CryptoUtils.AES_IV
        val enc = CryptoUtils.encryptAesCbc(jwtToken.toByteArray(StandardCharsets.UTF_8), safeKey, safeIv)
        val encLenHex = String.format(Locale.US, "%08x", enc.size)
        val midPadding = if (isOnline) "00000000" else ""
        return CryptoUtils.hexToBytes("$prefix$uidHex$tsHex$midPadding$encLenHex") + enc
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

    fun createFramePacket(
        protoBytes: ByteArray,
        prefixHex: String,
        key: ByteArray = CryptoUtils.AES_KEY,
        iv: ByteArray = CryptoUtils.AES_IV
    ): ByteArray {
        val safeKey = if (key.size == 16) key else CryptoUtils.AES_KEY
        val safeIv = if (iv.size == 16) iv else CryptoUtils.AES_IV
        val enc = CryptoUtils.encryptAesCbc(protoBytes, safeKey, safeIv)
        var lenHex = Integer.toHexString(enc.size)
        if (lenHex.length % 2 != 0) lenHex = "0$lenHex"
        val padLen = (12 - prefixHex.length - lenHex.length).coerceAtLeast(0)
        return CryptoUtils.hexToBytes(prefixHex + "0".repeat(padLen) + lenHex) + enc
    }

    fun createTeamPacket(
        gameVersion: String,
        region: String,
        key: ByteArray = CryptoUtils.AES_KEY,
        iv: ByteArray = CryptoUtils.AES_IV
    ): ByteArray {
        val reg = region.uppercase().ifBlank { "BD" }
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
                24 to OB55_MAP_RESOURCES
            )
        )
        return createFramePacket(ProtoWireCodec.encodeFields(fields), brCmdPrefix(reg), key, iv)
    }

    /**
     * Exact invite_player_in_team from br_engine.py line 1250: {1: 2, 2: {1: target_uid, 2: reg, 4: 1}}
     */
    fun invitePlayerPacket(
        targetAccountId: Long,
        region: String,
        key: ByteArray = CryptoUtils.AES_KEY,
        iv: ByteArray = CryptoUtils.AES_IV
    ): ByteArray {
        val reg = region.uppercase().ifBlank { "BD" }
        val fields = mapOf(
            1 to 2,
            2 to mapOf(
                1 to targetAccountId,
                2 to reg,
                4 to 1
            )
        )
        return createFramePacket(ProtoWireCodec.encodeFields(fields), brCmdPrefix(reg), key, iv)
    }

    /**
     * Exact accept_team_invite / sr24_br_join_match from br_engine.py lines 1255-1267 & 1445-1456.
     */
    fun acceptTeamInvitePacket(
        leaderAccountId: Long,
        groupId: String,
        region: String,
        gameVersion: String = "1.132.21",
        key: ByteArray = CryptoUtils.AES_KEY,
        iv: ByteArray = CryptoUtils.AES_IV
    ): ByteArray {
        val reg = region.uppercase().ifBlank { "BD" }
        val fields = mapOf<Int, Any>(
            1 to 4,
            2 to mapOf<Int, Any>(
                1 to leaderAccountId,
                3 to leaderAccountId,
                4 to CryptoUtils.hexToBytes("0107090a0b120f19202729"),
                8 to 1,
                9 to mapOf<Int, Any>(
                    1 to JOIN_14_1,
                    2 to 235,
                    3 to mapOf(11 to 86, 14 to 80),
                    4 to "{Y\\R",
                    6 to 13,
                    7 to mapOf(2 to 4),
                    8 to gameVersion,
                    9 to 2,
                    10 to 1,
                    11 to "0362625351"
                ),
                10 to groupId,
                11 to mapOf(1 to "IDC3", 2 to 107, 3 to reg),
                13 to "en",
                16 to "374f5219",
                20 to mapOf(1 to 21),
                23 to "a_6534489873065906362",
                24 to "https://dl-sg-production.freefiremobile.com/",
                27 to mapOf(1 to 2, 2 to 4)
            )
        )
        return createFramePacket(ProtoWireCodec.encodeFields(fields), brCmdPrefix(reg), key, iv)
    }

    /**
     * Exact ready_for_game from br_engine.py line 1286: {1: 15, 2: {1: uid, 2: 1}}
     */
    fun readyForGamePacket(
        accountId: Long,
        region: String,
        key: ByteArray = CryptoUtils.AES_KEY,
        iv: ByteArray = CryptoUtils.AES_IV
    ): ByteArray {
        val reg = region.uppercase().ifBlank { "BD" }
        val fields = mapOf(
            1 to 15,
            2 to mapOf(
                1 to accountId,
                2 to 1
            )
        )
        return createFramePacket(ProtoWireCodec.encodeFields(fields), brCmdPrefix(reg), key, iv)
    }

    /**
     * Exact start_match_team from br_engine.py lines 1269-1284:
     * {1: 9, 2: {1: account_id, 3: mode, 4: 3, 7: {1: "IDC3", 2: 410, 3: reg}, 8: match_mode, 13: match_mode, 14: match_mode}}
     */
    fun startTeamMatchPacket(
        accountId: Long,
        region: String,
        key: ByteArray = CryptoUtils.AES_KEY,
        iv: ByteArray = CryptoUtils.AES_IV,
        mode: Int = 1,
        matchMode: Int = 1
    ): ByteArray {
        val reg = region.uppercase().ifBlank { "BD" }
        val fields = mapOf(
            1 to 9,
            2 to mapOf(
                1 to accountId,
                3 to mode,
                4 to 3,
                7 to mapOf(1 to "IDC3", 2 to 410, 3 to reg),
                8 to matchMode,
                13 to matchMode,
                14 to matchMode
            )
        )
        return createFramePacket(ProtoWireCodec.encodeFields(fields), brCmdPrefix(reg), key, iv)
    }

    /**
     * Patches StartUDPMatch.main (f2): repeated region_list (f7).region (f3) and client_version (f12).remote_version (f8)
     * matching br_engine.py:start_game_battle_royale lines 2031-2049 instead of sending hardcoded EUROPE / 1.130.22.
     */
    fun patchBrSearchProto(
        region: String,
        clientVersion: String = "1.134.14"
    ): ByteArray {
        val regBytes = region.uppercase().ifBlank { "BD" }.toByteArray(StandardCharsets.UTF_8)
        val verBytes = clientVersion.ifBlank { "1.134.14" }.toByteArray(StandardCharsets.UTF_8)
        val raw = CryptoUtils.hexToBytes(BR_HEX_RAW)
        return ProtoWireCodec.rewriteProtoWire(raw) { topField, topWt, topVal ->
            if (topField == 2 && topWt == 2) {
                ProtoWireCodec.rewriteProtoWire(topVal) { mainField, mainWt, mainVal ->
                    when {
                        mainField == 7 && mainWt == 2 -> {
                            ProtoWireCodec.rewriteProtoWire(mainVal) { rf, rwt, rval ->
                                if (rf == 3 && rwt == 2) regBytes else rval
                            }
                        }
                        mainField == 12 && mainWt == 2 -> {
                            // Inside client_version (f12): f8 is remote_version ("1.130.22")
                            val needle = byteArrayOf(0x42, 0x08) + "1.130.22".toByteArray(StandardCharsets.UTF_8)
                            val idx = findSubarray(mainVal, needle)
                            if (idx >= 0) {
                                val out = ByteArrayOutputStream()
                                out.write(mainVal, 0, idx)
                                out.write(0x42)
                                out.write(ProtoWireCodec.encodeVarint(verBytes.size.toLong()))
                                out.write(verBytes)
                                out.write(mainVal, idx + needle.size, mainVal.size - (idx + needle.size))
                                out.toByteArray()
                            } else {
                                mainVal
                            }
                        }
                        else -> mainVal
                    }
                }
            } else {
                topVal
            }
        }
    }

    private fun findSubarray(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    /**
     * Solo BR search matching br_engine.py start_game_battle_royale (031900 / 031400 / 031500 + patched BR_HEX).
     */
    fun buildBrSearchPacket(
        region: String,
        key: ByteArray = CryptoUtils.AES_KEY,
        iv: ByteArray = CryptoUtils.AES_IV,
        clientVersion: String = "1.134.14"
    ): ByteArray {
        val reg = region.uppercase().ifBlank { "BD" }
        val prefix = when (reg) {
            "BD", "ID" -> "031900"
            "IND", "IN" -> "031400"
            else -> "031500"
        }
        val proto = patchBrSearchProto(reg, clientVersion)
        return createFramePacket(proto, prefix, key, iv)
    }

    data class ParsedTeamInvite(
        val groupId: String?,
        val inviterUid: Long?,
        val teamCode: String?,
        val memberUids: Set<Long>
    )

    private fun isValidServerGroupId(value: String): Boolean {
        val s = value.trim()
        if (s.length !in 16..48) return false
        if (s.startsWith("a_") || s.startsWith("http") || s.startsWith("OB") ||
            s.startsWith("IDC") || s.startsWith("com.")
        ) {
            return false
        }
        return s.all { it in ' '..'~' }
    }

    /**
     * Extracts real server-assigned group_id, inviter UID, team_code, and confirmed members
     * from incoming 05.. gateway frames matching br_engine.py:_parse_team_roster & _handle_team_invite.
     */
    fun parseTeamInviteFrame(
        frame: ByteArray,
        key: ByteArray = CryptoUtils.AES_KEY,
        iv: ByteArray = CryptoUtils.AES_IV
    ): ParsedTeamInvite? {
        if (frame.size < 8) return null
        val candidates = mutableListOf<ByteArray>()
        for (off in listOf(5, 6, 4, 3, 7, 8, 2, 0)) {
            if (off < frame.size) {
                val slice = frame.copyOfRange(off, frame.size)
                candidates += slice
                if (slice.size >= 16 && slice.size % 16 == 0) {
                    val dec = runCatching { CryptoUtils.decryptAesCbc(slice, key, iv) }.getOrNull()
                    if (dec != null && dec.isNotEmpty()) {
                        candidates += dec
                    }
                }
            }
        }
        var bestFields: Map<Int, List<Any>>? = null
        var bestScore = -1
        for (slice in candidates) {
            val cand = ProtoWireCodec.decodeRawFieldsMulti(slice)
            if (cand.isEmpty()) continue
            val bonus = (if (cand.containsKey(5)) 4 else 0) + (if (cand.containsKey(4)) 2 else 0)
            val score = cand.size + bonus
            if (score > bestScore) {
                bestScore = score
                bestFields = cand
            }
        }
        val root = bestFields ?: return null

        val members = linkedSetOf<Long>()
        var teamCode: String? = null
        var groupId: String? = null
        val uidCandidates = mutableListOf<Long>()

        fun inspectMap(map: Map<Int, List<Any>>, depth: Int) {
            if (depth > 3) return
            for ((_, vals) in map) {
                for (v in vals) {
                    when (v) {
                        is Long -> {
                            val s = v.toString()
                            if (s.length == 7 && teamCode == null) teamCode = s
                            if (s.length in 8..15) uidCandidates += v
                        }
                        is ByteArray -> {
                            val utf = v.toString(StandardCharsets.UTF_8).trim()
                            if (groupId == null && isValidServerGroupId(utf)) {
                                groupId = utf
                            } else if (teamCode == null && utf.length == 7 && utf.all { it.isDigit() }) {
                                teamCode = utf
                            } else if (utf.length in 8..15 && utf.all { it.isDigit() }) {
                                utf.toLongOrNull()?.let { uidCandidates += it }
                            }
                            if (v.size >= 4 && depth < 3) {
                                val sub = ProtoWireCodec.decodeRawFieldsMulti(v)
                                if (sub.isNotEmpty()) inspectMap(sub, depth + 1)
                            }
                        }
                    }
                }
            }
        }

        inspectMap(root, 0)

        // Check standard roster paths (f5 -> f1/f6 -> f1 member uid, f11 team_code)
        root[5].orEmpty().filterIsInstance<ByteArray>().forEach { f5Bytes ->
            val mf = ProtoWireCodec.decodeRawFieldsMulti(f5Bytes)
            val objs = mutableListOf(mf)
            mf[1].orEmpty().filterIsInstance<ByteArray>().forEach { f1Bytes ->
                val subF1 = ProtoWireCodec.decodeRawFieldsMulti(f1Bytes)
                objs += subF1
                subF1[1].orEmpty().filterIsInstance<Long>().filter { it > 100_000L }.forEach { members += it }
            }
            objs.forEach { obj ->
                obj[6].orEmpty().filterIsInstance<ByteArray>().forEach { mBytes ->
                    val mm = ProtoWireCodec.decodeRawFieldsMulti(mBytes)
                    mm[1].orEmpty().filterIsInstance<Long>().firstOrNull { it > 100_000L }?.let { members += it }
                }
            }
        }

        val inviter = uidCandidates.firstOrNull { it.toString() != teamCode }
        if (groupId == null && teamCode == null && members.isEmpty()) return null
        return ParsedTeamInvite(
            groupId = groupId,
            inviterUid = inviter,
            teamCode = teamCode,
            memberUids = members
        )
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

    // ==================== UDP OICQ TEA-CBC (16-ROUND LE) + CRC7 (0x09) + MASKED LAYOUTS ====================

    const val CMD_USE_ACTIVE_SKILL = 248
    const val SKILL_HOMOR = 5506
    const val MSG_PLAYER_STATE_SYNC = 2001

    private const val HOMOR_TEA_DELTA = 0x9E3779B9L
    private const val HOMOR_TEA_ROUNDS = 16
    private const val MASK_32 = 0xFFFFFFFFL

    // Field sizes: 0=sendOption(1), 1=cmd(2), 2=orderId(2), 3=flags(1), 4=length(2)
    private val FIELD_SIZES = intArrayOf(1, 2, 2, 1, 2)

    private val CRC7_TABLE_09: IntArray by lazy {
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
            crc = CRC7_TABLE_09[((crc shl 1) xor (data[i].toInt() and 0xFF)) and 0xFF]
        }
        return crc and 0x7F
    }

    fun crc7(buf: ByteArray, offset: Int = 0): Int = homorCrc7(buf, offset)

    fun layoutsFromMask(mask: String): Pair<List<Int>, List<Int>> {
        val ru = mask.trim().mapNotNull { ch -> ch.digitToIntOrNull()?.takeIf { it in 0..4 } }
            .ifEmpty { listOf(3, 0, 1, 4, 2) }
        val nr = ru.filter { it != 2 }
        return ru to nr
    }

    fun encodeMaskedHeader(
        layout: List<Int>,
        sendOption: Int,
        cmd: Int,
        orderId: Int,
        flags: Int,
        length: Int,
        k: Int,
        v80: Int
    ): ByteArray {
        val out = ByteArrayOutputStream()
        for (code in layout) {
            val value = when (code) {
                0 -> sendOption
                1 -> cmd
                2 -> orderId
                3 -> flags
                4 -> length
                else -> 0
            }
            if (FIELD_SIZES[code] == 1) {
                out.write((value and 0xFF) xor k)
            } else {
                val masked = (value and 0xFFFF) xor v80
                out.write(masked and 0xFF)
                out.write((masked ushr 8) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    fun buildPacket(
        msgKey: Int,
        layout: List<Int>,
        sendOption: Int,
        cmd: Int,
        orderId: Int,
        flags: Int,
        content: ByteArray,
        udpKey: ByteArray,
        encrypted: Boolean = true
    ): ByteArray {
        val safeKey = if (udpKey.size == 16) udpKey else udpKey.copyOf(16)
        val k = safeKey[0].toInt() and 0xFF
        val v80 = ((k shl 8) or k) and 0xFFFF
        val body = if (encrypted) homorTeaEncode(content, safeKey) else content
        val hdr = encodeMaskedHeader(layout, sendOption, cmd, orderId, flags, body.size, k, v80)
        val pkt = ByteArray(2 + hdr.size + body.size)
        pkt[0] = (msgKey and 0xFF).toByte()
        pkt[1] = 0
        System.arraycopy(hdr, 0, pkt, 2, hdr.size)
        System.arraycopy(body, 0, pkt, 2 + hdr.size, body.size)
        pkt[1] = (homorCrc7(pkt, offset = 2) and 0x7F).toByte()
        return pkt
    }

    fun decodePacket(
        data: ByteArray,
        keyBytes: ByteArray,
        mask: String? = null
    ): DecodedUdpFrame? {
        if (data.size < 8 || keyBytes.size < 16) return null
        val safeKey = if (keyBytes.size == 16) keyBytes else keyBytes.copyOf(16)
        val k = safeKey[0].toInt() and 0xFF
        val v80 = ((k shl 8) or k) and 0xFFFF
        val crcOk = (data[1].toInt() and 0x7F) == homorCrc7(data, offset = 2)

        val candidatesLayouts: List<Pair<String, List<Int>>> = if (!mask.isNullOrBlank()) {
            val (ru, nr) = layoutsFromMask(mask)
            listOf("RUDP" to ru, "nonRUDP" to nr)
        } else {
            listOf(
                "RUDP" to listOf(3, 0, 1, 4, 2),
                "nonRUDP" to listOf(3, 0, 1, 4),
                "RUDP" to listOf(0, 1, 2, 3, 4),
                "nonRUDP" to listOf(0, 1, 3, 4)
            )
        }

        var best: DecodedUdpFrame? = null
        var bestScore = -1

        for ((kind, layout) in candidatesLayouts) {
            var off = 2
            var sendOption = 0
            var cmd = 0
            var orderId: Int? = null
            var flags = 0
            var bodyLen = 0
            var fit = true

            for (code in layout) {
                val sz = FIELD_SIZES[code]
                if (off + sz > data.size) {
                    fit = false
                    break
                }
                val v = if (sz == 1) {
                    (data[off].toInt() and 0xFF) xor k
                } else {
                    (((data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)) xor v80) and 0xFFFF
                }
                when (code) {
                    0 -> sendOption = v
                    1 -> cmd = v
                    2 -> orderId = v
                    3 -> flags = v
                    4 -> bodyLen = v
                }
                off += sz
            }
            if (!fit || flags > 7 || sendOption > 7) continue

            val ackExt = if ((flags and 4) != 0) {
                if (off + 3 > data.size) continue
                3 + ((data[off + 2].toInt() and 0xFF) xor k)
            } else {
                0
            }
            val hdrLen = off + ackExt
            if (hdrLen + bodyLen != data.size) continue

            val body = data.copyOfRange(hdrLen, hdrLen + bodyLen)
            val content: ByteArray = if ((flags and 1) != 0) {
                homorTeaDecode(body, safeKey) ?: continue
            } else {
                body
            }

            val score = (if (crcOk) 1 else 0) + 1
            if (score > bestScore) {
                bestScore = score
                best = DecodedUdpFrame(
                    kind = kind,
                    layout = layout,
                    headerLen = hdrLen,
                    msgKey = data[0].toInt() and 0xFF,
                    cmd = cmd,
                    flags = flags,
                    sendOption = sendOption,
                    orderId = orderId,
                    length = bodyLen,
                    content = content,
                    crcOk = crcOk
                )
            }
        }
        return best
    }

    /**
     * Exact build_hello_packet from br_engine.py line 2169:
     * 0x63 + layout(ru) + TEA_CBC( \x10\x00\x00\x00 + tag + zero-pad to 29B )
     */
    fun buildUdpHelloPacket(
        accountId: Long,
        udpKey: ByteArray,
        matchCode: String = "30142"
    ): ByteArray {
        val tag = "${accountId}_2585".toByteArray(StandardCharsets.UTF_8)
        val content = ByteArray(29)
        content[0] = 0x10
        val copyLen = minOf(tag.size, 25)
        System.arraycopy(tag, 0, content, 4, copyLen)
        val (ru, _) = layoutsFromMask(matchCode)
        return buildPacket(
            msgKey = 0x63,
            layout = ru,
            sendOption = 1,
            cmd = 1,
            orderId = 0,
            flags = 1,
            content = content,
            udpKey = udpKey,
            encrypted = true
        )
    }

    /**
     * Exact keepalive_ping (cmd=3, unencrypted, nr layout) from br_engine.py line 2215.
     */
    fun buildUdpPingPacket(
        udpKey: ByteArray,
        matchCode: String = "30142",
        msgKey: Int = 0x6D,
        counterMs: Long = (System.currentTimeMillis() and 0xFFFFFFFFL)
    ): ByteArray {
        val (_, nr) = layoutsFromMask(matchCode)
        val payload = ByteBuffer.allocate(6)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(counterMs.toInt())
            .putShort(0)
            .array()
        return buildPacket(
            msgKey = msgKey,
            layout = nr,
            sendOption = 0,
            cmd = 3,
            orderId = 0,
            flags = 0,
            content = payload,
            udpKey = udpKey,
            encrypted = false
        )
    }

    fun buildUdpAckPacket(
        udpKey: ByteArray,
        matchCode: String = "30142",
        content: ByteArray = byteArrayOf(0x01, 0x00),
        msgKey: Int = 0x68
    ): ByteArray {
        val (_, nr) = layoutsFromMask(matchCode)
        return buildPacket(
            msgKey = msgKey,
            layout = nr,
            sendOption = 0,
            cmd = 2,
            orderId = 0,
            flags = 1,
            content = content,
            udpKey = udpKey,
            encrypted = true
        )
    }

    /**
     * Exact build_match_startup_packets (thunder cmd=447 & sharma cmd=448) from br_engine.py lines 2289-2331.
     */
    fun buildMatchStartupPackets(
        token: String,
        udpKeyBytes: ByteArray,
        matchCode: String,
        accountId: Long,
        blockVal: Long,
        serverIpPort: String = "",
        region: String = "BD",
        clientVersion: String = "1.132.21",
        clientVersionCode: String = "2019121229",
        accessToken: String = "",
        modeId: Int = 1,
        mapId: Int = 1
    ): Pair<ByteArray, ByteArray> {
        val cleanTok = token.trim()
        val thunderJwt = if (cleanTok.length > 660) cleanTok.substring(0, 660) else cleanTok
        val sharmaJwt = if (cleanTok.length > 660) cleanTok.substring(660) else ""
        val eth = thunderJwt.toByteArray(StandardCharsets.UTF_8)
        val esh = sharmaJwt.toByteArray(StandardCharsets.UTF_8)
        val garena420 = hasSsanZig(eth.size.toLong()) + eth

        val reg = region.uppercase().ifBlank { "BD" }
        val launchTicks = ((System.currentTimeMillis() - 45_000L) * 10_000L) + 621355968000000000L
        val csoverseaBlock = CryptoUtils.hexToBytes(
            "ca0163736f7665727365612e7374726f6e67686f6c642e66726565666972656d6f62696c652e636f6d" +
                "3b302e302e302e303b33342e3132362e37362e34353b33342e38372e3137372e31343b33342e38372e" +
                "3137302e3233303b33352e3138352e3138332e35370000000000000100000000000000000000000001" +
                "00000000000100000000030200"
        ) + hasSsanZig(launchTicks) + byteArrayOf(0x02, 0x00)

        val midOut = ByteArrayOutputStream()
        midOut.write(CryptoUtils.hexToBytes("0000000001010101030101"))
        val regBytes = reg.toByteArray(StandardCharsets.UTF_8)
        midOut.write(hasSsanZig(regBytes.size.toLong()))
        midOut.write(regBytes)
        midOut.write(CryptoUtils.hexToBytes("0001030001000004"))
        val cvBytes = clientVersion.toByteArray(StandardCharsets.UTF_8)
        midOut.write(hasSsanZig(cvBytes.size.toLong()))
        midOut.write(cvBytes)
        val cvcBytes = clientVersionCode.toByteArray(StandardCharsets.UTF_8)
        midOut.write(hasSsanZig(cvcBytes.size.toLong()))
        midOut.write(cvcBytes)
        midOut.write(csoverseaBlock)
        val cleanIp = serverIpPort.substringBefore(":").ifBlank { "0.0.0.0" }.toByteArray(StandardCharsets.UTF_8)
        midOut.write(hasSsanZig(cleanIp.size.toLong()))
        midOut.write(cleanIp)
        if (accessToken.isNotBlank()) {
            val cleanAcc = accessToken.trim().toByteArray(StandardCharsets.UTF_8)
            midOut.write(hasSsanZig(cleanAcc.size.toLong()))
            midOut.write(cleanAcc)
        }
        midOut.write(hasSsanZig(esh.size.toLong()))
        midOut.write(esh)

        val tgOut = ByteArrayOutputStream()
        tgOut.write(ProtoWireCodec.encodeVarint(accountId))
        tgOut.write(ProtoWireCodec.encodeVarint(blockVal))
        tgOut.write(ProtoWireCodec.encodeVarint(1L))
        tgOut.write(ProtoWireCodec.encodeVarint(modeId.toLong()))
        tgOut.write(ProtoWireCodec.encodeVarint(blockVal))
        tgOut.write(ProtoWireCodec.encodeVarint(mapId.toLong()))
        tgOut.write(midOut.toByteArray())

        val (ru, _) = layoutsFromMask(matchCode)
        val thunder = buildPacket(0x5E, ru, 2, 447, 0, 1, garena420, udpKeyBytes, encrypted = true)
        val sharma = buildPacket(0x5A, ru, 2, 448, 1, 1, tgOut.toByteArray(), udpKeyBytes, encrypted = true)
        return thunder to sharma
    }

    fun hasSsanZig(n: Long): ByteArray = ProtoWireCodec.encodeVarint((n shl 1))

    fun zigzagEncodeSigned(n: Long): ByteArray =
        ProtoWireCodec.encodeVarint((n shl 1) xor (n shr 63))

    fun zigzagDecodeSigned(z: Long): Long = (z ushr 1) xor -(z and 1L)

    fun readVarints(buf: ByteArray): List<Long> {
        val out = mutableListOf<Long>()
        var off = 0
        while (off < buf.size) {
            var r = 0L
            var s = 0
            while (off < buf.size && s < 64) {
                val b = buf[off++].toInt() and 0xFF
                r = r or ((b.toLong() and 0x7FL) shl s)
                if ((b and 0x80) == 0) break
                s += 7
            }
            out += r
        }
        return out
    }

    /**
     * Exact cmd 2000 phase tick packet from br_engine.py lines 2621-2647.
     */
    fun buildPhaseTick2000Packet(
        udpKey: ByteArray,
        matchCode: String,
        msgKey: Int,
        tickVal: Long,
        ackOrder: Int? = null
    ): ByteArray {
        val safeKey = if (udpKey.size == 16) udpKey else udpKey.copyOf(16)
        val (_, nr) = layoutsFromMask(matchCode)
        val body = ProtoWireCodec.encodeVarint(tickVal)
        val k = safeKey[0].toInt() and 0xFF
        val v80 = ((k shl 8) or k) and 0xFFFF
        val flags = if (ackOrder != null) 4 else 0
        val hdr = encodeMaskedHeader(nr, 0, 2000, 0, flags, body.size, k, v80)
        val out = ByteArrayOutputStream()
        out.write(msgKey and 0xFF)
        out.write(0)
        out.write(hdr)
        if (ackOrder != null) {
            val a = (ackOrder and 0xFFFF) xor v80
            out.write(a and 0xFF)
            out.write((a ushr 8) and 0xFF)
            out.write(k)
        }
        out.write(body)
        val pkt = out.toByteArray()
        pkt[1] = (homorCrc7(pkt, offset = 2) and 0x7F).toByte()
        return pkt
    }

    /**
     * Exact cmd 2001 player state sync packet from br_engine.py lines 2591-2620.
     */
    fun buildPlayerStateSync2001Packet(
        udpKey: ByteArray,
        matchCode: String,
        msgKey: Int,
        slot: Int,
        pos: Triple<Long, Long, Long>,
        stick: Triple<Long, Long, Long>,
        moveInput: Pair<Long, Long>,
        vel: Triple<Long, Long, Long>,
        physxState: Int,
        physxPose: Int,
        facing: Triple<Float, Float, Float>,
        netTick: Int,
        counterMs: Long,
        ackOrder: Int? = null
    ): ByteArray {
        val safeKey = if (udpKey.size == 16) udpKey else udpKey.copyOf(16)
        val bodyOut = ByteArrayOutputStream()
        bodyOut.write(ProtoWireCodec.encodeVarint(((5L shl 24) or slot.toLong())))
        for (v in listOf(
            pos.first, pos.second, pos.third,
            stick.first, stick.second, stick.third,
            moveInput.first, moveInput.second,
            vel.first, vel.second, vel.third
        )) {
            bodyOut.write(zigzagEncodeSigned(v))
        }
        bodyOut.write(ProtoWireCodec.encodeVarint(physxState.toLong()))
        bodyOut.write(ProtoWireCodec.encodeVarint(physxPose.toLong()))
        for (f in listOf(facing.first, facing.second, facing.third)) {
            val bits = java.lang.Float.floatToIntBits(if (f == -0.0f) 0.0f else f).toLong() and 0xFFFFFFFFL
            bodyOut.write(ProtoWireCodec.encodeVarint(bits))
        }
        bodyOut.write(0)
        bodyOut.write(0)
        bodyOut.write(ProtoWireCodec.encodeVarint(netTick.toLong()))
        bodyOut.write(0)
        bodyOut.write(0)
        bodyOut.write(0)
        bodyOut.write(ProtoWireCodec.encodeVarint(counterMs))
        val body = bodyOut.toByteArray()

        val k = safeKey[0].toInt() and 0xFF
        val v80 = ((k shl 8) or k) and 0xFFFF
        val flags = if (ackOrder != null) 4 else 0
        val (_, nr) = layoutsFromMask(matchCode)
        val hdr = encodeMaskedHeader(nr, 0, MSG_PLAYER_STATE_SYNC, 0, flags, body.size, k, v80)

        val pktOut = ByteArrayOutputStream()
        pktOut.write(msgKey and 0xFF)
        pktOut.write(0)
        pktOut.write(hdr)
        if (ackOrder != null) {
            val a = (ackOrder and 0xFFFF) xor v80
            pktOut.write(a and 0xFF)
            pktOut.write((a ushr 8) and 0xFF)
            pktOut.write(k)
        }
        pktOut.write(body)
        val pkt = pktOut.toByteArray()
        pkt[1] = (homorCrc7(pkt, offset = 2) and 0x7F).toByte()
        return pkt
    }

    // ==================== HOMOR RUDP + OICQ TEA-CBC (homor_rudp.py & br_engine.py) ====================

    private val HOMOR_CRC7_TABLE get() = CRC7_TABLE_09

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
        tick: Int = 0,
        matchCode: String = "01234"
    ): ByteArray {
        val rawPayload = buildHomorSkillPayload(accountId, skillId, tick)
        val (ru, _) = layoutsFromMask(matchCode)
        return buildPacket(
            msgKey = msgKey,
            layout = ru,
            sendOption = 1,
            cmd = CMD_USE_ACTIVE_SKILL,
            orderId = orderId,
            flags = 1,
            content = rawPayload,
            udpKey = keyBytes,
            encrypted = true
        )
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

    val CLAIM_AVATAR_BYTES: ByteArray by lazy {
        CryptoUtils.hexToBytes("27D278C557914A29991290FC2DC8F6D2")
    }

    val CHOOSE_HEAD_PIC_BYTES: ByteArray by lazy {
        CryptoUtils.hexToBytes("9BB7A317CD235254FED71EC2EBA1E718")
    }

    fun buildUpdateSocialBioPayload(bioText: String): ByteArray {
        val fields = mapOf<Int, Any>(
            2 to 17,
            8 to bioText,
            9 to 1
        )
        return CryptoUtils.encryptAesCbc(ProtoWireCodec.encodeFields(fields))
    }
}
