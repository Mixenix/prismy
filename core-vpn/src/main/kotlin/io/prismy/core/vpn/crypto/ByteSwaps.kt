package io.prismy.core.vpn.crypto

object ByteSwaps {
    /** `ABCD -> CDAB` per four byte block; a shorter tail is left untouched. */
    fun blockPairSwap(data: ByteArray): ByteArray {
        val result = data.copyOf()
        val full = result.size - result.size % 4
        var index = 0
        while (index < full) {
            val first = result[index]
            result[index] = result[index + 2]
            result[index + 2] = first
            val second = result[index + 1]
            result[index + 1] = result[index + 3]
            result[index + 3] = second
            index += 4
        }
        return result
    }

    /** Swaps adjacent bytes `AB -> BA`; an odd trailing byte is left untouched. */
    fun swapPairs(data: ByteArray): ByteArray {
        val result = data.copyOf()
        var index = 0
        while (index + 1 < result.size) {
            val first = result[index]
            result[index] = result[index + 1]
            result[index + 1] = first
            index += 2
        }
        return result
    }
}
