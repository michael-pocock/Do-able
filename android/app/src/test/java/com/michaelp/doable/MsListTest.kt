package com.michaelp.doable

import com.michaelp.doable.sync.MsList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MsListTest {
    @Test
    fun parsesBothSides() {
        val lists = MsList.parse(
            Json.parseToJsonElement(
                """{"lists":[
                    {"list_id":"L1","remote_id":"R1","name":"Tasks","icon":null,"inbox":true,"synced":true},
                    {"list_id":"L2","remote_id":null,"name":"Notes","icon":"📌","inbox":false,"synced":false},
                    {"list_id":null,"remote_id":"R3","name":"Costco","icon":null,"inbox":false,"synced":false}
                ]}""",
            ).jsonObject,
        )
        assertEquals(listOf("Tasks", "Notes", "Costco"), lists.map { it.name })
        assertTrue(lists[0].inbox && lists[0].synced)
        assertNull(lists[0].where)
        assertEquals("Only in Do-able", lists[1].where)
        assertEquals("📌", lists[1].icon)
        assertEquals("Only in To Do", lists[2].where)
        assertFalse(lists[2].synced)
    }
}
