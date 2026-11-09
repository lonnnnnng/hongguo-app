package com.duanju.player.core.nativeapi

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class NativeMediaCryptoTest {
    @Test fun derivedSpadeKeyHasExpectedAes128Bytes() {
        val expected = hex("00112233445566778899aabbccddeeff")
        val work = ("x" + expected.hex()).toByteArray() + ByteArray(46)
        val raw = ByteArray(80)
        var a = 85
        var b = 246
        for (i in work.indices) {
            val previous = if (i and 1 != 0) a else b
            val old = previous xor ((work[i].u() + 21 + Integer.bitCount(i)) and 255)
            raw[i + 1] = old.toByte()
            if (i and 1 != 0) a = old else b = old
        }
        raw[0] = (raw[1].u() xor raw[2].u()).toByte()
        val spade = Base64.getEncoder().encodeToString(raw)
        assertArrayEquals(expected, NativeMediaCrypto.deriveKey(spade))
    }

    @Test fun rangeDecryptUsesSampleIvAndByteOffset() {
        val key = hex("00112233445566778899aabbccddeeff")
        val iv = hex("1021324354657687") + ByteArray(8)
        val clearPrefix = "ftyp".toByteArray()
        val plain = ByteArray(48) { (it * 7 + 3).toByte() }
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val encrypted = cipher.doFinal(plain)
        val media = clearPrefix + encrypted
        val prepared = NativeMediaCrypto.Prepared(
            header = clearPrefix,
            samples = listOf(NativeMediaCrypto.Sample(clearPrefix.size.toLong(), media.size.toLong(), iv))
        )

        val first = NativeMediaCrypto.decrypt(media.copyOfRange(0, 23), 0, key, prepared)
        val second = NativeMediaCrypto.decrypt(media.copyOfRange(23, media.size), 23, key, prepared)
        assertArrayEquals(clearPrefix, first.copyOfRange(0, clearPrefix.size))
        assertArrayEquals(plain.copyOfRange(0, 19), first.copyOfRange(clearPrefix.size, first.size))
        assertArrayEquals(plain.copyOfRange(19, plain.size), second)
        assertEquals(media.size, first.size + second.size)
    }
}
