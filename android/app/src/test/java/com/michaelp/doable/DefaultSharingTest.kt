package com.michaelp.doable

import com.michaelp.doable.sync.DefaultSharing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class DefaultSharingTest {
    @Test
    fun readsAndWritesTheSettings() {
        val settings = Json.parseToJsonElement("""{"default_share":true,"default_share_users":["b","a"],"other":1}""").jsonObject
        val sharing = DefaultSharing.parse(settings)
        assertEquals(DefaultSharing(true, setOf("a", "b")), sharing)
        assertEquals(sharing, DefaultSharing.parse(JsonObject(sharing.toValues())))
    }

    @Test
    fun missingOrOddValuesMeanOff() {
        assertEquals(DefaultSharing(false, emptySet()), DefaultSharing.parse(null))
        assertEquals(DefaultSharing(false, emptySet()), DefaultSharing.parse(Json.parseToJsonElement("""{"default_share":"yes","default_share_users":5}""").jsonObject))
    }
}
