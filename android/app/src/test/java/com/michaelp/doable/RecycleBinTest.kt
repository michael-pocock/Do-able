package com.michaelp.doable

import com.michaelp.doable.sync.DeletedTask
import com.michaelp.doable.ui.tasks.binDetail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecycleBinTest {
    private val result = Json.parseToJsonElement(
        """{"tasks":[
            {"id":"t1","list_id":"l1","title":"Milk","notes":"","important":false,"due":null,"recurrence":null,
             "assignee":null,"position":"a","created_at":"2026-12-01T10:00:00+00:00","created_by":"u1",
             "completed_at":"2026-12-02T10:00:00+00:00","completed_by":"u1","rev":12,"deleted":true,
             "steps_total":2,"deleted_at":"2026-12-07T13:05:00+00:00","deleted_by":"u2"},
            {"id":"t2","list_id":"l1","title":"Eggs","notes":"","important":false,"due":null,"recurrence":null,
             "assignee":null,"position":"b","created_at":"2026-12-01T10:00:00+00:00","created_by":"u1",
             "completed_at":null,"completed_by":null,"rev":3,"deleted":true,
             "steps_total":0,"deleted_at":null,"deleted_by":null}
        ]}""",
    ).jsonObject

    @Test
    fun parsesTheBin() {
        val bin = DeletedTask.parse(result)
        assertEquals(listOf("Milk", "Eggs"), bin.map { it.task.title })
        assertTrue(bin[0].task.deleted && bin[0].task.done)
        assertEquals(2, bin[0].stepsTotal)
        assertEquals("u2", bin[0].deletedBy)
        assertNull(bin[1].deletedAt)
    }

    @Test
    fun describesWhoAndWhatIsKnown() {
        val (milk, eggs) = DeletedTask.parse(result)
        val ben = binDetail(milk, mapOf("u2" to "Ben"), me = "u1")!!
        assertTrue(ben, ben.startsWith("Completed · 2 steps · Deleted ") && ben.endsWith(" by Ben"))
        assertTrue(binDetail(milk, emptyMap(), me = "u2")!!.endsWith(" by you"))
        assertNull(binDetail(eggs, emptyMap(), me = "u1"))
    }
}
