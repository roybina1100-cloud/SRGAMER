package com.example.engine

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

data class MajorLoginParsed(
    val accountId: Long?,
    val jwt: String,
    val url: String?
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
        for ((fieldNum, value) in fields) {
            when (value) {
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
            }
        }
        return out.toByteArray()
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
            if (header == null) break
            val fieldNum = (header ushr 3).toInt()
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

    fun extractMajorLogin(responseBytes: ByteArray): MajorLoginParsed? {
        if (responseBytes.size <= 32) return null
        val candidates = if (responseBytes.size > 64 && responseBytes[0] != 0x0a.toByte()) {
            listOf(responseBytes.copyOfRange(64, responseBytes.size), responseBytes)
        } else {
            listOf(responseBytes, responseBytes.copyOfRange(64.coerceAtMost(responseBytes.size), responseBytes.size))
        }
        for (cand in candidates) {
            if (cand.isEmpty()) continue
            val fields = decodeRawFields(cand)
            val jwtBytes = fields[8] as? ByteArray
            if (jwtBytes != null && jwtBytes.size > 50) {
                val urlBytes = fields[10] as? ByteArray
                return MajorLoginParsed(
                    accountId = fields[1] as? Long,
                    jwt = jwtBytes.toString(StandardCharsets.UTF_8),
                    url = urlBytes?.toString(StandardCharsets.UTF_8)
                )
            }
        }
        val rawAscii = responseBytes.toString(StandardCharsets.ISO_8859_1)
        val match = Regex("eyJ[A-Za-z0-9_\\-]+\\.[A-Za-z0-9_\\-]+\\.[A-Za-z0-9_\\-]+").find(rawAscii)
        return match?.let {
            MajorLoginParsed(accountId = null, jwt = it.value, url = null)
        }
    }
}
