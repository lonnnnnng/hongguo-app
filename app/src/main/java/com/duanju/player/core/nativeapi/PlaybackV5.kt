// SPDX-License-Identifier: GPL-3.0-only
// Ported from guoapp-modules/hongguo 1.0.2 (playbackV5) and N3urda/hongguoTV V5 constants.
package com.duanju.player.core.nativeapi

import java.util.UUID

/** long: 7.4.3.32 播放链路只认 V5（Helios/Medusa）签名，这里按上游模块逐函数移植。 */
internal object PlaybackV5 {
    const val VIDEO_TAB_PATH = "/reading/bookapi/video_tab/multi_video_model/v1/"
    const val VIDEO_TAB_HOST = GuoAppProfile.HOST
    const val VIDEO_TAB_USER_AGENT = "com.phoenix.read/73932 (Linux; U; Android 12; zh_CN_#Hans; PGT-AN10; Build/V417IR;tt-ok/3.12.13.20)"
    val magic: ByteArray = hex("2d4b4fca49750d433fb5ae2c226dcc56")
    private val signKey: ByteArray =
        hex("b23c2a470a20d105dc3f8c4438f8272ed46d6c89ffdcdedd5108698d26e9489d")
    private val sbox: ByteArray = hex("53290fe9e51f316f90f74a7e034d367784ab49237cd0135cdc632c322fd3be0e2624a417ecd9151a7ff64f60730a87f9445ec6ada2f865d22b696c4188f24c0df37b75510b939f6bc2fe6883e68bc8c722181ba0bdb08c9871b50c9a16b46eea8eed20ba4b8a14e0fcf1468dbbef05a93e5a9d7dcf06898635c1fd99f5de287a80c594daaab19b6279fbd75070cb52eb2555c456e39e7839853874e2f0013ac0b64742d8ca10e4b79c955de8b843ce4ed464a6a72ed508091c92e7b3eedd1e1dd12afac321618fa3d65f9167c982f43d66a53c6a1997585b346dbf9672ff37cdbc073b2dae11453304df00815476b2a13fccdb30b957a8acafe127400248591238922563e36406d37a24100b7902a028044e218453c2a399199c9d13dc40c55ba67e502273850ebdc1a2e2188b8f2d9e3cb909b8c46a2a9f4a6dd93007eafa65b7b3a881aa908cc74f0ad76bbbb58617c37012ca05a469fd44e62eecf1e4272ce860c0ae5eadf99b20d8f0234174006f3f110d7657d01645d4eff8f71471cbfe1cb2f52648727bf3c9de55153e031b4d61757db63dbf7782eeafe9018a8891362fb14759ac32bab03b349aeb5a377c5156be4c8dfbe13a684bda39cf836697c894545fe0f2491acea9fc6252f4ff1e0fe72bd2df6e67a7f635e5bcc6d1a5dd951d89960887a18eb40c785cdb1f80ed42299333ab98cdd67f316cd54346585dccd759fb722789b08807cc0fda293f7e5e1819bb0353517020b31d3d00374952bea2c421e862040a9ec892a05b266b7a0d0cc316f483b81af39715657ffe32ad8de0c13077646035236ee5363e5f900e9a7cf850a81cd9960b6df73317226f99eaa6fff15cec34acb98246639b918ab2851466a7cdfc4ad1b52c2ae95a58d3734e47ddd5b7560193f644ef9c408b7dee39b4d6aabf4de761e3252d4c7ba3843187745d55e6a5db05d42b45caed43c0c5d0b64bfa9d94a4a9d8f2f0e1a108dcfd288fd2bc1fc7bd675412138169cb09249875ba3b68cfb11180afae104fc9789571c6dfce02413886796ae21e3c488cc21b9f423a066c2eabf98e2fdeeb5776e4f5d09a515ba58cbbab3e37b09fd4f6d9244df80512e84cd7956be301cf64f1429d58577cc241f3a2c655144f81aaf95a4e108da894b38970561ae9002619fbbac91fa922ed202bfc62cb08e0de2a7f3631435f8b47c8a3c563b4db4071ce74c46da6fa696a9e282d1e825d663b93bfd56c48dce1884bb10fccea063929f746443fd830a4232e53da21a1f2d1bdfebc3a02c10a1b8ad31d04fd616590d272ac737e98eb33af60528716bee78ec0ee8699031177277d9cff32542c67caf5f44591681335ae0e178f3409a7803db83892dde5b9b7f0c750e24aef077badd678a09b850b84ec1597e4963cb5e675df1c0d6fb618496ecd76c35c798325590c2fb27a5e")
    private val hashTable: IntArray = intArrayOf(0xebb64faf.toInt(), 128638146, 0xcf3187bf.toInt(), 0xe01138ff.toInt(), 1829502207, 1513137086, 0xb41ad638.toInt(), 873991864, 0xf233eb6f.toInt(), 0xb1a584cc.toInt(), 0xccc30dc7.toInt(), 1204935505, 0xd55653de.toInt(), 1890078625, 1464286226, 0xf76f0288.toInt(), 738688778, 0xda0dcad0.toInt(), 0xfbb86f6c.toInt(), 0xfdc4cf00.toInt(), 1753874957, 0xe676c6a6.toInt(), 0x8cd6338b.toInt(), 440175886, 0xcce8b06b.toInt(), 1792077067, 0xa0522717.toInt(), 0xdc71ac83.toInt(), 579197809, 0xd5b4dda6.toInt(), 1936688720, 1700802668, 1635574438, 0xe423417e.toInt(), 172024131, 1414414386, 0x88dffb2a.toInt(), 1902910176, 1279687304, 95566771, 0xe1d0b866.toInt(), 0xbaa3dcb8.toInt(), 0xae3374d3.toInt(), 0xc3381a50.toInt(), 386070363, 0xfe6da368.toInt(), 0xf0b4cf48.toInt(), 1309670328, 1923797261, 650459709, 0xf2bce0f6.toInt(), 0xb4557581.toInt(), 1243971549, 0x8c3182a2.toInt(), 0xab0b3b86.toInt(), 1029569300, 1326462516, 0xd37b52d7.toInt(), 1146027798, 0xeb0a33d1.toInt(), 1822977902, 2640807, 137919738, 1605596550)
    private const val LICENSE = "646637794"
    // long: 测试可注入确定性随机源，生产默认 SecureRandom。
    internal var randomSource: (Int) -> ByteArray = { n -> ByteArray(n).also { java.security.SecureRandom().nextBytes(it) } }

    private class V5Process(var nonce: String, var started: Long)
    @Volatile private var process: V5Process? = null
    internal fun resetForTest() { process = null; lastPacked = null }
    internal var lastPacked: ByteArray? = null

    fun playbackQuery(deviceId: String, installId: String, klink: String = ""): LinkedHashMap<String, String> {
        val query = linkedMapOf(
            "aid" to "8662", "app_name" to "novelread", "version_code" to "74332",
            "manifest_version_code" to "74332",
            "version_name" to "7.4.3.32", "channel" to "vivo_8662_64", "device_platform" to "android",
            "device_type" to "PGT-AN10", "os_version" to "12", "update_version_code" to "74332",
            "iid" to installId, "cdid" to UUID.randomUUID().toString(), "device_id" to deviceId)
        if (klink.isNotBlank()) query["klink_egdi"] = klink
        return query
    }

    /** long: 上游当前优先使用 video_tab；它走 7.3.5.32 的目录域身份并以无 body 的 GET 做 V5 签名。 */
    fun videoTabQuery(identity: GuoAppIdentity, videoId: String): LinkedHashMap<String, String> =
        linkedMapOf<String, String>().apply {
            putAll(GuoAppProfile.query(identity))
            put("video_id", videoId)
            put("video_id_type", "0")
            put("device_level", "1")
            put("need_all_video_definition", "1")
            put("need_mp4_align", "0")
            put("use_os_player", "0")
            put("video_platform", "1024")
            put("source", "0")
            put("from_video_id", "")
        }

    class Signed(val url: String, val headers: Map<String, String>)

    fun sign(base: String, values: Map<String, String>, body: ByteArray?, nowMs: Long): Signed {
        val ts = (nowMs / 1000).toInt()
        val bodyMd5 = body?.let { digest("MD5", it) } ?: ByteArray(16)
        val params = LinkedHashMap(values)
        for (offset in 0 until 1024) {
            params["_rticket"] = (nowMs + offset).toString()
            val query = encodeQuery(params)
            val queryHash = sm3(query.toByteArray(Charsets.UTF_8))
            if ((iv(queryHash, bodyMd5, ts) and 15) != 12) continue
            fun who(name: String) = queryValue(query, name)
            val whoMap = mapOf(
                "device_id" to who("device_id"), "version_name" to who("version_name"),
                "os_version" to who("os_version"), "device_type" to who("device_type"),
                "channel" to who("channel"),
                "device_brand" to who("device_brand").ifBlank { "HONOR" })
            val f13 = hash(queryHash, bodyMd5, ts)
            val headers = linkedMapOf(
                "X-Khronos" to ts.toString(),
                "X-Helios" to helios(ts),
                "X-Medusa" to medusa(queryHash, f13, ts, whoMap, nowMs))
            if (body != null) {
                headers["X-SS-STUB"] = bodyMd5.hex().uppercase()
                headers["Content-Type"] = "application/json; charset=utf-8"
            }
            return Signed("$base?$query", headers)
        }
        throw IllegalStateException("无法在 1024 次 ticket 尝试内生成 V5 播放签名")
    }

    private fun u8(b: Byte) = b.toInt() and 255
    private fun rotl32(v: Int, n: Int) = Integer.rotateLeft(v, n and 31)
    private fun rotl8(v: Int, n: Int) = ((v shl n) or (v ushr (8 - n))) and 255
    private fun rotl64(v: Long, n: Int): Long {
        val s = ((n % 64) + 64) % 64
        return if (s == 0) v else (v shl s) or (v ushr (64 - s))
    }
    private fun putU32BE(d: ByteArray, o: Int, v: Int) {
        d[o] = (v ushr 24).toByte(); d[o + 1] = (v ushr 16).toByte()
        d[o + 2] = (v ushr 8).toByte(); d[o + 3] = v.toByte()
    }
    private fun u32le(d: ByteArray, o: Int): Long = d.i32(o, true).toLong() and 0xffffffffL
    private fun pad16(d: ByteArray): ByteArray {
        val p = 16 - d.size % 16
        return d + ByteArray(p) { p.toByte() }
    }
    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) { p.copyInto(out, at); at += p.size }
        return out
    }
    private fun appendUvarint(out: MutableList<Byte>, value: Long) {
        var n = value
        while (n >= 128) { out.add(((n % 128) or 128).toByte()); n /= 128 }
        out.add(n.toByte())
    }
    private fun proto(fields: List<Pair<Int, Any>>): ByteArray {
        val out = ArrayList<Byte>()
        for ((tag, value) in fields) {
            if (value is Number) {
                val n = value.toLong()
                appendUvarint(out, tag * 8L)
                appendUvarint(out, if (n < 0) -n * 2 - 1 else n * 2)
            } else {
                val bytes = if (value is ByteArray) value else value.toString().toByteArray(Charsets.UTF_8)
                if (bytes.isNotEmpty()) {
                    appendUvarint(out, tag * 8L + 2)
                    appendUvarint(out, bytes.size.toLong())
                    bytes.forEach { out.add(it) }
                }
            }
        }
        return out.toByteArray()
    }

    internal fun iv(queryHash: ByteArray, bodyMd5: ByteArray, ts: Int): Int {
        var value = 0x20230928
        for (data in listOf(queryHash, bodyMd5, le32(ts))) {
            for (i in data.indices) {
                val b = u8(data[i])
                value = if (i and 1 == 0) (value ushr 4) xor value xor (value shl 6) xor b
                else ((value ushr 7) xor value xor (b or (value shl 12))).inv()
            }
        }
        return value
    }

    internal fun hash(queryHash: ByteArray, bodyMd5: ByteArray, ts: Int): ByteArray {
        require(queryHash.size == 32 && bodyMd5.size == 16)
        require((iv(queryHash, bodyMd5, ts) and 15) == 12) { "Unsupported V5 hash branch" }
        val iv = 0x9d4a97c2.toInt()
        val count = iv + ts
        val table = IntArray(64) { rotl32(hashTable[it], -((count + 1) and 255)) }
        val shift = (count + 2) and 7
        val padding = intArrayOf(0xfa, 0x45, 0x61, 0xd7).map { ((it or (it shl 8)) ushr shift) and 255 }
        val data = concat(queryHash, bodyMd5, le32(ts),
            ByteArray(4) { padding[it].toByte() }, byteArrayOf(0, 0, 0, 0, 0, 0, 1, 0xa0.toByte()))
        val words = ArrayList<Int>(128)
        for (i in data.indices step 4)
            words.add((u8(data[i]) shl 24) or (u8(data[i + 1]) shl 16) or (u8(data[i + 2]) shl 8) or u8(data[i + 3]))
        for (i in 0 until 112) {
            val x = words[i + 1]; val y = words[i + 14]
            words.add(words[i] + words[i + 9] +
                (rotl32(x, 14) xor rotl32(x, 25) xor (x ushr 3)) +
                (rotl32(y, 13) xor rotl32(y, 15) xor (y ushr 10)))
        }
        val initial = intArrayOf(0x7aba4fc8, 0x67166507, 0x6403fa00, 0x340f512f,
            984304912, 3005047866.toInt(), 2874125293.toInt(), 2152413264.toInt())
            .map { rotl32(it, -count) }.toIntArray()
        val state = initial.copyOf()
        for (i in 0 until 96) {
            val base = iv + i
            val choose = ((state[4] xor state[0]) and state[1]) xor state[4]
            val sigma1 = rotl32(state[1], 26) xor rotl32(state[1], 21) xor rotl32(state[1], 7)
            val mixed = words[base and 127] + choose + sigma1 + table[base and 63] + state[6]
            val sigma0 = rotl32(state[3], 30) xor rotl32(state[3], 19) xor rotl32(state[3], 10)
            val majority = (state[3] and state[5]) or ((state[3] or state[5]) and state[2])
            val old = state[7]
            val last = state[7]
            for (k in 7 downTo 1) state[k] = state[k - 1]
            state[0] = last
            state[7] = sigma0 + majority + mixed
            state[0] = old + mixed
        }
        val folded = ByteArray(32)
        for (i in 0..7) putU32BE(folded, i * 4, state[i] + initial[i])
        val out = ByteArray(16) { (u8(folded[it]) xor u8(folded[it + 16])).toByte() }
        var check = 0x20220420
        for (i in 0..11) {
            val even = (i and 1) == 0
            val temp = (check ushr (if (even) 3 else 5)) xor check
            check = if (even) (u8(out[i]) xor (check shl 7)) xor temp
            else (u8(out[i]) or (check shl 11)).inv() xor temp
        }
        return concat(out, le32(((check or 4) xor 0x1000000) or 0x20))
    }

    private fun xt(v: Int) = ((v shl 1) xor (if (v and 128 != 0) 0x1b else 0)) and 255

    internal fun carrier(keyBytes: ByteArray, ivBytes: ByteArray, source: ByteArray, ts: Int): ByteArray {
        require(keyBytes.size == 16 && ivBytes.size == 16 && source.size >= 248)
        val variant = ts and 3
        val box = IntArray(256) { u8(sbox[variant * 256 + it]) }
        val con = arrayOf(intArrayOf(2, 0, 3, 1), intArrayOf(1, 3, 2, 0),
            intArrayOf(3, 2, 1, 0), intArrayOf(2, 3, 1, 0))[variant]
        val order = arrayOf(
            intArrayOf(0, 9, 14, 15, 4, 13, 2, 7, 8, 1, 6, 3, 12, 5, 10, 11),
            intArrayOf(0, 9, 14, 11, 4, 13, 2, 3, 8, 1, 6, 15, 12, 5, 10, 7),
            intArrayOf(0, 9, 14, 3, 4, 13, 2, 15, 8, 1, 6, 11, 12, 5, 10, 7),
            intArrayOf(0, 9, 14, 15, 4, 13, 2, 3, 8, 1, 6, 11, 12, 5, 10, 7))[variant]
        val initial = intArrayOf(0xbbb5de72.toInt(), 0xd4638d5b.toInt(),
            0x92a5f73b.toInt(), 0x89f8a1c9.toInt())[variant]
        val initialBytes = le32(initial)
        val expanded = IntArray(48)
        for (i in 0..15) expanded[i] = u8(initialBytes[i and 3]) xor u8(keyBytes[i])
        var rounds = 8
        for (i in 4..11) {
            val at = 4 * (i - 1)
            var a = expanded[at]; var b = expanded[at + 1]
            var c = expanded[at + 2]; var d = expanded[at + 3]
            if (i and 3 == 0) {
                val next = ((initial ushr (rounds and 24)) xor box[b]) and 255
                b = box[c]; c = box[d]; d = box[a]; a = next
            }
            rounds += 2
            expanded[at + 4] = a xor expanded[at - 12]
            expanded[at + 5] = b xor expanded[at - 11]
            expanded[at + 6] = c xor expanded[at - 10]
            expanded[at + 7] = d xor expanded[at - 9]
        }
        fun block(value: ByteArray): ByteArray {
            var rows = Array(4) { intArrayOf(u8(value[it * 4]), u8(value[it * 4 + 1]), u8(value[it * 4 + 2]), u8(value[it * 4 + 3])) }
            fun addCon(offset: Int) {
                for (i in 0..3) for (j in 0..3) rows[i][j] = rows[i][j] xor expanded[(offset + i) * 4 + con[j]]
            }
            addCon(0)
            for (round in 1..2) {
                for (i in 0..3) for (j in 0..3) rows[i][j] = box[rows[i][j]]
                val before = Array(4) { rows[it].copyOf() }
                rows = Array(4) { before[con[it]] }
                val flat = concat(ByteArray(4) { rows[0][it].toByte() }, ByteArray(4) { rows[1][it].toByte() },
                    ByteArray(4) { rows[2][it].toByte() }, ByteArray(4) { rows[3][it].toByte() })
                for (index in 0..15) rows[index / 4][index % 4] = u8(flat[order[index]])
                if (round == 1) {
                    rows = Array(4) { i -> IntArray(4) { j -> rows[i][con[j]] } }
                    for (index in 0..3) {
                        val mixed = rows[0][index] xor rows[1][index] xor rows[2][index] xor rows[3][index]
                        val first = rows[0][index]
                        rows[0][index] = rows[0][index] xor mixed xor xt(rows[0][index] xor rows[1][index])
                        rows[1][index] = rows[1][index] xor mixed xor xt(rows[1][index] xor rows[2][index])
                        rows[2][index] = rows[2][index] xor mixed xor xt(rows[2][index] xor rows[3][index])
                        rows[3][index] = rows[3][index] xor mixed xor xt(rows[3][index] xor first)
                    }
                }
                addCon(round * 4)
            }
            for (i in 0..3) for (j in 0..3) rows[i][j] = rows[i][j] xor expanded[(4 + i) * 4 + j]
            return concat(ByteArray(4) { rows[0][it].toByte() }, ByteArray(4) { rows[1][it].toByte() },
                ByteArray(4) { rows[2][it].toByte() }, ByteArray(4) { rows[3][it].toByte() })
        }
        val wire = intArrayOf(6, 5, 3, 4, 2, 7, 1, 0)
        val compact = intArrayOf(1, 7, 3, 6, 2, 0, 4, 5)
        val plaintext = IntArray(32)
        for (i in 0..30) for (j in 0..7)
            plaintext[i] = plaintext[i] or (((u8(source[i * 8 + j]) ushr wire[j]) and 1) shl compact[j])
        plaintext[31] = 1
        val input = IntArray(16) { plaintext[it] xor u8(ivBytes[it]) }
        val first = block(ByteArray(16) { input[it].toByte() })
        for (i in 0..15) input[i] = plaintext[i + 16] xor u8(first[i])
        val second = block(ByteArray(16) { input[it].toByte() })
        val key2 = concat(first, second)
        val out = concat(byteArrayOf(key2[31]), source)
        for (i in 0..30) for (j in 0..7) {
            val at = 1 + i * 8 + j
            val bit = 1 shl wire[j]
            out[at] = ((u8(out[at]) and bit.inv()) or (((u8(key2[i]) ushr compact[j]) and 1) shl wire[j])).toByte()
        }
        return out
    }

    private fun xmxor(data: ByteArray, key: ByteArray): ByteArray {
        val encoded = ByteArray(data.size)
        for (index in data.indices) {
            val at = (index * 4) and 28
            val d0 = u8(key[at]); val d1 = u8(key[at + 1])
            var mixed = (rotl8(u8(data[index]), 4) + d0) and 255
            mixed = (mixed.inv() xor d1) and 255
            mixed = rotl8(mixed, 3)
            mixed = (mixed + d1) and 255
            mixed = mixed xor d0
            encoded[data.size - index - 1] = (mixed.inv() and 255).toByte()
        }
        val lastIndex = encoded.size - 1
        val last = u8(encoded[lastIndex]) xor u8(encoded[lastIndex - 1])
        val first = u8(encoded[0])
        encoded[0] = ((last.inv() + first) and 255).toByte()
        encoded[1] = ((u8(encoded[0]) xor u8(encoded[lastIndex]) xor 254) + u8(encoded[1]) and 255).toByte()
        encoded[2] = (u8(encoded[2]) + ((last - first) xor rotl8(u8(encoded[1]), 3) xor 2) and 255).toByte()
        for (index in 0 until encoded.size - 4) {
            val mixed = rotl8(u8(encoded[index + 2]), 3) xor u8(encoded[index + 1]) xor (index + 3)
            encoded[index + 3] = ((mixed.inv() and 255) + u8(encoded[index + 3]) and 255).toByte()
        }
        encoded[lastIndex] = (u8(encoded[lastIndex]) xor u8(encoded[lastIndex - 1])).toByte()
        var sum = 0
        for (index in 1 until encoded.size) sum += u8(encoded[index])
        encoded[0] = ((u8(encoded[0]) xor u8(encoded[1])) + sum and 255).toByte()
        return encoded
    }

    private fun helios(ts: Int): String {
        val prefix = randomSource(4)
        val ascii = digest("MD5", concat(prefix, "8662".toByteArray())).hex().toByteArray(Charsets.US_ASCII)
        var left = ascii.i64(0, true)
        var right = ascii.i64(8, true)
        val queue = ArrayDeque<Long>().apply { add(ascii.i64(16, true)); add(ascii.i64(24, true)) }
        val keys = LongArray(34)
        for (i in keys.indices) {
            keys[i] = left
            val mixed = rotl64(right, -8) + left xor i.toLong()
            queue.addLast(mixed)
            left = mixed xor rotl64(left, 3)
            right = queue.removeFirst()
        }
        val data = pad16("$ts-$LICENSE-8662".toByteArray())
        for (offset in data.indices step 16) {
            var a = data.i64(offset, true)
            var b = data.i64(offset + 8, true)
            for (key in keys) {
                b = key xor (a + rotl64(b, -8))
                a = b xor rotl64(a, 3)
            }
            le64(a).copyInto(data, offset)
            le64(b).copyInto(data, offset + 8)
        }
        return concat(prefix, data).base64()
    }

    private fun medusa(queryHash: ByteArray, f13: ByteArray, ts: Int,
        who: Map<String, String>, nowMs: Long): String {
        // long: 当前上游要求 A 前缀进程标识，同时写入顶层字段 16 和设备环境字段 5。
        val proc = process ?: V5Process(
            "A" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(randomSource(18)), nowMs)
                .also { process = it }
        val flags = ByteArray(8)
        val deviceInfo = proto(listOf(
            1 to 1, 2 to 2, 3 to "8662", 4 to who.getValue("device_id"), 5 to proc.nonce,
            6 to "!noperm!", 12 to "Asia/Shanghai,8", 13 to "zh_CN", 22 to who.getValue("os_version"),
            25 to proc.started, 30 to who.getValue("device_type"), 31 to who.getValue("device_brand"),
            32 to who.getValue("device_type"), 34 to who.getValue("device_brand")))
        val env = proto(listOf(6 to "v04.10.03.04-bugfix", 8 to who.getValue("channel"),
            12 to deviceInfo, 14 to who.getValue("version_name")))
        val message = proto(listOf(
            1 to magic, 2 to 5, 3 to u32le(randomSource(4), 0),
            4 to "8662", 5 to who.getValue("device_id"), 6 to LICENSE, 7 to who.getValue("version_name"),
            8 to "v04.10.03-ml-android", 9 to 0x040a0300, 10 to flags, 12 to ts, 13 to f13,
            14 to queryHash.copyOfRange(0, 6),
            15 to proto(listOf(1 to 1, 2 to 1, 3 to 1, 5 to 1)), 16 to proc.nonce, 17 to ts, 20 to "none", 21 to 312,
            23 to env,
            24 to """{"cmr":16777216,"cmr2":16777216,"un_h":11,"vpn":0,"kd":0,"dyn":"","do":1,"tk":true}"""))
        val nonce = u32le(randomSource(4), 0).toInt()
        val hashBytes = sm3(concat(signKey, le32(nonce), signKey))
        val high = (nonce ushr 16) and 255
        val seed = le32(((((high shl 11) or (nonce ushr 24)) xor (high ushr 5) xor high).inv()))
        val transformed = concat(flags, xmxor(message, hashBytes)).reversedArray()
        for (i in transformed.indices) transformed[i] = (u8(transformed[i]) xor u8(seed[i.inv() and 3])).toByte()
        val check = 0x18000001 or ((u8(queryHash[0]) and 63) shl 14) or ((u8(f13[0]) and 63) shl 8)
        val packed = concat(byteArrayOf(0xca.toByte()),
            randomSource(4), le32(check), transformed,
            byteArrayOf(((nonce ushr 16) and 255).toByte(), ((nonce ushr 24) and 255).toByte()))
        lastPacked = packed
        val encrypted = carrier(digest("MD5", signKey.copyOfRange(0, 16)),
            digest("MD5", signKey.copyOfRange(16, 32)), packed, ts)
        val prefix = concat(le32(5), magic)
        val stamp = le32(ts)
        for (i in prefix.indices) prefix[i] = (u8(prefix[i]) xor u8(stamp[i and 3])).toByte()
        return concat(prefix, byteArrayOf((nonce and 255).toByte(), ((nonce ushr 8) and 255).toByte(), 0, 1),
            encrypted).base64()
    }

    private fun queryEscape(text: String): String {
        val sb = StringBuilder()
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt() and 255
            val ch = c.toChar()
            when {
                ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~' -> sb.append(ch)
                ch == ' ' -> sb.append('+')
                else -> sb.append('%').append("%02X".format(c))
            }
        }
        return sb.toString()
    }

    private fun encodeQuery(params: Map<String, String>): String =
        params.keys.sorted().joinToString("&") { queryEscape(it) + "=" + queryEscape(params[it].orEmpty()) }

    private fun queryValue(query: String, name: String): String {
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val sep = part.indexOf('=')
            val key = java.net.URLDecoder.decode(if (sep < 0) part else part.substring(0, sep), "UTF-8")
            if (key == name) return java.net.URLDecoder.decode(if (sep < 0) "" else part.substring(sep + 1), "UTF-8")
        }
        return ""
    }
}
