package com.michaelp.doable

import com.michaelp.doable.data.ListKinds
import com.michaelp.doable.data.ServerRows
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerRowsTest {
    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun readsATaskRow() {
        val t = ServerRows.task(
            obj(
                """{"id":"t1","list_id":"L1","title":"Milk","notes":null,"important":true,"due":"2026-12-09",
                   "position":null,"created_at":"2026-12-01T10:00:00+00:00","completed_at":null,"rev":42,
                   "deleted":false,"some_new_field":1}""",
            ),
        )
        assertEquals("t1", t.id)
        assertEquals("L1", t.listId)
        assertEquals("", t.notes) // null takes the default
        assertEquals("", t.position)
        assertTrue(t.important)
        assertEquals("2026-12-09", t.due)
        assertNull(t.completedAt)
        assertEquals(42L, t.rev)
        assertFalse(t.done)
    }

    @Test
    fun listDefaults() {
        val l = ServerRows.list(obj("""{"id":"L1","name":"Home","owner_id":"u1","created_at":"x","kind":null}"""))
        assertEquals(ListKinds.TASKS, l.kind)
        assertFalse(l.exposeEntity)
        assertNull(l.inboxOf)
        assertEquals(0L, l.rev)
    }

    @Test
    fun listPrefShowsCompletedUnlessOff() {
        assertTrue(ServerRows.listPref(obj("""{"list_id":"L1"}""")).showCompleted)
        assertFalse(ServerRows.listPref(obj("""{"list_id":"L1","show_completed":false}""")).showCompleted)
    }

    @Test(expected = Exception::class)
    fun missingRequiredFieldThrows() {
        ServerRows.task(obj("""{"id":"t1","title":"No list"}"""))
    }
}
