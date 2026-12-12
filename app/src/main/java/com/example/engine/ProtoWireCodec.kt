package com.example.engine

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

data class MajorLoginParsed(
    val accountId: Long?,
    val jwt: String,
    val url: String?,
    val serverTime: Long? = null,
    val aesKeyBytes: ByteArray? = null,
    val aesIvBytes: ByteArray? = null
)

data class GetLoginDataParsed(
    val accountId: Long?,
    val nickname: String?,
    val level: Int?,
    val exp: Int?,
    val functionalAddr: String?,
    val informationalAddr: String?
)

object ProtoWireCodec {

    fun encodeVarint(value: Long): ByteArray {
        var v = value
        val out = ByteArrayOutputStream()
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write((v and 0x7FL).toInt())
                break
            } else {
                out.write(((v and 0x7FL) or 0x80L).toInt())
                v = v ushr 7
            }
        }
        return out.toByteArray()
    }

    @Suppress("UNCHECKED_CAST")
    fun encodeFields(fields: Map<Int, Any>): ByteArray {
        val out = ByteArrayOutputStream()
        for (fieldNum in fields.keys.sorted()) {
            val value = fields[fieldNum] ?: continue
            writeSingleField(out, fieldNum, value)
        }
        return out.toByteArray()
    }

    @Suppress("UNCHECKED_CAST")
    private fun writeSingleField(out: ByteArrayOutputStream, fieldNum: Int, value: Any) {
        when (value) {
            is Boolean -> {
                out.write(encodeVarint(((fieldNum.toLong()) shl 3) or 0L))
                out.write(encodeVarint(if (value) 1L else 0L))
            }
            is Int -> if (value >= 0) {
                out.write(encodeVarint(((fieldNum.toLong()) shl 3) or 0L))
                out.write(encodeVarint(value.toLong()))
            }
            is Long -> if (value >= 0L) {
                out.write(encodeVarint(((fieldNum.toLong()) shl 3) or 0L))
                out.write(encodeVarint(value))
            }
            is String -> {
                val bytes = value.toByteArray(StandardCharsets.UTF_8)
                out.write(encodeVarint(((fieldNum.toLong()) shl 3) or 2L))
                out.write(encodeVarint(bytes.size.toLong()))
                out.write(bytes)
            }
            is ByteArray -> {
                out.write(encodeVarint(((fieldNum.toLong()) shl 3) or 2L))
                out.write(encodeVarint(value.size.toLong()))
                out.write(value)
            }
            is Map<*, *> -> {
                val nested = encodeFields(value as Map<Int, Any>)
                out.write(encodeVarint(((fieldNum.toLong()) shl 3) or 2L))
                out.write(encodeVarint(nested.size.toLong()))
                out.write(nested)
            }
            is List<*> -> {
                for (item in value) {
                    if (item != null) {
                        writeSingleField(out, fieldNum, item)
                    }
                }
            }
        }
    }

    private fun decodeVarint(data: ByteArray, startOffset: Int): Pair<Long?, Int> {
        var result = 0L
        var shift = 0
        var offset = startOffset
        while (offset < data.size && shift < 64) {
            val b = data[offset++].toInt() and 0xFF
            result = result or ((b.toLong() and 0x7FL) shl shift)
            if ((b and 0x80) == 0) {
                return result to offset
            }
            shift += 7
        }
        return null to offset
    }

    fun decodeRawFields(data: ByteArray): Map<Int, Any> {
        val result = linkedMapOf<Int, Any>()
        var offset = 0
        while (offset < data.size) {
            val (header, nextOffset) = decodeVarint(data, offset)
            offset = nextOffset
            if (header == null || header <= 0L) break
            val fieldNum = (header ushr 3).toInt()
            if (fieldNum <= 0) break
            val wireType = (header and 0x7L).toInt()
            when (wireType) {
                0 -> {
                    val (v, afterVal) = decodeVarint(data, offset)
                    offset = afterVal
                    if (v != null) result[fieldNum] = v
                }
                2 -> {
                    val (len, afterLen) = decodeVarint(data, offset)
                    offset = afterLen
                    if (len == null || len < 0 || offset + len.toInt() > data.size) break
                    val slice = data.copyOfRange(offset, offset + len.toInt())
                    result[fieldNum] = slice
                    offset += len.toInt()
                }
                1 -> offset += 8
                5 -> offset += 4
                else -> break
            }
        }
        return result
    }

    fun decodeRawFieldsMulti(data: ByteArray): Map<Int, List<Any>> {
        val result = linkedMapOf<Int, MutableList<Any>>()
        var offset = 0
        while (offset < data.size) {
            val (header, nextOffset) = decodeVarint(data, offset)
            offset = nextOffset
            if (header == null || header <= 0L) break
            val fieldNum = (header ushr 3).toInt()
            if (fieldNum <= 0) break
            val wireType = (header and 0x7L).toInt()
            when (wireType) {
                0 -> {
                    val (v, afterVal) = decodeVarint(data, offset)
                    offset = afterVal
                    if (v != null) result.getOrPut(fieldNum) { mutableListOf() }.add(v)
                }
                2 -> {
                    val (len, afterLen) = decodeVarint(data, offset)
                    offset = afterLen
                    if (len == null || len < 0 || offset + len.toInt() > data.size) break
                    val slice = data.copyOfRange(offset, offset + len.toInt())
                    result.getOrPut(fieldNum) { mutableListOf() }.add(slice)
                    offset += len.toInt()
                }
                1 -> {
                    if (offset + 8 > data.size) break
                    result.getOrPut(fieldNum) { mutableListOf() }.add(data.copyOfRange(offset, offset + 8))
                    offset += 8
                }
                5 -> {
                    if (offset + 4 > data.size) break
                    result.getOrPut(fieldNum) { mutableListOf() }.add(data.copyOfRange(offset, offset + 4))
                    offset += 4
                }
                else -> break
            }
        }
        return result
    }

    fun rewriteProtoWire(
        data: ByteArray,
        transform: (fieldNum: Int, wireType: Int, valueBytes: ByteArray) -> ByteArray?
    ): ByteArray {
        val out = ByteArrayOutputStream()
        var offset = 0
        while (offset < data.size) {
            val tagStart = offset
            val (header, afterHeader) = decodeVarint(data, offset)
            if (header == null || header == 0L) {
                out.write(data, tagStart, data.size - tagStart)
                break
            }
            offset = afterHeader
            val fieldNum = (header ushr 3).toInt()
            val wireType = (header and 0x7L).toInt()
            when (wireType) {
                0 -> {
                    val (_, afterVal) = decodeVarint(data, offset)
                    out.write(data, tagStart, afterVal - tagStart)
                    offset = afterVal
                }
                1 -> {
                    if (offset + 8 > data.size) {
                        out.write(data, tagStart, data.size - tagStart)
                        break
                    }
                    out.write(data, tagStart, (offset + 8) - tagStart)
                    offset += 8
                }
                5 -> {
                    if (offset + 4 > data.size) {
                        out.write(data, tagStart, data.size - tagStart)
                        break
                    }
                    out.write(data, tagStart, (offset + 4) - tagStart)
                    offset += 4
                }
                2 -> {
                    val (len, afterLen) = decodeVarint(data, offset)
                    if (len == null || len < 0 || afterLen + len.toInt() > data.size) {
                        out.write(data, tagStart, data.size - tagStart)
                        break
                    }
                    val valSlice = data.copyOfRange(afterLen, afterLen + len.toInt())
                    val replacement = transform(fieldNum, wireType, valSlice) ?: valSlice
                    out.write(encodeVarint(header))
                    out.write(encodeVarint(replacement.size.toLong()))
                    out.write(replacement)
                    offset = afterLen + len.toInt()
                }
                else -> {
                    out.write(data, tagStart, data.size - tagStart)
                    break
                }
            }
        }
        return out.toByteArray()
    }

    private val BAN_STATUS_CODES = setOf(2L, 3L, 8L, 9L, 10L, 14L, 15L)
    private val BAN_KEYWORDS = listOf(
        "protection bypass", "account banned", "suspended", "frozen", "terminated", "restricted"
    )

    fun detectMajorLoginBan(responseBytes: ByteArray): String? {
        if (responseBytes.isEmpty()) return null
        val lowRaw = responseBytes.toString(StandardCharsets.ISO_8859_1).lowercase()
        for (kw in BAN_KEYWORDS) {
            if (lowRaw.contains(kw)) {
                return "Server response flagged: $kw"
            }
        }
        val offsets = listOf(0, 64, 48, 32, 16, 8, 4)
        for (off in offsets) {
            if (off >= responseBytes.size) continue
            val fields = decodeRawFields(responseBytes.copyOfRange(off, responseBytes.size))
            if (fields.isEmpty()) continue
            val hasJwt = (fields[8] as? ByteArray)?.size?.let { it > 40 } == true
            if (hasJwt) return null
            val statusVal = (fields[2] as? Long) ?: (fields[3] as? Long)
            if (statusVal != null && statusVal in BAN_STATUS_CODES && fields.size <= 6) {
                return "Server status=$statusVal"
            }
        }
        return null
    }

    fun extractMajorLogin(responseBytes: ByteArray): MajorLoginParsed? {
        if (responseBytes.size <= 32) return null
        val offsets = listOf(64, 0, 48, 32, 80, 16, 128, 8, 96, 60, 56, 40, 24, 20, 12, 4)
        var bestFields: Map<Int, Any>? = null
        var bestScore = -1

        for (off in offsets) {
            if (off >= responseBytes.size) continue
            val cand = responseBytes.copyOfRange(off, responseBytes.size)
            val fields = decodeRawFields(cand)
            if (fields.isEmpty()) continue
            val hasJwt = (fields[8] as? ByteArray)?.size?.let { it > 40 } == true
            val hasUrl = (fields[10] as? ByteArray)?.isNotEmpty() == true
            val score = fields.size + (if (hasJwt) 100 else 0) + (if (hasUrl) 50 else 0)
            if (score > bestScore) {
                bestScore = score
                bestFields = fields
            }
            if (hasJwt && hasUrl) break
        }

        if (bestFields != null) {
            val jwtBytes = bestFields[8] as? ByteArray
            if (jwtBytes != null && jwtBytes.size > 40) {
                val urlBytes = bestFields[10] as? ByteArray
                val rawKey = (bestFields[22] as? ByteArray)?.takeIf { it.size == 16 }
                    ?: (bestFields[24] as? ByteArray)?.takeIf { it.size == 16 }
                    ?: (bestFields[6] as? ByteArray)?.takeIf { it.size == 16 }
                val rawIv = (bestFields[23] as? ByteArray)?.takeIf { it.size == 16 }
                    ?: (bestFields[25] as? ByteArray)?.takeIf { it.size == 16 }
                    ?: (bestFields[7] as? ByteArray)?.takeIf { it.size == 16 }
                return MajorLoginParsed(
                    accountId = bestFields[1] as? Long,
                    jwt = jwtBytes.toString(StandardCharsets.UTF_8),
                    url = urlBytes?.toString(StandardCharsets.UTF_8),
                    serverTime = bestFields[21] as? Long,
                    aesKeyBytes = rawKey,
                    aesIvBytes = rawIv
                )
            }
        }

        val rawAscii = responseBytes.toString(StandardCharsets.ISO_8859_1)
        val match = Regex("eyJ[A-Za-z0-9_\\-]+\\.[A-Za-z0-9_\\-]+\\.[A-Za-z0-9_\\-]+").find(rawAscii)
        return match?.let {
            MajorLoginParsed(accountId = null, jwt = it.value, url = null)
        }
    }

    private fun sanitizePrintableNickname(bytes: ByteArray?): String? {
        if (bytes == null || bytes.isEmpty() || bytes.size > 48) return null
        val text = bytes.toString(StandardCharsets.UTF_8).trim()
        if (text.isBlank()) return null
        val hasBadChar = text.any { ch ->
            ch == '\uFFFD' || (ch.code < 0x20 && ch != '\t') || ch.code == 0x7F
        }
        if (hasBadChar) return null
        val hasAlnum = text.any { it.isLetterOrDigit() }
        return text.takeIf { hasAlnum }
    }

    fun extractGetLoginData(responseBytes: ByteArray): GetLoginDataParsed? {
        if (responseBytes.size < 20) return null
        val offsets = listOf(0, 64, 48, 32, 80, 16, 128, 8, 96, 4)
        for (off in offsets) {
            if (off >= responseBytes.size) continue
            val fields = decodeRawFields(responseBytes.copyOfRange(off, responseBytes.size))
            if (fields.size >= 3 && (fields.containsKey(6) || fields.containsKey(7) || fields.containsKey(14))) {
                val nick = sanitizePrintableNickname(fields[4] as? ByteArray)
                val funcAddr = (fields[14] as? ByteArray)?.toString(StandardCharsets.UTF_8)?.takeIf { it.contains(":") }
                val infoAddr = (fields[32] as? ByteArray)?.toString(StandardCharsets.UTF_8)?.takeIf { it.contains(":") }
                val accId = (fields[1] as? Long) ?: (fields[5] as? Long)
                return GetLoginDataParsed(
                    accountId = accId,
                    nickname = nick,
                    level = (fields[6] as? Long)?.toInt(),
                    exp = (fields[7] as? Long)?.toInt(),
                    functionalAddr = funcAddr,
                    informationalAddr = infoAddr
                )
            }
        }
        return null
    }
}
