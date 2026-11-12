package com.duanju.player.core.nativeapi

import org.junit.Assert.*
import org.junit.Test

class GuoAppSignerTest {
    @Test fun exactGoVectorsCoverGetPostAndQueryEscaping() {
        val values = mapOf("device_id" to "1234567890123456", "iid" to "2345678901234567", "aid" to "8662", "query" to "空 格+~*")
        val signer = GuoAppSigner({ 1800500000123 }, { ByteArray(11) { it.toByte() } })
        val get = signer.request("https://example.invalid/test", values)
        assertEquals("https://example.invalid/test?_rticket=1800500000123&aid=8662&device_id=1234567890123456&iid=2345678901234567&query=%E7%A9%BA+%E6%A0%BC%2B~%2A", get.url)
        assertEquals("8404401c00007805e5d1cc232d3d7022103fad22c9a937d26eaa", get.headers["X-Gorgon"])
        assertEquals("PMxgwBGTyTyTyVyMS+7eO8hBy5PXoolAytHgfVVPain2x9rgLXbTqnriP/5EAx7ujoENJuPliBVKG6mnoDiRELL1osCq/XNyRma7G/rpXqspKthfDZ7cDXUCt5Wt9PWGCJCmJ/WVVhvrbOKbHxblUQ6pFr7UVF6CllyBKXA4iY8OtZpFHNI8Y0fvkNPsrANX53+rMZ0CEeVQ/tFCRRUkdrDJJA5/ZvFv1Wn5JrdsK8dRXnCTaOIa9GL5IcxJA4GRKA6vqGLGPvIIw8LBbew3Mbp/hHrytTfK9pHrS4w7nheg1Q==", get.headers["X-Argus"])
        assertEquals("AgMEBfbx7/6po7wYLZWwvNnPd67JpdxRfjTl94yWLoz6K/SQ", get.headers["X-Ladon"])
        assertFalse(get.headers.containsKey("X-SS-STUB"))
        val body = """{"video_id":"123456789","content_type":1}""".toByteArray()
        val post = signer.request("https://example.invalid/test", values, body)
        assertArrayEquals(body, post.body)
        assertEquals("52F30790D9F024DE4964650B6E4B3A5D", post.headers["X-SS-STUB"])
        assertEquals("8404401c00007805e59ba73f2aad7022103fad22c9a937d26eaa", post.headers["X-Gorgon"])
        assertEquals("PMxgwBGTyTyTyVyMS+7eO8hBy5PXoolAytHgfVVPain2x9rgLXbTqnriP/5EAx7ujoENJuPliBVKG6mnoDiRELL1osCq/XNyRma7G/rpXqspKmpKkfwEN3R5cqYtwKwBSDpt8qgTT4GIF9UVhfAi1j5Iqdf1xH00uIQRq0NXsX3RlM79tITZxa7geMXAdKPWoiukxWGBrjrUGmquEzAWlRjB2h7cy/DexHZdTD7HlyG44iBl1N/FRRLugR8QoJaIx8hICEAezHSd9Z3gf8FqKBRrmTNj8KndPCj3Ok37zxKpVw==", post.headers["X-Argus"])
        assertEquals(get.headers["X-Ladon"], post.headers["X-Ladon"])
        assertFalse(post.headers.keys.any { it.equals("x-medusa", true) || it.equals("x-helios", true) })
    }
}
