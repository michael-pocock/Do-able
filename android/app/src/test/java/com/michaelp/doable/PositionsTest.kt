package com.michaelp.doable

import com.michaelp.doable.util.Positions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PositionsTest {
    @Test
    fun appendsKeepOrder() {
        var last: String? = null
        repeat(500) {
            val next = Positions.after(last)
            if (last != null) assertTrue("$next > $last", next > last!!)
            last = next
        }
        assertTrue("short: $last", last!!.length <= 12)
        assertEquals("W", Positions.after("VkrvxyzV"))
        assertEquals("z1", Positions.after("z"))
    }

    @Test
    fun prependsKeepOrder() {
        var first: String? = null
        repeat(500) {
            val next = Positions.before(first)
            if (first != null) assertTrue("$next < $first", next < first!!)
            first = next
        }
        assertTrue("short: $first", first!!.length <= 12)
        assertEquals("U", Positions.before("VkrvxyzV"))
        assertEquals("0z", Positions.before("1"))
        assertEquals("00z", Positions.before("01"))
    }

    @Test
    fun betweenNeighbours() {
        val cases = listOf("a0" to "a1", "a" to "b", "V" to "W", "0V" to "1", "a" to "aV", "zz" to "zzV")
        for ((lo, hi) in cases) {
            val mid = Positions.between(lo, hi)
            assertTrue("$lo < $mid < $hi", lo < mid && mid < hi)
        }
    }

    @Test
    fun repeatedInsertsBetweenSameNeighbours() {
        val lo = "a0"
        var hi = "a1"
        repeat(200) {
            val mid = Positions.between(lo, hi)
            assertTrue(lo < mid && mid < hi)
            hi = mid
        }
    }

    @Test
    fun followsServerPositions() {
        // The integration's todo entity appends (last or "a") + "V".
        val next = Positions.after("aVV")
        assertTrue(next > "aVV")
    }
}
