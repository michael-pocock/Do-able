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
    fun parsesToDoLists() {
        val lists = MsList.parse(
            Json.parseToJsonElement(
                """{"lists":[
                    {"list_id":"L1","remote_id":"R1","name":"Tasks","icon":null,"inbox":true,"synced":true},
                    {"list_id":null,"remote_id":"R3","name":"Costco","icon":"🛒","inbox":false,"synced":false}
                ]}""",
            ).jsonObject,
        )
        assertEquals(listOf("Tasks", "Costco"), lists.map { it.name })
        assertTrue(lists[0].inbox && lists[0].synced)
        assertEquals("🛒", lists[1].icon)
        assertNull(lists[1].listId)
        assertFalse(lists[1].synced)
    }

    @Test
    fun parsesOneListStatus() {
        val status = MsList.one(
            Json.parseToJsonElement("""{"list_id":"L2","remote_id":null,"synced":false}""").jsonObject,
        )
        assertEquals("L2", status.listId)
        assertNull(status.remoteId)
        assertFalse(status.synced)
    }
}
