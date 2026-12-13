package io.prismy.core.vpn.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class FlexibleBase64Test {
    @Test
    fun `decodes standard base64`() {
        assertContentEquals("hello".encodeToByteArray(), FlexibleBase64.decode("aGVsbG8="))
    }

    @Test
    fun `strips whitespace and restores padding`() {
        assertContentEquals("hello world".encodeToByteArray(), FlexibleBase64.decode("aGVs\nbG8gd29y bGQ"))
    }

    @Test
    fun `accepts url-safe alphabet`() {
        val bytes = ByteArray(32) { it.toByte() }
        val standard = java.util.Base64.getEncoder().encodeToString(bytes)
        val urlSafe = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        assertContentEquals(bytes, FlexibleBase64.decode(standard))
        assertContentEquals(bytes, FlexibleBase64.decode(urlSafe))
    }

    @Test
    fun `ignores non-alphabet characters like python base64`() {
        assertContentEquals("hello".encodeToByteArray(), FlexibleBase64.decode("aG!Vs bG8="))
    }
}

class ByteSwapsTest {
    @Test
    fun `block pair swap transforms each four byte block`() {
        val result = ByteSwaps.blockPairSwap("ABCDEFGH".encodeToByteArray())
        assertEquals("CDABGHEF", result.decodeToString())
    }

    @Test
    fun `block pair swap keeps a short tail`() {
        assertEquals("ABC", ByteSwaps.blockPairSwap("ABC".encodeToByteArray()).decodeToString())
        assertEquals("CDABE", ByteSwaps.blockPairSwap("ABCDE".encodeToByteArray()).decodeToString())
    }

    @Test
    fun `block pair swap is an involution`() {
        val source = "0123456789abcdef".encodeToByteArray()
        assertContentEquals(source, ByteSwaps.blockPairSwap(ByteSwaps.blockPairSwap(source)))
    }

    @Test
    fun `pair swap swaps adjacent bytes and keeps an odd tail`() {
        assertEquals("BADCE", ByteSwaps.swapPairs("ABCDE".encodeToByteArray()).decodeToString())
    }
}
