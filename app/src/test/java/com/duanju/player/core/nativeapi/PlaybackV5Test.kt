package com.duanju.player.core.nativeapi

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackV5Test {
    private fun load(name: String): JSONArray {
        val stream = javaClass.classLoader!!.getResourceAsStream("v5/$name")
            ?: error("missing fixture $name")
        return JSONArray(stream.bufferedReader().use { it.readText() })
    }

    @Test
    fun hashMatchesVectors() {
        val rows = load("signing-v5-f13.json")
        assertEquals(32, rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val out = PlaybackV5.hash(hex(row.getString("query")), hex(row.getString("body")), row.getInt("ts"))
            assertEquals(20, out.size)
            assertEquals(row.getString("digest"), out.copyOfRange(0, 16).hex())
            assertTrue((out[16].toInt() and 0x24) == 0x24)
        }
    }

    @Test
    fun carrierMatchesVectors() {
        val rows = load("signing-v5-carrier.json")
        assertEquals(4, rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val out = PlaybackV5.carrier(
                hex(row.getString("key")), hex(row.getString("iv")),
                hex(row.getString("source")), row.getInt("ts"))
            assertEquals(row.getString("encrypted"), out.hex())
        }
    }

    @Test
    fun signedUrlMatchesUpstream() {
        val values = linkedMapOf(
            "aid" to "8662", "device_id" to "123", "iid" to "456", "cdid" to "synthetic",
            "version_name" to "7.4.3.32", "channel" to "vivo_8662_64", "os_version" to "12",
            "device_type" to "PGT-AN10")
        val body = "{\"fixture\":true}".toByteArray()
        val expected = "https://example.invalid/model?_rticket=1800000000011&aid=8662&cdid=synthetic" +
            "&channel=vivo_8662_64&device_id=123&device_type=PGT-AN10&iid=456&os_version=12&version_name=7.4.3.32"
        val signed = PlaybackV5.sign("https://example.invalid/model", values, body, 1800000000L * 1000)
        assertEquals(expected, signed.url)
        assertEquals("1800000000", signed.headers["X-Khronos"])
        assertEquals("82E9FB28C6B069812973D69832368531", signed.headers["X-SS-STUB"])
    }

    /** long: 使用上游 JS 独立生成的向量核对完整签名，并覆盖同进程 POST → GET。 */
    @Test
    fun heliosMedusaMatchUpstream() {
        val text = javaClass.classLoader!!.getResourceAsStream("v5/signing-v5-upstream.json")!!
            .bufferedReader().use { it.readText() }
        val rows = org.json.JSONObject(text).getJSONArray("cases")
        assertEquals(2, rows.length())
        PlaybackV5.resetForTest()
        var seq = 0
        PlaybackV5.randomSource = { n -> ByteArray(n) { (seq++ and 255).toByte() } }
        try {
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val input = row.getJSONObject("values")
                val values = input.keys().asSequence().associateWith { input.getString(it) }
                val body = if (row.isNull("body")) null else row.getString("body").toByteArray()
                val signed = PlaybackV5.sign(row.getString("base"), values, body, row.getLong("nowMs"))
                assertEquals(row.getString("url"), signed.url)
                val headers = row.getJSONObject("headers")
                assertEquals(headers.keys().asSequence().associateWith { headers.getString(it) }, signed.headers)
            }
        } finally {
            PlaybackV5.randomSource = { n -> ByteArray(n).also { java.security.SecureRandom().nextBytes(it) } }
            PlaybackV5.resetForTest()
        }
    }

    @Test
    fun carrierMatchesUpstreamDebugVector() {
        val text = javaClass.classLoader!!.getResourceAsStream("v5/debug-carrier.json")!!.bufferedReader().use { it.readText() }
        val row = org.json.JSONObject(text)
        val out = PlaybackV5.carrier(hex(row.getString("key")), hex(row.getString("iv")),
            hex(row.getString("source")), row.getInt("ts"))
        assertEquals(row.getString("out"), out.hex())
    }

    @Test
    fun packedMatchesUpstreamDebugVector() {
        val text = javaClass.classLoader!!.getResourceAsStream("v5/debug-carrier.json")!!.bufferedReader().use { it.readText() }
        val row = org.json.JSONObject(text)
        PlaybackV5.resetForTest()
        var seq = 0
        PlaybackV5.randomSource = { n -> ByteArray(n) { (seq++ and 255).toByte() } }
        try {
            val values = linkedMapOf(
                "aid" to "8662", "device_id" to "123", "iid" to "456", "cdid" to "synthetic",
                "version_name" to "7.4.3.32", "channel" to "vivo_8662_64", "os_version" to "12",
                "device_type" to "PGT-AN10")
            PlaybackV5.sign("https://example.invalid/model", values, "{\"fixture\":true}".toByteArray(), 1800000000L * 1000)
            assertEquals(row.getString("source"), PlaybackV5.lastPacked!!.hex())
        } finally {
            PlaybackV5.randomSource = { n -> ByteArray(n).also { java.security.SecureRandom().nextBytes(it) } }
            PlaybackV5.resetForTest()
        }
    }
}
