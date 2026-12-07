package com.michaelp.doable

import com.michaelp.doable.ui.ms.MsStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MsStatusTest {
    private fun parse(text: String) = MsStatus.parse(Json.parseToJsonElement(text).jsonObject)

    @Test
    fun readsPendingCodeAndLink() {
        val pending = parse("""{"configured":true,"linked":false,"pending":{"user_code":"ABCD-1234","verification_uri":"https://microsoft.com/devicelogin","expires_at":"x"}}""")
        assertEquals("ABCD-1234", pending.code)
        assertFalse(pending.linked)
        val linked = parse("""{"configured":true,"linked":true,"account":"anna@example.com","last_sync":"2026-12-07T12:00:00+00:00","last_error":null}""")
        assertEquals("anna@example.com", linked.account)
        assertNull(linked.lastError)
        assertNull(linked.code)
    }

    @Test
    fun readsPaused() {
        assertTrue(parse("""{"configured":true,"linked":true,"paused":true}""").paused)
        assertFalse(parse("""{"configured":true,"linked":true}""").paused)
    }
}
