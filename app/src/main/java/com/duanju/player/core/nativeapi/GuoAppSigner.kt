// SPDX-License-Identifier: GPL-3.0-only
// Kotlin adaptation of Xanerix/guoapp 62fb9d4 provider_hongguo_player_sign.go.
package com.duanju.player.core.nativeapi

import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLDecoder
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** long: 精确移植已验收的 Argus/Ladon 方案，最终 query 和 body 同时用于签名与发送。 */
internal class GuoAppSigner(
    private val clock: () -> Long = System::currentTimeMillis,
    private val nonce: () -> ByteArray = { ByteArray(11).also { secureRandom.nextBytes(it) } }
) {
    fun request(base: String, values: Map<String, String>, body: ByteArray? = null, signed: Boolean = true): NativeSigner.Request {
        val now = clock()
        val url = "$base?${GuoAppProfile.encode(values + ("_rticket" to now.toString()))}"
        val headers = linkedMapOf("User-Agent" to GuoAppProfile.USER_AGENT, "Accept" to "application/json",
            "X-XS-From-Web" to "0", "Sdk-Version" to "2")
        if (body != null) headers["Content-Type"] = "application/json; charset=utf-8"
        if (signed) headers.putAll(headers(url, body, now, nonce()))
        return NativeSigner.Request(url, headers, body)
    }

    internal fun headers(url: String, body: ByteArray?, now: Long, nonce: ByteArray): Map<String, String> {
        require(nonce.size == 11)
        val uri = URI(url)
        val query = uri.rawQuery.orEmpty()
        val values = query.split('&').filter { '=' in it }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        val stamp = (now / 1000).toInt()
        return linkedMapOf("X-Khronos" to (stamp.toLong() and 0xffffffffL).toString(),
            "X-Gorgon" to gorgon(query, body, stamp), "X-SS-Req-Ticket" to now.toString(),
            "X-Argus" to argus(query, body, stamp, values["device_id"].orEmpty(), nonce),
            "X-Ladon" to ladon(values["aid"].orEmpty(), stamp, nonce.copyOfRange(2, 6))).apply {
            if (body != null) put("X-SS-STUB", digest("MD5", body).hex().uppercase(java.util.Locale.ROOT))
        }
    }

    private fun gorgon(query: String, body: ByteArray?, stamp: Int): String {
        val data = digest("MD5", query.toByteArray()).copyOf(4) +
            (body?.let { digest("MD5", it).copyOf(4) } ?: ByteArray(4)) + ByteArray(4) + hex("00060b1c") + be32(stamp)
        val key = hex("44b9b9d9a4aef9fca493aa757ca3c2c4a496938f")
        for (i in data.indices) data[i] = (data[i].u() xor key[i].u()).toByte()
        for (i in data.indices) {
            val rotated = ((data[i].u() shl 4) or (data[i].u() ushr 4)) and 255
            val mixed = rotated xor data[(i + 1) % data.size].u()
            data[i] = ((Integer.reverse(mixed) ushr 24) xor 255 xor data.size).toByte()
        }
        return (hex("8404401c0000") + data).hex()
    }

    private class Proto {
        private val output = ByteArrayOutputStream()
        private fun varint(value: Long) {
            var n = value
            while (n ushr 7 != 0L) { output.write((n.toInt() and 127) or 128); n = n ushr 7 }
            output.write(n.toInt())
        }
        fun number(field: Int, value: Long): Proto = apply { varint(field * 8L); varint(value) }
        fun bytes(field: Int, value: ByteArray): Proto = apply { varint(field * 8L + 2); varint(value.size.toLong()); output.write(value) }
        fun text(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))
        fun data(): ByteArray = output.toByteArray()
    }

    private fun argus(query: String, body: ByteArray?, stamp: Int, deviceId: String, nonce: ByteArray): String {
        val key = hex("ac1adaae95a7af94a5114ab3b3a97dd80050aa0a39314c40528caec95256c28c")
        val bodyHash = sm3(body?.let { digest("MD5", it) } ?: ByteArray(16))
        val queryHash = sm3(query.toByteArray())
        val counters = Proto().number(1, 1).number(2, 1).number(3, 1).number(7, 3348294860L).data()
        val environment = Proto().text(1, "25053RT47C").text(2, "16").text(3, "update_64").number(4, 2147483648L).data()
        val message = Proto().number(1, 0x20200929L * 2).number(2, 2).number(3, (nonce.i32(6, true) and Int.MAX_VALUE).toLong())
            .text(4, "8662").text(5, deviceId).text(6, GuoAppProfile.LICENSE).text(7, "7.3.5.32")
            .text(8, "v04.07.01-ml-android").number(9, 135135744).bytes(10, ByteArray(8)).number(11, 0)
            .number(12, (stamp.toLong() and 0xffffffffL) * 2).bytes(13, bodyHash.copyOf(6)).bytes(14, queryHash.copyOf(6))
            .bytes(15, counters).bytes(16, ByteArray(0)).text(20, "none").number(21, 738).bytes(23, environment).number(25, 2).data()
        val data = pad(message)
        val derived = sm3(key + hex("3ccc567b") + key)
        val rounds = LongArray(72)
        for (i in 0..3) rounds[i] = derived.i64(i * 8, true)
        for (i in 4 until rounds.size) {
            var mixed = java.lang.Long.rotateRight(rounds[i - 1], 3) xor rounds[i - 3]
            mixed = mixed xor java.lang.Long.rotateRight(mixed, 1)
            rounds[i] = rounds[i - 4].inv() xor mixed xor ((0x3dc94c3a046d678bL ushr ((i - 4) % 62)) and 1) xor 3
        }
        for (at in data.indices step 16) {
            var left = data.i64(at, true); var right = data.i64(at + 8, true)
            for (round in rounds) {
                val next = left xor (java.lang.Long.rotateLeft(right, 1) and java.lang.Long.rotateLeft(right, 8)) xor
                    java.lang.Long.rotateLeft(right, 2) xor round
                left = right; right = next
            }
            le64(left).copyInto(data, at); le64(right).copyInto(data, at + 8)
        }
        val xor = hex("d04ffdffd04ffdff")
        for (i in data.indices) data[i] = (data[i].u() xor xor[i % 8].u()).toByte()
        val transformed = (xor + data).reversedArray()
        val container = pad(hex("a6e783ee7001100918") + transformed + hex("567b"))
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(digest("MD5", key.copyOfRange(0, 16)), "AES"),
            IvParameterSpec(digest("MD5", key.copyOfRange(16, 32))))
        return (hex("3ccc") + cipher.doFinal(container)).base64()
    }

    private fun ladon(aid: String, stamp: Int, prefix: ByteArray): String {
        val digest = digest("MD5", prefix + aid.toByteArray()).hex().toByteArray(Charsets.US_ASCII)
        var left = digest.i64(0, true); var right = digest.i64(8, true)
        val queue = mutableListOf(digest.i64(16, true), digest.i64(24, true))
        val keys = LongArray(34)
        for (i in keys.indices) {
            keys[i] = left
            val mixed = (java.lang.Long.rotateRight(right, 8) + left) xor i.toLong()
            queue.add(mixed)
            left = mixed xor java.lang.Long.rotateLeft(left, 3)
            right = queue.removeAt(0)
        }
        val data = pad("${stamp.toLong() and 0xffffffffL}-${GuoAppProfile.LICENSE}-$aid".toByteArray())
        for (at in data.indices step 16) {
            var a = data.i64(at, true); var b = data.i64(at + 8, true)
            for (key in keys) { b = key xor (a + java.lang.Long.rotateRight(b, 8)); a = b xor java.lang.Long.rotateLeft(a, 3) }
            le64(a).copyInto(data, at); le64(b).copyInto(data, at + 8)
        }
        return (prefix + data).base64()
    }

    private fun pad(bytes: ByteArray): ByteArray {
        val count = 16 - bytes.size % 16
        return bytes + ByteArray(count) { count.toByte() }
    }

    companion object { private val secureRandom = SecureRandom() }
}
