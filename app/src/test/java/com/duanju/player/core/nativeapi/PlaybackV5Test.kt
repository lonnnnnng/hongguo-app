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

    @Test
    fun heliosMedusaMatchUpstream() {
        PlaybackV5.resetForTest()
        var seq = 0
        PlaybackV5.randomSource = { n -> ByteArray(n) { (seq++ and 255).toByte() } }
        try {
            val values = linkedMapOf(
                "aid" to "8662", "device_id" to "123", "iid" to "456", "cdid" to "synthetic",
                "version_name" to "7.4.3.32", "channel" to "vivo_8662_64", "os_version" to "12",
                "device_type" to "PGT-AN10")
            val body = "{\"fixture\":true}".toByteArray()
            val signed = PlaybackV5.sign("https://example.invalid/model", values, body, 1800000000L * 1000)
            assertEquals("AAECAxjnWC5DAsxQ2/mnLKzNFrul71BYsp3J36XftUuWs5HI", signed.headers["X-Helios"])
            assertEquals("BdJJay2ZBqFJp0QoP2fnRyK/hT0aGwABlMo+FyAlAXkBGAAn+Vb/jHu8Ny6MD7ujH6v/yrvMv4L3jUi2I35RrElnT1kRjreYGZVaVKfG+vZQl4DIFKaSX/K5QbU/S2QgIDMNhHHNKMCYxnx0S9Pa3ffTGFl/7GBn2+53QwzBVhPnBHOg59WGVZP2+QjUxSU/ntURHRLE/EcMzYgCHzQCnzQSnxjNo3U7iX1l1nszM8BaJGyQ2uXXI+y67JJZN7AMKWgXtII/08i+LCv07p06m2eR/BfnkNqjK1fxuXzuYAp9nnCmrdjOzap2zp4v7nJXpc7cgzD1CiDD0ZKwOuSdQKPaDDBfw2okXYqtKjX/n89zIFvDA0yvIze5XDjjJLCMHYg9DP2IfL1hfSAohyGOpTR6fMODAMTjK8tTHI8y3O5kYxGTFglK36ls+rqrfarp/Rj3CT1J4tPsoFnojaCKl0bN78t/jgTVy6bh4zPfYafTWmb8boVzvLCepR694pA55Nk36QBUZBLzR2aJMAtcxr/+2cV3e6SPViZy357YAFppLoUEe8aIuP54NxEHGg1GteUBAtn1U5rgmpLIZtZYOOFRQ3pMXBtwH/7//x/+//8cHQ==", signed.headers["X-Medusa"])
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
