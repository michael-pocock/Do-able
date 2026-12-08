package com.michaelp.doable

import com.michaelp.doable.data.ShoppingEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShoppingEntryTest {
    private fun p(s: String) = ShoppingEntry.parse(s)

    @Test
    fun readsQuantities() {
        assertEquals("milk" to "2", p("2 milk"))
        assertEquals("Milk" to "2", p("Milk x2"))
        assertEquals("Milk" to "2", p("Milk x 2"))
        assertEquals("milk" to "16 oz", p("16 oz milk"))
        assertEquals("Milk" to "16 oz", p("Milk (16 oz)"))
        assertEquals("eggs" to "12", p("12x eggs"))
        assertEquals("Milk" to null, p("Milk"))
        assertEquals("7up" to null, p("7up"))
        assertEquals("2 kg" to null, p("2 kg"))
        assertEquals("Size 10 nails" to null, p("Size 10 nails"))
    }

    @Test
    fun counts() {
        assertEquals(3, ShoppingEntry.count("3"))
        assertEquals(16, ShoppingEntry.count("16 oz"))
        assertNull(ShoppingEntry.count("1.5 lb"))
        assertNull(ShoppingEntry.count("a few"))
        assertEquals("2 gal", ShoppingEntry.step("1 gal", 1))
        assertNull(ShoppingEntry.step("1 gal", -1))
        assertEquals("4", ShoppingEntry.step("3", 1))
        assertEquals("1.5 lb", ShoppingEntry.step("1.5 lb", 1))
        assertNull(ShoppingEntry.count(null))
    }
}
