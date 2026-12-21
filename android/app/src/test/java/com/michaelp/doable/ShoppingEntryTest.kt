package com.michaelp.doable

import com.michaelp.doable.data.ShoppingEntry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ShoppingEntryTest {
    /** The examples the server's parser is tested with too, so both read an item the same way. */
    @Test
    fun readsQuantities() {
        val cases = Json.parseToJsonElement(File("../../tests/shopping_entry_cases.json").readText()).jsonArray
        assertTrue(cases.size > 50)
        for (case in cases) {
            val (text, name, quantity) = case.jsonArray.map { it.jsonPrimitive.contentOrNull }
            assertEquals(text, name to quantity, ShoppingEntry.parse(text!!))
        }
    }

    @Test
    fun counts() {
        assertEquals(3, ShoppingEntry.count("3"))
        assertEquals(16, ShoppingEntry.count("16 oz"))
        assertNull(ShoppingEntry.count("1.5 lb"))
        assertNull(ShoppingEntry.count("a few"))
        assertNull(ShoppingEntry.count("1/2 gal"))
        assertEquals("2 gal", ShoppingEntry.step("1 gal", 1))
        assertNull(ShoppingEntry.step("1 gal", -1))
        assertEquals("4", ShoppingEntry.step("3", 1))
        assertEquals("1.5 lb", ShoppingEntry.step("1.5 lb", 1))
        assertNull(ShoppingEntry.count(null))
    }
}
